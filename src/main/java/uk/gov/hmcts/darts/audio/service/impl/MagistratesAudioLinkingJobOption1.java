package uk.gov.hmcts.darts.audio.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.darts.common.enums.MediaLinkedCaseSourceType;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static uk.gov.hmcts.darts.audio.service.impl.MagistratesHearingEventSequenceValidator.AudioInterval;
import static uk.gov.hmcts.darts.audio.service.impl.MagistratesHearingEventSequenceValidator.HearingEvent;
import static uk.gov.hmcts.darts.audio.service.impl.MagistratesHearingEventSequenceValidator.validate;

@Component
@RequiredArgsConstructor
@Slf4j
public class MagistratesAudioLinkingJobOption1 {

    private static final int INTERVAL_INSERT_BATCH_SIZE = 1_000;
    private static final String EVENT_QUERY = """
        SELECT e.eve_id, e.ctr_id, elc.cas_id, e.event_ts, eh.event_name
        FROM darts.event e
        JOIN darts.event_handler eh ON eh.evh_id = e.evh_id
        JOIN darts.event_linked_case elc ON elc.eve_id = e.eve_id
        JOIN darts.court_case cc ON cc.cas_id = elc.cas_id
        WHERE e.is_current = true
          AND eh.evh_id IN (39, 40, 41, 42)
          AND elc.cas_id IS NOT NULL
          AND e.event_ts >= ? AND e.event_ts < ?
          AND CASE ?
                  WHEN 'CROWN' THEN cc.case_number LIKE 'CROWN-DAY-%'
                  WHEN 'MAGS' THEN (cc.case_number LIKE 'MAGS-DAY-%'
                                    OR cc.case_number LIKE 'UM-%'
                                    OR cc.case_number LIKE 'MAG-RECENT-LOAD-%')
                  ELSE TRUE
              END
        ORDER BY e.ctr_id, elc.cas_id, e.event_ts, e.eve_id
        """;

    private static final String CREATE_INTERVALS_TABLE = """
        CREATE TEMP TABLE mags_audio_link_intervals (
            ctr_id INTEGER NOT NULL,
            cas_id BIGINT NOT NULL,
            start_event_id BIGINT NOT NULL,
            starts_at TIMESTAMP WITH TIME ZONE NOT NULL,
            ends_at TIMESTAMP WITH TIME ZONE NOT NULL
        )
        """;

    private static final String CREATE_MEDIA_MATCHES_TABLE = """
        CREATE TEMP TABLE mags_audio_media_matches AS
        SELECT DISTINCT m.med_id, i.cas_id, h.hea_id
        FROM mags_audio_link_intervals i
        JOIN darts.media m ON m.ctr_id = i.ctr_id
                          AND m.is_current = true
                          AND m.is_deleted = false
                          AND m.start_ts <= i.ends_at + INTERVAL '30 minutes'
                          AND m.end_ts >= i.starts_at - INTERVAL '30 minutes'
        LEFT JOIN darts.hearing_event_ae hea ON hea.eve_id = i.start_event_id
        LEFT JOIN darts.hearing h ON h.hea_id = hea.hea_id
                                 AND h.ctr_id = i.ctr_id
                                 AND h.cas_id = i.cas_id
        """;

    private static final String INSERT_MEDIA_CASE_LINKS = """
        INSERT INTO darts.media_linked_case (mlc_id, med_id, cas_id, source, created_ts)
        SELECT nextval('darts.mlc_seq'), matches.med_id, matches.cas_id, ?, CURRENT_TIMESTAMP
        FROM (
            SELECT DISTINCT med_id, cas_id
            FROM mags_audio_media_matches
        ) matches
        WHERE NOT EXISTS (
            SELECT 1
            FROM darts.media_linked_case existing_link
            WHERE existing_link.med_id = matches.med_id
              AND existing_link.cas_id = matches.cas_id
        )
        """;

    private static final String INSERT_HEARING_MEDIA_LINKS = """
        INSERT INTO darts.hearing_media_ae (hea_id, med_id)
        SELECT DISTINCT matches.hea_id, matches.med_id
        FROM mags_audio_media_matches matches
        WHERE matches.hea_id IS NOT NULL
          AND NOT EXISTS (
              SELECT 1
              FROM darts.hearing_media_ae existing_link
              WHERE existing_link.hea_id = matches.hea_id
                AND existing_link.med_id = matches.med_id
          )
        """;

    private static final String DROP_TEMP_TABLES = """
        DROP TABLE IF EXISTS mags_audio_media_matches, mags_audio_link_intervals
        """;

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public void runNightly(LocalDate date, String caseType) {
        OffsetDateTime utcDayStart = date.atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime utcDayEnd = date.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        Map<CourtroomCase, Map<Long, EventDetails>> eventGroups = retrieveEvents(utcDayStart, utcDayEnd, caseType);
        List<LinkingInterval> linkingIntervals = new ArrayList<>();

        log.info("About to run linking logic for Option 1 on {}", date);
        for (Map.Entry<CourtroomCase, Map<Long, EventDetails>> entry : eventGroups.entrySet()) {
            addValidatedIntervals(entry, linkingIntervals);
        }
        log.info("About to run linkIntervals for Option 1");
        LinkCounts linkCounts = linkIntervals(linkingIntervals);
        log.info("Magistrates audio linking processed {} courtroom/case groups and {} valid intervals; "
                     + "inserted {} media-case and {} hearing-media links",
                 eventGroups.size(), linkingIntervals.size(), linkCounts.mediaCaseLinks(), linkCounts.hearingMediaLinks());
    }

    private Map<CourtroomCase, Map<Long, EventDetails>> retrieveEvents(OffsetDateTime utcDayStart,
                                                                       OffsetDateTime utcDayEnd,
                                                                       String caseType) {
        Map<CourtroomCase, Map<Long, EventDetails>> groupedEvents = new LinkedHashMap<>();
        log.info("About to run EVENT_QUERY for Option 1");
        jdbcTemplate.query(EVENT_QUERY, resultSet -> {
            CourtroomCase group = new CourtroomCase(
                resultSet.getInt("ctr_id"),
                resultSet.getLong("cas_id")
            );
            long eventId = resultSet.getLong("eve_id");
            String eventName = resultSet.getString("event_name");
            OffsetDateTime eventTimestamp = resultSet.getObject("event_ts", OffsetDateTime.class);
            groupedEvents.computeIfAbsent(group, ignored -> new LinkedHashMap<>())
                .computeIfAbsent(eventId, ignored -> new EventDetails(eventId, eventName, eventTimestamp));
        }, utcDayStart, utcDayEnd, caseType);
        log.info("Finished EVENT_QUERY for Option 1");
        return groupedEvents;
    }

    private void addValidatedIntervals(Map.Entry<CourtroomCase, Map<Long, EventDetails>> entry,
                                       List<LinkingInterval> linkingIntervals) {
        List<AudioInterval> intervals;
        try {
            intervals = validate(entry.getValue().values().stream()
                .map(event -> new HearingEvent(event.eventId(), event.name(), event.timestamp()))
                .toList());
        } catch (IllegalStateException exception) {
            log.error("Skipping audio linking for case {} in courtroom {}: {}",
                      entry.getKey().caseId(), entry.getKey().courtroomId(), exception.getMessage());
            return;
        }

        linkingIntervals.addAll(intervals.stream()
            .map(interval -> new LinkingInterval(entry.getKey(), interval))
            .toList());
    }

    private LinkCounts linkIntervals(List<LinkingInterval> linkingIntervals) {
        if (linkingIntervals.isEmpty()) {
            return new LinkCounts(0, 0);
        }

        return jdbcTemplate.execute((ConnectionCallback<LinkCounts>) connection -> {
            dropTemporaryTables(connection);
            try {
                log.info("About to createIntervalTable for Option 1");
                createIntervalTable(connection);
                log.info("About to insertIntervals for Option 1");
                insertIntervals(connection, linkingIntervals);
                log.info("About to ANALYZE mags_audio_link_intervals for Option 1");
                execute(connection, "ANALYZE mags_audio_link_intervals");
                log.info("About to CREATE_MEDIA_MATCHES_TABLE for Option 1");
                execute(connection, CREATE_MEDIA_MATCHES_TABLE);
                log.info("About to ANALYZE mags_audio_media_matches for Option 1");
                execute(connection, "ANALYZE mags_audio_media_matches");
                log.info("About to insertMediaCaseLinks for Option 1");
                int mediaCaseLinks = insertMediaCaseLinks(connection);
                log.info("About to insertHearingMediaLinks for Option 1");
                int hearingMediaLinks = insertHearingMediaLinks(connection);
                return new LinkCounts(mediaCaseLinks, hearingMediaLinks);
            } finally {
                dropTemporaryTables(connection);
            }
        });
    }

    private void createIntervalTable(Connection connection) throws SQLException {
        execute(connection, CREATE_INTERVALS_TABLE);
    }

    private void insertIntervals(Connection connection, List<LinkingInterval> linkingIntervals) throws SQLException {
        String insertInterval = """
            INSERT INTO mags_audio_link_intervals (ctr_id, cas_id, start_event_id, starts_at, ends_at)
            VALUES (?, ?, ?, ?, ?)
            """;
        try (PreparedStatement statement = connection.prepareStatement(insertInterval)) {
            int pendingRows = 0;
            for (LinkingInterval linkingInterval : linkingIntervals) {
                statement.setInt(1, linkingInterval.courtroomCase().courtroomId());
                statement.setLong(2, linkingInterval.courtroomCase().caseId());
                statement.setLong(3, linkingInterval.audioInterval().startEventId());
                statement.setObject(4, linkingInterval.audioInterval().startsAt());
                statement.setObject(5, linkingInterval.audioInterval().endsAt());
                statement.addBatch();
                pendingRows++;
                if (pendingRows == INTERVAL_INSERT_BATCH_SIZE) {
                    statement.executeBatch();
                    pendingRows = 0;
                }
            }
            if (pendingRows > 0) {
                statement.executeBatch();
            }
        }
    }

    private int insertMediaCaseLinks(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(INSERT_MEDIA_CASE_LINKS)) {
            statement.setInt(1, MediaLinkedCaseSourceType.AUDIO_LINKING_TASK.getId());
            return statement.executeUpdate();
        }
    }

    private int insertHearingMediaLinks(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            return statement.executeUpdate(INSERT_HEARING_MEDIA_LINKS);
        }
    }

    private void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private void dropTemporaryTables(Connection connection) {
        try (Statement statement = connection.createStatement()) {
            statement.execute(DROP_TEMP_TABLES);
        } catch (SQLException exception) {
            log.warn("Unable to clean up temporary magistrates audio-linking tables", exception);
        }
    }

    private record CourtroomCase(int courtroomId, long caseId) {
    }

    private record EventDetails(long eventId, String name, OffsetDateTime timestamp) {
    }

    private record LinkingInterval(CourtroomCase courtroomCase, AudioInterval audioInterval) {
    }

    private record LinkCounts(int mediaCaseLinks, int hearingMediaLinks) {
    }
}
