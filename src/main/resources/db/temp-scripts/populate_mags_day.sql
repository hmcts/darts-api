-- Creates the procedure that populates one mags court day.
-- Run delete_data_setup_courthouses_courtrooms.sql before calling this procedure.

CREATE OR REPLACE PROCEDURE darts.populate_mags_day(
    p_populate_date DATE,
    p_hearings_per_day BIGINT,
    p_hearings_with_start_stop_events BIGINT,
    p_hearings_with_pause_resume_events BIGINT,
    p_other_events_per_day BIGINT,
    p_new_case_percentage NUMERIC
)
LANGUAGE plpgsql
AS $procedure$
BEGIN
    PERFORM set_config('darts_load.populate_date', p_populate_date::TEXT, true);
    PERFORM set_config('darts_load.hearings_per_day', p_hearings_per_day::TEXT, true);
    PERFORM set_config('darts_load.hearings_with_start_stop_events', p_hearings_with_start_stop_events::TEXT, true);
    PERFORM set_config('darts_load.hearings_with_pause_resume_events', p_hearings_with_pause_resume_events::TEXT, true);
    PERFORM set_config('darts_load.other_events_per_day', p_other_events_per_day::TEXT, true);
    PERFORM set_config('darts_load.new_case_percentage', p_new_case_percentage::TEXT, true);
    IF p_new_case_percentage IS NULL OR p_new_case_percentage < 0 OR p_new_case_percentage > 100 THEN
        RAISE EXCEPTION 'The new case percentage must be between 0 and 100';
    END IF;
IF current_setting('darts_load.hearings_with_start_stop_events')::BIGINT > current_setting('darts_load.hearings_per_day')::BIGINT
       OR current_setting('darts_load.hearings_with_pause_resume_events')::BIGINT > current_setting('darts_load.hearings_per_day')::BIGINT THEN
        RAISE EXCEPTION 'Start/stop and pause/resume hearing event counts must be no more than hearings_per_day';
    END IF;
    IF (SELECT COUNT(*)
        FROM darts.event_handler
        WHERE (evh_id, event_name) IN (
            (39, 'Hearing started'), (40, 'Hearing ended'),
            (41, 'Hearing paused'), (42, 'Hearing resumed'),
            (55, 'Judge directed on reporting restrictions'), (79, 'Archive Case')
        )) <> 6 THEN
        RAISE EXCEPTION 'Expected PostgreSQL event handlers 39-42, 55, and 79';
    END IF;
    IF NOT EXISTS (
        SELECT 1
        FROM darts.courtroom
        WHERE courtroom_name LIKE 'MAGS AUDIO LINKING COURTROOM %'
    ) THEN
        RAISE EXCEPTION 'Run delete_data_setup_courthouses_courtrooms.sql first; no Magistrates courtrooms found';
    END IF;
CREATE TEMP TABLE mags_populate_courtrooms ON COMMIT DROP AS
SELECT ROW_NUMBER() OVER (ORDER BY ctr_id) - 1 AS courtroom_index,
       ctr_id,
       cth_id
FROM darts.courtroom
WHERE courtroom_name LIKE 'MAGS AUDIO LINKING COURTROOM %';

CREATE TEMP TABLE mags_populate_hearing_rows ON COMMIT DROP AS
WITH config AS (
    SELECT current_setting('darts_load.populate_date')::DATE AS populate_date,
           current_setting('darts_load.hearings_per_day')::BIGINT AS hearings_per_day,
           current_setting('darts_load.hearings_with_start_stop_events')::BIGINT AS start_stop_hearing_count,
           current_setting('darts_load.hearings_with_pause_resume_events')::BIGINT AS pause_resume_hearing_count,
           current_setting('darts_load.other_events_per_day')::BIGINT AS other_events_per_day,
           current_setting('darts_load.new_case_percentage')::NUMERIC AS new_case_percentage,
           COUNT(*)::BIGINT AS courtroom_count
    FROM mags_populate_courtrooms
), assigned_hearings AS (
    SELECT generated.hearing_index,
           rooms.ctr_id,
           rooms.cth_id,
           generated.hearing_index / config.courtroom_count AS courtroom_slot,
           COUNT(*) OVER (PARTITION BY rooms.ctr_id) AS hearings_in_courtroom,
           ROUND(config.hearings_per_day * config.new_case_percentage / 100)::BIGINT AS new_case_hearing_count,
           (
               FLOOR(
                   (generated.hearing_index + 1)::NUMERIC * config.start_stop_hearing_count /
                   config.hearings_per_day
               ) - FLOOR(
                   generated.hearing_index::NUMERIC * config.start_stop_hearing_count /
                   config.hearings_per_day
               )
           ) = 1 AS has_start_stop,
           (
               FLOOR(
                   (generated.hearing_index + 1)::NUMERIC * config.other_events_per_day /
                   config.hearings_per_day
               ) - FLOOR(
                   generated.hearing_index::NUMERIC * config.other_events_per_day /
                   config.hearings_per_day
               )
           )::BIGINT AS other_events_for_hearing,
           config.populate_date,
           config.start_stop_hearing_count,
           config.pause_resume_hearing_count
    FROM config
    CROSS JOIN GENERATE_SERIES(0, config.hearings_per_day - 1) AS generated(hearing_index)
    JOIN mags_populate_courtrooms rooms
      ON rooms.courtroom_index = generated.hearing_index % config.courtroom_count
), ranked_hearings AS (
    SELECT assigned_hearings.*,
           hearing_index < new_case_hearing_count AS is_new_case,
           SUM(CASE WHEN has_start_stop THEN 1 ELSE 0 END)
               OVER (ORDER BY hearing_index) AS start_stop_rank,
           SUM(CASE WHEN hearing_index >= new_case_hearing_count THEN 1 ELSE 0 END)
               OVER (PARTITION BY ctr_id ORDER BY hearing_index) AS reused_case_rank
    FROM assigned_hearings
), event_assignment AS (
    SELECT ranked_hearings.*,
           has_start_stop AND start_stop_hearing_count > 0 AND
           FLOOR(start_stop_rank::NUMERIC * pause_resume_hearing_count /
                 NULLIF(start_stop_hearing_count, 0)) >
           FLOOR((start_stop_rank - 1)::NUMERIC * pause_resume_hearing_count /
                 NULLIF(start_stop_hearing_count, 0)) AS has_pause_resume
    FROM ranked_hearings
), scheduled_hearings AS (
    SELECT event_assignment.*,
           FLOOR(
               courtroom_slot * 15 /
               GREATEST(hearings_in_courtroom - 1, 1)
           )::INTEGER AS first_media_chunk
    FROM event_assignment
), reuse_courtrooms AS (
    SELECT DISTINCT cth_id, ctr_id
    FROM scheduled_hearings
    WHERE NOT is_new_case
), eligible_reuse_cases AS (
    SELECT reuse_courtrooms.cth_id,
           reuse_courtrooms.ctr_id,
           eligible_cases.cas_id,
           ROW_NUMBER() OVER (
               PARTITION BY reuse_courtrooms.cth_id, reuse_courtrooms.ctr_id
               ORDER BY RANDOM()
           ) AS reused_case_rank
    FROM reuse_courtrooms
    CROSS JOIN (
        SELECT current_setting('darts_load.populate_date')::DATE AS populate_date
    ) config
    JOIN darts.court_case eligible_cases
      ON eligible_cases.cth_id = reuse_courtrooms.cth_id
     AND eligible_cases.case_number LIKE 'MAGS-DAY-%'
     AND eligible_cases.case_number >= 'MAGS-DAY-' ||
         TO_CHAR((config.populate_date - INTERVAL '2 months')::DATE, 'YYYYMMDD') || '-'
     AND eligible_cases.case_number < 'MAGS-DAY-' ||
         TO_CHAR(config.populate_date, 'YYYYMMDD') || '-'
     AND NOT EXISTS (
         SELECT 1
         FROM darts.hearing same_day_hearing
         WHERE same_day_hearing.cas_id = eligible_cases.cas_id
           AND same_day_hearing.ctr_id = reuse_courtrooms.ctr_id
           AND same_day_hearing.hearing_date = config.populate_date
     )
), hearing_ids AS MATERIALIZED (
    SELECT COALESCE(
               CASE WHEN scheduled_hearings.is_new_case THEN nextval('darts.cas_seq') END,
               eligible_reuse_cases.cas_id
           ) AS cas_id,
           nextval('darts.hea_seq') AS hea_id,
           scheduled_hearings.*
    FROM scheduled_hearings
    LEFT JOIN eligible_reuse_cases
      ON NOT scheduled_hearings.is_new_case
     AND eligible_reuse_cases.cth_id = scheduled_hearings.cth_id
     AND eligible_reuse_cases.ctr_id = scheduled_hearings.ctr_id
     AND eligible_reuse_cases.reused_case_rank = scheduled_hearings.reused_case_rank
)
SELECT cas_id,
       hea_id,
       hearing_index,
       ctr_id,
       cth_id,
       populate_date AS hearing_date,
       first_media_chunk,
       TIME '09:00' + first_media_chunk * INTERVAL '30 minutes' AS scheduled_start_time,
       (populate_date + TIME '09:00' + first_media_chunk * INTERVAL '30 minutes')
           AT TIME ZONE 'UTC' AS hearing_start_ts,
       has_start_stop,
       has_pause_resume,
       other_events_for_hearing,
       CASE WHEN is_new_case THEN
           'MAGS-DAY-' || TO_CHAR(populate_date, 'YYYYMMDD') || '-' || cas_id::TEXT
       END AS case_number,
       is_new_case
FROM hearing_ids;

IF EXISTS (SELECT 1 FROM mags_populate_hearing_rows WHERE cas_id IS NULL) THEN
    RAISE EXCEPTION 'Not enough eligible Magistrates cases from the previous two months for the requested reused hearings';
END IF;

INSERT INTO darts.court_case (
    cas_id, cth_id, case_number, case_closed, interpreter_used,
    created_ts, created_by, last_modified_ts, last_modified_by,
    is_retention_updated, is_deleted, is_data_anonymised
)
SELECT cas_id, cth_id, case_number, false, false,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0, false, false, false
FROM mags_populate_hearing_rows
WHERE is_new_case;

INSERT INTO darts.hearing (
    hea_id, cas_id, ctr_id, hearing_date, scheduled_start_time, hearing_is_actual,
    created_ts, created_by, last_modified_ts, last_modified_by
)
SELECT hea_id, cas_id, ctr_id, hearing_date, scheduled_start_time, true,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0
FROM mags_populate_hearing_rows;

CREATE TEMP TABLE mags_populate_unallocated_case_rows ON COMMIT DROP AS
WITH courthouses AS (
    SELECT DISTINCT courtrooms.cth_id,
           'UM-' || TO_CHAR(
               current_setting('darts_load.populate_date')::DATE, 'YYYYMMDD'
           ) || '-' || courtrooms.cth_id::TEXT AS case_number
    FROM mags_populate_courtrooms courtrooms
), identified_cases AS (
    SELECT courthouses.cth_id,
           courthouses.case_number,
           existing_case.cas_id IS NULL AS needs_insert,
           CASE
               WHEN existing_case.cas_id IS NULL THEN nextval('darts.cas_seq')
               ELSE existing_case.cas_id
           END AS cas_id
    FROM courthouses
    LEFT JOIN LATERAL (
        SELECT court_case.cas_id
        FROM darts.court_case court_case
        WHERE court_case.cth_id = courthouses.cth_id
          AND court_case.case_number = courthouses.case_number
        ORDER BY court_case.cas_id
        LIMIT 1
    ) existing_case ON TRUE
)
SELECT cas_id, cth_id, case_number, needs_insert
FROM identified_cases;

INSERT INTO darts.court_case (
    cas_id, cth_id, case_number, case_closed, interpreter_used,
    created_ts, created_by, last_modified_ts, last_modified_by,
    is_retention_updated, is_deleted, is_data_anonymised
)
SELECT cas_id, cth_id, case_number, false, false,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0, false, false, false
FROM mags_populate_unallocated_case_rows
WHERE needs_insert;

CREATE TEMP TABLE mags_populate_unallocated_hearing_rows ON COMMIT DROP AS
WITH identified_hearings AS (
    SELECT unallocated_cases.cas_id,
           courtrooms.ctr_id,
           courtrooms.cth_id,
           current_setting('darts_load.populate_date')::DATE AS hearing_date,
           TIME '09:00' AS scheduled_start_time,
           existing_hearing.hea_id IS NULL AS needs_insert,
           CASE
               WHEN existing_hearing.hea_id IS NULL THEN nextval('darts.hea_seq')
               ELSE existing_hearing.hea_id
           END AS hea_id
    FROM mags_populate_courtrooms courtrooms
    JOIN mags_populate_unallocated_case_rows unallocated_cases
      ON unallocated_cases.cth_id = courtrooms.cth_id
    LEFT JOIN LATERAL (
        SELECT hearing.hea_id
        FROM darts.hearing hearing
        WHERE hearing.cas_id = unallocated_cases.cas_id
          AND hearing.ctr_id = courtrooms.ctr_id
          AND hearing.hearing_date = current_setting('darts_load.populate_date')::DATE
        ORDER BY hearing.hea_id
        LIMIT 1
    ) existing_hearing ON TRUE
)
SELECT hea_id, cas_id, ctr_id, cth_id, hearing_date, scheduled_start_time, needs_insert
FROM identified_hearings;

INSERT INTO darts.hearing (
    hea_id, cas_id, ctr_id, hearing_date, scheduled_start_time, hearing_is_actual,
    created_ts, created_by, last_modified_ts, last_modified_by
)
SELECT hea_id, cas_id, ctr_id, hearing_date, scheduled_start_time, true,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0
FROM mags_populate_unallocated_hearing_rows
WHERE needs_insert;

CREATE TEMP TABLE mags_populate_media_rows ON COMMIT DROP AS
WITH media_chunks AS (
    SELECT courtrooms.courtroom_index,
           courtrooms.ctr_id,
           chunks.chunk_index,
           ROW_NUMBER() OVER (ORDER BY courtrooms.courtroom_index, chunks.chunk_index) - 1 AS media_index
    FROM mags_populate_courtrooms courtrooms
    CROSS JOIN GENERATE_SERIES(0, 17) AS chunks(chunk_index)
), identified_chunks AS (
    SELECT media_chunks.*,
           (current_setting('darts_load.populate_date')::DATE + TIME '09:00' +
               chunk_index * INTERVAL '30 minutes') AT TIME ZONE 'UTC' AS start_ts,
           (current_setting('darts_load.populate_date')::DATE + TIME '09:30' +
               chunk_index * INTERVAL '30 minutes') AT TIME ZONE 'UTC' AS end_ts,
           'mags-day-' || TO_CHAR(
               current_setting('darts_load.populate_date')::DATE, 'YYYYMMDD'
           ) || '-' || ctr_id::TEXT || '-' || chunk_index::TEXT || '.mp4' AS media_file
    FROM media_chunks
), media_ids AS (
    SELECT CASE
               WHEN existing_media.med_id IS NULL THEN nextval('darts.med_seq')
               ELSE existing_media.med_id
           END AS med_id,
           identified_chunks.*,
           existing_media.med_id IS NULL AS needs_insert
    FROM identified_chunks
    LEFT JOIN LATERAL (
        SELECT existing_media.med_id
        FROM darts.media existing_media
        WHERE existing_media.ctr_id = identified_chunks.ctr_id
          AND existing_media.media_file = identified_chunks.media_file
        ORDER BY existing_media.med_id
        LIMIT 1
    ) existing_media ON TRUE
)
SELECT med_id, media_index, courtroom_index, ctr_id, chunk_index,
       start_ts, end_ts, media_file, needs_insert
FROM media_ids;

INSERT INTO darts.media (
    med_id, ctr_id, channel, total_channels, start_ts, end_ts,
    media_file, media_format, file_size, media_type,
    is_hidden, is_deleted, is_current,
    created_ts, created_by, last_modified_ts, last_modified_by
)
SELECT med_id, ctr_id, 1, 1, start_ts, end_ts,
       media_file,
       'mp4', 1000000, 'A', false, false, true,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0
FROM mags_populate_media_rows
WHERE needs_insert;

CREATE TEMP TABLE mags_populate_event_rows ON COMMIT DROP AS
WITH lifecycle_events AS (
    SELECT hearing.hearing_index,
           hearing.cas_id,
           hearing.hea_id,
           hearing.ctr_id,
           1 AS event_order,
           hearing.hearing_start_ts,
           39 AS evh_id
    FROM mags_populate_hearing_rows hearing
    WHERE hearing.has_start_stop
    UNION ALL
    SELECT hearing.hearing_index,
           hearing.cas_id,
           hearing.hea_id,
           hearing.ctr_id,
           2,
           hearing.hearing_start_ts,
           41
    FROM mags_populate_hearing_rows hearing
    WHERE hearing.has_pause_resume
    UNION ALL
    SELECT hearing.hearing_index,
           hearing.cas_id,
           hearing.hea_id,
           hearing.ctr_id,
           3,
           hearing.hearing_start_ts,
           42
    FROM mags_populate_hearing_rows hearing
    WHERE hearing.has_pause_resume
    UNION ALL
    SELECT hearing.hearing_index,
           hearing.cas_id,
           hearing.hea_id,
           hearing.ctr_id,
           4,
           hearing.hearing_start_ts,
           40
    FROM mags_populate_hearing_rows hearing
    WHERE hearing.has_start_stop
), other_event_positions AS (
    SELECT hearing.hearing_index,
           hearing.cas_id,
           hearing.hea_id,
           hearing.ctr_id,
           generated.other_event_position,
           ROW_NUMBER() OVER (
               ORDER BY hearing.hearing_index, generated.other_event_position
           ) - 1 AS other_event_index,
           hearing.hearing_start_ts
    FROM mags_populate_hearing_rows hearing
    CROSS JOIN LATERAL GENERATE_SERIES(
        0,
        hearing.other_events_for_hearing - 1
    ) AS generated(other_event_position)
), all_events AS (
    SELECT hearing_index, cas_id, hea_id, ctr_id,
           event_order,
           hearing_start_ts,
           evh_id
    FROM lifecycle_events
    UNION ALL
    SELECT hearing_index, cas_id, hea_id, ctr_id,
           5 + other_event_position,
           hearing_start_ts,
           -- Alternate IDs 79 (Archive Case) and 55 (reporting restrictions).
           CASE other_event_index % 2 WHEN 0 THEN 79 ELSE 55 END
    FROM other_event_positions
), ordered_events AS (
    SELECT all_events.*,
           ROW_NUMBER() OVER (
               PARTITION BY hearing_index
               ORDER BY event_order
           ) AS event_minute
    FROM all_events
)
SELECT nextval('darts.eve_seq') AS eve_id,
       nextval('darts.elc_seq') AS elc_id,
       cas_id,
       hea_id,
       ctr_id,
       evh_id,
       hearing_start_ts + event_minute * INTERVAL '1 minute' AS event_ts
FROM ordered_events;

CREATE TEMP TABLE mags_populate_media_links ON COMMIT DROP AS
WITH hearing_intervals AS (
    SELECT events.hea_id,
           events.cas_id,
           events.ctr_id,
           MIN(events.event_ts) FILTER (WHERE events.evh_id = 39) AS hearing_start_ts,
           MAX(events.event_ts) FILTER (WHERE events.evh_id = 40) AS hearing_end_ts
    FROM mags_populate_event_rows events
    GROUP BY events.hea_id, events.cas_id, events.ctr_id
    HAVING COUNT(*) FILTER (WHERE events.evh_id = 39) > 0
       AND COUNT(*) FILTER (WHERE events.evh_id = 40) > 0
)
SELECT nextval('darts.mlc_seq') AS mlc_id,
       media.med_id,
       hearings.cas_id,
       hearings.hea_id
FROM hearing_intervals hearings
JOIN mags_populate_media_rows media
  ON media.ctr_id = hearings.ctr_id
 AND media.start_ts < hearings.hearing_end_ts + INTERVAL '30 minutes'
 AND media.end_ts > hearings.hearing_start_ts - INTERVAL '30 minutes';

INSERT INTO darts.event (
    eve_id, ctr_id, evh_id, event_id, event_text, event_ts,
    created_ts, created_by, last_modified_ts, last_modified_by,
    is_current, is_log_entry, is_data_anonymised
)
SELECT eve_id, ctr_id, evh_id, eve_id, 'Magistrates day population event', event_ts,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0, true, false, false
FROM mags_populate_event_rows;

INSERT INTO darts.event_linked_case (elc_id, eve_id, cas_id)
SELECT elc_id, eve_id, cas_id
FROM mags_populate_event_rows;

INSERT INTO darts.hearing_event_ae (hea_id, eve_id)
SELECT hea_id, eve_id
FROM mags_populate_event_rows;

INSERT INTO darts.media_linked_case (mlc_id, med_id, cas_id, source, created_ts, created_by)
SELECT mlc_id, med_id, cas_id, 2, CURRENT_TIMESTAMP, 0
FROM mags_populate_media_links;

INSERT INTO darts.hearing_media_ae (hea_id, med_id)
SELECT hea_id, med_id
FROM mags_populate_media_links
ON CONFLICT DO NOTHING;

INSERT INTO darts.hearing_media_ae (hea_id, med_id)
SELECT unallocated_hearings.hea_id, media.med_id
FROM mags_populate_unallocated_hearing_rows unallocated_hearings
JOIN mags_populate_media_rows media
  ON media.ctr_id = unallocated_hearings.ctr_id
ON CONFLICT DO NOTHING;

INSERT INTO darts.media_linked_case (mlc_id, med_id, cas_id, source, created_ts, created_by)
SELECT nextval('darts.mlc_seq'), unallocated_media.med_id, unallocated_media.cas_id, 2, CURRENT_TIMESTAMP, 0
FROM (
    SELECT DISTINCT unallocated_cases.cas_id, media.med_id
    FROM mags_populate_unallocated_case_rows unallocated_cases
    JOIN mags_populate_courtrooms courtrooms
      ON courtrooms.cth_id = unallocated_cases.cth_id
    JOIN mags_populate_media_rows media
      ON media.ctr_id = courtrooms.ctr_id
) unallocated_media
WHERE NOT EXISTS (
    SELECT 1
    FROM darts.media_linked_case existing_link
    WHERE existing_link.med_id = unallocated_media.med_id
      AND existing_link.cas_id = unallocated_media.cas_id
);
DROP TABLE IF EXISTS mags_populate_event_rows;
DROP TABLE IF EXISTS mags_populate_media_links;
DROP TABLE IF EXISTS mags_populate_unallocated_hearing_rows;
DROP TABLE IF EXISTS mags_populate_unallocated_case_rows;
DROP TABLE IF EXISTS mags_populate_media_rows;
DROP TABLE IF EXISTS mags_populate_hearing_rows;
DROP TABLE IF EXISTS mags_populate_courtrooms;
END;
$procedure$;

-- Create procedure to loop across desired date range
-- Commits each day individually
CREATE OR REPLACE PROCEDURE darts.populate_mags_audio_linking_for_date_range(
    p_start_date DATE,
    p_end_date DATE,
    p_hearings_per_day BIGINT,
    p_hearings_with_start_stop_events BIGINT,
    p_hearings_with_pause_resume_events BIGINT,
    p_other_events_per_day BIGINT,
    p_new_case_percentage NUMERIC
)
LANGUAGE plpgsql
AS $procedure$
DECLARE
v_populate_date DATE;
BEGIN
    IF p_start_date IS NULL OR p_end_date IS NULL OR p_start_date > p_end_date THEN
        RAISE EXCEPTION 'The start date and end date must be supplied, and start date must not be after end date';
END IF;

FOR v_populate_date IN
SELECT generated_date::DATE
FROM GENERATE_SERIES(p_start_date, p_end_date - 1, INTERVAL '1 day') AS generated(generated_date)
    LOOP
        RAISE NOTICE 'Populating Magistrates data for %', v_populate_date;
CALL darts.populate_mags_day(
    v_populate_date,
    p_hearings_per_day,
    p_hearings_with_start_stop_events,
    p_hearings_with_pause_resume_events,
    p_other_events_per_day,
    p_new_case_percentage
);
COMMIT;
END LOOP;
END;
$procedure$;
