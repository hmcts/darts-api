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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Component
@RequiredArgsConstructor
@Slf4j
public class MagistratesAudioLinkingJobOption3 {

    private static final String CREATE_EVENT_WALK_TABLE = """
        CREATE TEMP TABLE mags_audio_option3_event_walk AS
        WITH RECURSIVE source_events AS (
            SELECT DISTINCT e.eve_id,
                   e.evh_id,
                   e.ctr_id,
                   elc.cas_id,
                   e.event_ts
            FROM darts.event e
            JOIN darts.event_handler eh ON eh.evh_id = e.evh_id
            JOIN darts.event_linked_case elc ON elc.eve_id = e.eve_id
            JOIN darts.court_case cc ON cc.cas_id = elc.cas_id
            WHERE e.is_current = true
              AND eh.evh_id IN (39, 40, 41, 42)
              AND elc.cas_id IS NOT NULL
              AND e.event_ts >= ?
              AND e.event_ts < ?
              AND CASE ?
                      WHEN 'CROWN' THEN cc.case_number LIKE 'CROWN-DAY-%'
                      WHEN 'MAGS' THEN (cc.case_number LIKE 'MAGS-DAY-%'
                                        OR cc.case_number LIKE 'UM-%'
                                        OR cc.case_number LIKE 'MAG-RECENT-LOAD-%')
                      ELSE TRUE
                  END
        ), grouped_events AS (
            SELECT DENSE_RANK() OVER (
                       ORDER BY ctr_id, cas_id
                   ) AS group_id,
                   eve_id,
                   evh_id,
                   ctr_id,
                   cas_id,
                   event_ts
            FROM source_events
        ), ordered_events AS (
            SELECT group_id,
                   ROW_NUMBER() OVER (
                       PARTITION BY group_id ORDER BY event_ts, eve_id
                   ) AS event_number,
                   eve_id,
                   evh_id,
                   ctr_id,
                   cas_id,
                   event_ts
            FROM grouped_events
        ), event_walk (
            group_id,
            event_number,
            ctr_id,
            cas_id,
            state_after,
            active_start_event_id,
            interval_started_at,
            valid_so_far,
            interval_start_event_id,
            interval_starts_at,
            interval_ends_at
        ) AS (
            SELECT first_event.group_id,
                   0::BIGINT,
                   first_event.ctr_id,
                   first_event.cas_id,
                   'WAITING'::TEXT,
                   NULL::BIGINT,
                   NULL::TIMESTAMP WITH TIME ZONE,
                   true,
                   NULL::BIGINT,
                   NULL::TIMESTAMP WITH TIME ZONE,
                   NULL::TIMESTAMP WITH TIME ZONE
            FROM ordered_events first_event
            WHERE first_event.event_number = 1

            UNION ALL

            SELECT previous.group_id,
                   current_event.event_number,
                   previous.ctr_id,
                   previous.cas_id,
                   CASE
                       WHEN NOT (
                           (current_event.evh_id = 39 AND previous.state_after = 'WAITING')
                           OR (current_event.evh_id = 41 AND previous.state_after = 'IN_PROGRESS')
                           OR (current_event.evh_id = 42 AND previous.state_after = 'PAUSED')
                           OR (current_event.evh_id = 40 AND previous.state_after = 'IN_PROGRESS')
                       ) THEN previous.state_after
                       WHEN current_event.evh_id = 39 THEN 'IN_PROGRESS'
                       WHEN current_event.evh_id = 41 THEN 'PAUSED'
                       WHEN current_event.evh_id = 42 THEN 'IN_PROGRESS'
                       ELSE 'WAITING'
                   END,
                   CASE
                       WHEN current_event.evh_id = 39
                        AND previous.state_after = 'WAITING'
                           THEN current_event.eve_id
                       WHEN current_event.evh_id = 40
                        AND previous.state_after = 'IN_PROGRESS'
                           THEN NULL
                       ELSE previous.active_start_event_id
                   END,
                   CASE
                       WHEN current_event.evh_id = 39
                        AND previous.state_after = 'WAITING'
                           THEN current_event.event_ts
                       WHEN current_event.evh_id = 42
                        AND previous.state_after = 'PAUSED' THEN current_event.event_ts
                       WHEN current_event.evh_id IN (40, 41)
                        AND previous.state_after = 'IN_PROGRESS' THEN NULL
                       ELSE previous.interval_started_at
                   END,
                   previous.valid_so_far AND (
                       (current_event.evh_id = 39 AND previous.state_after = 'WAITING')
                       OR (current_event.evh_id = 41 AND previous.state_after = 'IN_PROGRESS')
                       OR (current_event.evh_id = 42 AND previous.state_after = 'PAUSED')
                       OR (current_event.evh_id = 40 AND previous.state_after = 'IN_PROGRESS')
                   ),
                   CASE
                       WHEN previous.valid_so_far
                        AND current_event.evh_id IN (40, 41)
                        AND previous.state_after = 'IN_PROGRESS'
                           THEN previous.active_start_event_id
                   END,
                   CASE
                       WHEN previous.valid_so_far
                        AND current_event.evh_id IN (40, 41)
                        AND previous.state_after = 'IN_PROGRESS'
                           THEN previous.interval_started_at
                   END,
                   CASE
                       WHEN previous.valid_so_far
                        AND current_event.evh_id IN (40, 41)
                        AND previous.state_after = 'IN_PROGRESS'
                           THEN current_event.event_ts
                   END
            FROM event_walk previous
            JOIN ordered_events current_event
              ON current_event.group_id = previous.group_id
             AND current_event.event_number = previous.event_number + 1
        ), final_group_states AS (
            SELECT DISTINCT ON (group_id)
                   group_id,
                   state_after,
                   valid_so_far
            FROM event_walk
            ORDER BY group_id, event_number DESC
        )
        SELECT walk.*,
               final_state.state_after AS final_state_after,
               final_state.valid_so_far AS final_valid_so_far
        FROM event_walk walk
        JOIN final_group_states final_state USING (group_id)
        """;

    private static final String CREATE_VALID_INTERVALS_TABLE = """
        CREATE TEMP TABLE mags_audio_option3_valid_intervals AS
        SELECT ctr_id,
               cas_id,
               interval_start_event_id AS start_event_id,
               interval_starts_at AS starts_at,
               interval_ends_at AS ends_at
        FROM mags_audio_option3_event_walk
        WHERE final_valid_so_far = true
          AND final_state_after = 'WAITING'
          AND interval_starts_at IS NOT NULL
          AND interval_ends_at IS NOT NULL
        """;

    private static final String SELECT_INVALID_GROUPS = """
        SELECT DISTINCT cas_id, ctr_id
        FROM mags_audio_option3_event_walk
        WHERE final_valid_so_far = false
           OR final_state_after <> 'WAITING'
        ORDER BY cas_id, ctr_id
        """;

    private static final String CREATE_MEDIA_MATCHES_TABLE = """
        CREATE TEMP TABLE mags_audio_option3_media_matches AS
        SELECT DISTINCT media.med_id, intervals.cas_id, hearing.hea_id
        FROM mags_audio_option3_valid_intervals intervals
        JOIN darts.media media ON media.ctr_id = intervals.ctr_id
                              AND media.is_current = true
                              AND media.is_deleted = false
                              AND media.start_ts <= intervals.ends_at + INTERVAL '30 minutes'
                              AND media.end_ts >= intervals.starts_at - INTERVAL '30 minutes'
        LEFT JOIN darts.hearing_event_ae hearing_event
          ON hearing_event.eve_id = intervals.start_event_id
        LEFT JOIN darts.hearing hearing
          ON hearing.hea_id = hearing_event.hea_id
         AND hearing.ctr_id = intervals.ctr_id
         AND hearing.cas_id = intervals.cas_id
        """;

    private static final String INSERT_MEDIA_CASE_LINKS = """
        INSERT INTO darts.media_linked_case (mlc_id, med_id, cas_id, source, created_ts)
        SELECT nextval('darts.mlc_seq'), matches.med_id, matches.cas_id, ?, CURRENT_TIMESTAMP
        FROM (
            SELECT DISTINCT med_id, cas_id
            FROM mags_audio_option3_media_matches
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
        FROM mags_audio_option3_media_matches matches
        WHERE matches.hea_id IS NOT NULL
          AND NOT EXISTS (
              SELECT 1
              FROM darts.hearing_media_ae existing_link
              WHERE existing_link.hea_id = matches.hea_id
                AND existing_link.med_id = matches.med_id
          )
        """;

    private static final String DROP_TEMP_TABLES = """
        DROP TABLE IF EXISTS mags_audio_option3_media_matches,
                             mags_audio_option3_valid_intervals,
                             mags_audio_option3_event_walk
        """;

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public void runNightly(LocalDate date, String caseType) {
        OffsetDateTime utcDayStart = date.atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime utcDayEnd = date.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        log.info("About to run linking logic for Option 3 on {}", date);
        LinkCounts linkCounts = linkValidIntervals(utcDayStart, utcDayEnd, caseType);
        log.info("Magistrates audio linking option 3 inserted {} media-case and {} hearing-media links",
                 linkCounts.mediaCaseLinks(), linkCounts.hearingMediaLinks());
    }

    private LinkCounts linkValidIntervals(OffsetDateTime utcDayStart, OffsetDateTime utcDayEnd, String caseType) {
        return jdbcTemplate.execute((ConnectionCallback<LinkCounts>) connection -> {
            dropTemporaryTables(connection);
            try {
                log.info("About to run createValidIntervalsTable for Option 3");
                createEventWalkTable(connection, utcDayStart, utcDayEnd, caseType);
                execute(connection, CREATE_VALID_INTERVALS_TABLE);
                logInvalidGroups(connection);
                log.info("About to run ANALYZE mags_audio_option3_valid_intervals for Option 3");
                execute(connection, "ANALYZE mags_audio_option3_valid_intervals");
                log.info("About to run CREATE_MEDIA_MATCHES_TABLE for Option 3");
                execute(connection, CREATE_MEDIA_MATCHES_TABLE);
                log.info("About to run ANALYZE mags_audio_option3_media_matches for Option 3");
                execute(connection, "ANALYZE mags_audio_option3_media_matches");
                log.info("About to run insertMediaCaseLinks for Option 3");
                int mediaCaseLinks = insertMediaCaseLinks(connection);
                log.info("About to run insertHearingMediaLinks for Option 3");
                int hearingMediaLinks = insertHearingMediaLinks(connection);
                log.info("Completed insertHearingMediaLinks for Option 3");
                return new LinkCounts(mediaCaseLinks, hearingMediaLinks);
            } finally {
                log.info("About to run dropTemporaryTables for Option 3");
                dropTemporaryTables(connection);
                log.info("Completed dropTemporaryTables for Option 3");
            }
        });
    }

    private void createEventWalkTable(Connection connection,
                                      OffsetDateTime utcDayStart,
                                      OffsetDateTime utcDayEnd,
                                      String caseType) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(CREATE_EVENT_WALK_TABLE)) {
            statement.setObject(1, utcDayStart);
            statement.setObject(2, utcDayEnd);
            statement.setString(3, caseType);
            statement.execute();
        }
    }

    private void logInvalidGroups(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(SELECT_INVALID_GROUPS)) {
            while (resultSet.next()) {
                log.error("Skipping audio linking for invalid event sequence for cas_id {} and ctr_id {}",
                          resultSet.getLong("cas_id"), resultSet.getInt("ctr_id"));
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
            log.warn("Unable to clean up temporary magistrates audio-linking option 3 tables", exception);
        }
    }

    private record LinkCounts(int mediaCaseLinks, int hearingMediaLinks) {
    }
}
