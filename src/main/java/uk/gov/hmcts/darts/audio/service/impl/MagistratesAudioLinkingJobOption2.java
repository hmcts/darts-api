package uk.gov.hmcts.darts.audio.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.darts.common.enums.MediaLinkedCaseSourceType;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static uk.gov.hmcts.darts.audio.service.impl.MagistratesHearingEventSequenceValidator.AudioInterval;
import static uk.gov.hmcts.darts.audio.service.impl.MagistratesHearingEventSequenceValidator.HearingEvent;
import static uk.gov.hmcts.darts.audio.service.impl.MagistratesHearingEventSequenceValidator.validate;

@Component
@RequiredArgsConstructor
@Slf4j
public class MagistratesAudioLinkingJobOption2 {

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

    private static final String MEDIA_QUERY = """
        SELECT m.med_id
        FROM darts.media m
        WHERE m.ctr_id = ?
          AND m.is_current = true
          AND m.is_deleted = false
          AND m.start_ts <= ?
          AND m.end_ts >= ?
        ORDER BY m.med_id
        """;

    private static final String INSERT_MEDIA_LINK_QUERY = """
        INSERT INTO darts.media_linked_case (mlc_id, med_id, cas_id, source, created_ts)
        SELECT nextval('darts.mlc_seq'), ?, ?, ?, CURRENT_TIMESTAMP
        WHERE NOT EXISTS (
            SELECT 1
            FROM darts.media_linked_case existing_link
            WHERE existing_link.med_id = ?
              AND existing_link.cas_id = ?
        )
        """;

    private static final String HEARING_QUERY = """
        SELECT h.hea_id
        FROM darts.hearing h
        JOIN darts.hearing_event_ae hea ON hea.hea_id = h.hea_id
        WHERE hea.eve_id = ?
          AND h.ctr_id = ?
          AND h.cas_id = ?
        ORDER BY h.hea_id
        """;

    private static final String INSERT_HEARING_MEDIA_LINK_QUERY = """
        INSERT INTO darts.hearing_media_ae (hea_id, med_id)
        SELECT ?, ?
        WHERE NOT EXISTS (
            SELECT 1
            FROM darts.hearing_media_ae existing_link
            WHERE existing_link.hea_id = ?
              AND existing_link.med_id = ?
        )
        """;

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public void runNightly(LocalDate date, String caseType) {
        OffsetDateTime utcDayStart = date.atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime utcDayEnd = date.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        Map<CourtroomCase, LinkedHashMap<Long, EventDetails>> eventGroups = retrieveEvents(utcDayStart, utcDayEnd, caseType);

        log.info("About to run linking logic for Option 2 on {}", date);
        for (Map.Entry<CourtroomCase, LinkedHashMap<Long, EventDetails>> entry : eventGroups.entrySet()) {
            List<AudioInterval> intervals;
            try {
                intervals = validate(entry.getValue().values().stream()
                    .map(event -> new HearingEvent(event.eventId(), event.name(), event.timestamp()))
                    .toList());
            } catch (IllegalStateException exception) {
                log.error("Skipping audio linking for case {} in courtroom {}: {}",
                          entry.getKey().caseId(), entry.getKey().courtroomId(), exception.getMessage());
                continue;
            }

            for (AudioInterval interval : intervals) {
                linkIntervalToCase(entry.getKey(), interval);
            }
        }
        log.info("Magistrates audio linking validated events for {} courtroom/day/case groups", eventGroups.size());
    }

    private Map<CourtroomCase, LinkedHashMap<Long, EventDetails>> retrieveEvents(OffsetDateTime utcDayStart,
                                                                                OffsetDateTime utcDayEnd,
                                                                                String caseType) {
        Map<CourtroomCase, LinkedHashMap<Long, EventDetails>> groupedEvents = new LinkedHashMap<>();
        log.info("About to run EVENT_QUERY for Option 2");
        jdbcTemplate.query(EVENT_QUERY, resultSet -> {
            // consider filtering for only mags events as well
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
        log.info("Finished EVENT_QUERY for Option 2");
        return groupedEvents;
    }

    private void linkIntervalToCase(CourtroomCase courtroomCase, AudioInterval interval) {
        List<Long> mediaIds = jdbcTemplate.query(MEDIA_QUERY, (resultSet, rowNumber) -> resultSet.getLong("med_id"),
                                                 courtroomCase.courtroomId(), interval.endsAt().plusMinutes(30),
                                                 interval.startsAt().minusMinutes(30));
        if (mediaIds.isEmpty()) {
            return;
        }

        jdbcTemplate.batchUpdate(INSERT_MEDIA_LINK_QUERY, mediaIds, mediaIds.size(), (preparedStatement, mediaId) -> {
            preparedStatement.setLong(1, mediaId);
            preparedStatement.setLong(2, courtroomCase.caseId());
            preparedStatement.setInt(3, MediaLinkedCaseSourceType.AUDIO_LINKING_TASK.getId());
            preparedStatement.setLong(4, mediaId);
            preparedStatement.setLong(5, courtroomCase.caseId());
        });

        List<Integer> hearingIds = jdbcTemplate.query(HEARING_QUERY, (resultSet, rowNumber) -> resultSet.getInt("hea_id"),
                                                     interval.startEventId(), courtroomCase.courtroomId(), courtroomCase.caseId());
        for (Integer hearingId : hearingIds) {
            jdbcTemplate.batchUpdate(INSERT_HEARING_MEDIA_LINK_QUERY, mediaIds, mediaIds.size(), (preparedStatement, mediaId) -> {
                preparedStatement.setInt(1, hearingId);
                preparedStatement.setLong(2, mediaId);
                preparedStatement.setInt(3, hearingId);
                preparedStatement.setLong(4, mediaId);
            });
        }
    }

    private record CourtroomCase(int courtroomId, long caseId) {
    }

    private record EventDetails(long eventId, String name, OffsetDateTime timestamp) {
    }
}
