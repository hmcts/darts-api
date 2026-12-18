-- Creates the procedure that populates one crown court day.
-- Run delete_data_setup_courthouses_courtrooms.sql before calling this procedure.

CREATE OR REPLACE PROCEDURE darts.populate_crown_day(
    p_populate_date DATE,
    p_hearings_per_day BIGINT,
    p_total_events_per_day_excl_start_stop BIGINT,
    p_new_case_percentage NUMERIC,
    p_no_of_hearings_linked_to_each_media_record BIGINT
)
LANGUAGE plpgsql
AS $procedure$
BEGIN
    PERFORM set_config('darts_load.populate_date', p_populate_date::TEXT, true);
    PERFORM set_config('darts_load.hearings_per_day', p_hearings_per_day::TEXT, true);
    PERFORM set_config('darts_load.total_events_per_day_excl_start_stop', p_total_events_per_day_excl_start_stop::TEXT, true);
    PERFORM set_config('darts_load.new_case_percentage', p_new_case_percentage::TEXT, true);
    PERFORM set_config('darts_load.no_of_hearings_linked_to_each_media', p_no_of_hearings_linked_to_each_media_record::TEXT, true);
    IF p_new_case_percentage IS NULL OR p_new_case_percentage < 0 OR p_new_case_percentage > 100 THEN
        RAISE EXCEPTION 'The new case percentage must be between 0 and 100';
END IF;
IF (SELECT COUNT(*)
    FROM darts.event_handler
    WHERE (evh_id, event_name) IN (
                                   (39, 'Hearing started'), (40, 'Hearing ended'),
                                   (41, 'Hearing paused'), (42, 'Hearing resumed')
        )) <> 4 THEN
        RAISE EXCEPTION 'Expected PostgreSQL event handlers 39-42 for hearing start/end/pause/resume';
END IF;
    IF NOT EXISTS (
        SELECT 1
        FROM darts.courtroom
        WHERE courtroom_name LIKE 'CROWN AUDIO LINKING COURTROOM %'
    ) THEN
        RAISE EXCEPTION 'Run delete_data_setup_courthouses_courtrooms.sql first; no Crown courtrooms found';
END IF;
CREATE TEMP TABLE crown_populate_courtrooms ON COMMIT DROP AS
SELECT ROW_NUMBER() OVER (ORDER BY ctr_id) - 1 AS courtroom_index,
    ctr_id,
       cth_id
FROM darts.courtroom
WHERE courtroom_name LIKE 'CROWN AUDIO LINKING COURTROOM %';

CREATE TEMP TABLE crown_populate_hearing_rows ON COMMIT DROP AS
WITH config AS (
    SELECT current_setting('darts_load.populate_date')::DATE AS populate_date,
           current_setting('darts_load.hearings_per_day')::BIGINT AS hearings_per_day,
           current_setting('darts_load.total_events_per_day_excl_start_stop')::BIGINT AS total_events_per_day_excl_start_stop,
           current_setting('darts_load.new_case_percentage')::NUMERIC AS new_case_percentage,
           COUNT(*)::BIGINT AS courtroom_count
    FROM crown_populate_courtrooms
), assigned_hearings AS (
    SELECT generated.hearing_index,
           rooms.ctr_id,
           rooms.cth_id,
           generated.hearing_index / config.courtroom_count AS courtroom_slot,
           COUNT(*) OVER (PARTITION BY rooms.ctr_id) AS hearings_in_courtroom,
           ROUND(config.hearings_per_day * config.new_case_percentage / 100)::BIGINT AS new_case_hearing_count,
           2 + config.total_events_per_day_excl_start_stop / config.hearings_per_day
               + CASE WHEN generated.hearing_index <
                               config.total_events_per_day_excl_start_stop % config.hearings_per_day
                      THEN 1 ELSE 0 END AS events_for_hearing,
           4 AS media_for_hearing,
           config.populate_date
    FROM config
    CROSS JOIN GENERATE_SERIES(0, config.hearings_per_day - 1) AS generated(hearing_index)
    JOIN crown_populate_courtrooms rooms
      ON rooms.courtroom_index = generated.hearing_index % config.courtroom_count
), ranked_hearings AS (
    SELECT assigned_hearings.*,
           hearing_index < new_case_hearing_count AS is_new_case,
           SUM(CASE WHEN hearing_index >= new_case_hearing_count THEN 1 ELSE 0 END)
               OVER (PARTITION BY ctr_id ORDER BY hearing_index) AS reused_case_rank
    FROM assigned_hearings
), reuse_courtrooms AS (
    SELECT DISTINCT cth_id, ctr_id
    FROM ranked_hearings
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
     AND eligible_cases.case_number LIKE 'CROWN-DAY-%'
     AND eligible_cases.case_number >= 'CROWN-DAY-' ||
         TO_CHAR((config.populate_date - INTERVAL '2 months')::DATE, 'YYYYMMDD') || '-'
     AND eligible_cases.case_number < 'CROWN-DAY-' ||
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
               CASE WHEN ranked_hearings.is_new_case THEN nextval('darts.cas_seq') END,
               eligible_reuse_cases.cas_id
           ) AS cas_id,
           nextval('darts.hea_seq') AS hea_id,
           ranked_hearings.*
    FROM ranked_hearings
    LEFT JOIN eligible_reuse_cases
      ON NOT ranked_hearings.is_new_case
     AND eligible_reuse_cases.cth_id = ranked_hearings.cth_id
     AND eligible_reuse_cases.ctr_id = ranked_hearings.ctr_id
     AND eligible_reuse_cases.reused_case_rank = ranked_hearings.reused_case_rank
)
SELECT cas_id,
       hea_id,
       hearing_index,
       ctr_id,
       cth_id,
       populate_date AS hearing_date,
       TIME '06:00' + (
           -- 900 is the courtroom day (set at 15 hours) in minutes
           -- So a courtroom with five hearings gets slots starting at 06:00, 09:00, 12:00, 15:00, and 18:00.
           -- A courtroom with four hearings gets slots starting at 06:00, 09:45, 13:30, and 17:15
           (courtroom_slot * 900 / hearings_in_courtroom) * INTERVAL '1 minute'
    ) AS scheduled_start_time,
    (populate_date + TIME '06:00' + (
    (courtroom_slot * 900 / hearings_in_courtroom) * INTERVAL '1 minute'
    )) AT TIME ZONE 'UTC' AS hearing_start_ts,
    events_for_hearing,
    media_for_hearing,
    CASE WHEN is_new_case THEN
    'CROWN-DAY-' || TO_CHAR(populate_date, 'YYYYMMDD') || '-' || cas_id::TEXT
END AS case_number,
       is_new_case
FROM hearing_ids;

IF EXISTS (SELECT 1 FROM crown_populate_hearing_rows WHERE cas_id IS NULL) THEN
    RAISE EXCEPTION 'Not enough eligible Crown cases from the previous two months for the requested reused hearings';
END IF;

INSERT INTO darts.court_case (
    cas_id, cth_id, case_number, case_closed, interpreter_used,
    created_ts, created_by, last_modified_ts, last_modified_by,
    is_retention_updated, is_deleted, is_data_anonymised
)
SELECT cas_id, cth_id, case_number, false, false,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0, false, false, false
FROM crown_populate_hearing_rows
WHERE is_new_case;

INSERT INTO darts.hearing (
    hea_id, cas_id, ctr_id, hearing_date, scheduled_start_time, hearing_is_actual,
    created_ts, created_by, last_modified_ts, last_modified_by
)
SELECT hea_id, cas_id, ctr_id, hearing_date, scheduled_start_time, true,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0
FROM crown_populate_hearing_rows;

CREATE TEMP TABLE crown_populate_event_rows ON COMMIT DROP AS
WITH event_positions AS (
    -- PostgreSQL fixed IDs: 39=start, 41=pause, 42=resume, 40=end.
    SELECT hearing.cas_id,
           hearing.hea_id,
           hearing.ctr_id,
           hearing.hearing_start_ts,
           hearing.events_for_hearing,
           generated.event_position,
           CASE
               WHEN generated.event_position = 0 THEN 39 -- first event in sequence for hearing
               WHEN generated.event_position = hearing.events_for_hearing - 1 THEN 40 -- last event in sequence for hearing
               WHEN generated.event_position % 2 = 1 THEN 41 -- all other events in sequence are divided between event ids 41 and 42
               ELSE 42
           END AS evh_id,
           hearing.events_for_hearing AS events_per_hearing
    FROM crown_populate_hearing_rows hearing
    CROSS JOIN LATERAL GENERATE_SERIES(0, hearing.events_for_hearing - 1) AS generated(event_position)
)
SELECT nextval('darts.eve_seq') AS eve_id, -- event
       nextval('darts.elc_seq') AS elc_id, -- event_linked_case
       cas_id,
       hea_id,
       ctr_id,
       evh_id,
       hearing_start_ts + (
           (event_position * 60 / events_per_hearing) * INTERVAL '1 minute'
    ) AS event_ts
FROM event_positions;

INSERT INTO darts.event (
    eve_id, ctr_id, evh_id, event_id, event_text, event_ts,
    created_ts, created_by, last_modified_ts, last_modified_by,
    is_current, is_log_entry, is_data_anonymised
)
SELECT eve_id, ctr_id, evh_id, eve_id, 'Crown day population event', event_ts,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0, true, false, false
FROM crown_populate_event_rows;

INSERT INTO darts.event_linked_case (elc_id, eve_id, cas_id)
SELECT elc_id, eve_id, cas_id
FROM crown_populate_event_rows;

INSERT INTO darts.hearing_event_ae (hea_id, eve_id)
SELECT hea_id, eve_id
FROM crown_populate_event_rows;

CREATE TEMP TABLE crown_populate_media_rows ON COMMIT DROP AS
WITH hearing_event_times AS (
    SELECT hea_id,
           MIN(event_ts) FILTER (WHERE evh_id = 39) AS hearing_start_ts,
           MIN(event_ts) FILTER (WHERE evh_id = 40) AS hearing_end_ts
    FROM crown_populate_event_rows
    GROUP BY hea_id
), media_positions AS (
    SELECT hearing.cas_id,
           hearing.hea_id,
           hearing.ctr_id,
           event_times.hearing_start_ts,
           event_times.hearing_end_ts,
           hearing.media_for_hearing,
           generated.media_position
    FROM crown_populate_hearing_rows hearing
    JOIN hearing_event_times event_times
      ON event_times.hea_id = hearing.hea_id
    CROSS JOIN LATERAL GENERATE_SERIES(0, hearing.media_for_hearing - 1) AS generated(media_position)
)
SELECT nextval('darts.med_seq') AS med_id,
       cas_id,
       hea_id,
       ctr_id,
       media_position,
       hearing_start_ts AS start_ts,
       hearing_end_ts AS end_ts
FROM media_positions;

INSERT INTO darts.media (
    med_id, ctr_id, channel, total_channels, start_ts, end_ts,
    media_file, media_format, file_size, media_type,
    is_hidden, is_deleted, is_current,
    created_ts, created_by, last_modified_ts, last_modified_by
)
SELECT med_id, ctr_id, 1, 1, start_ts, end_ts,
       'crown-day-' || TO_CHAR(start_ts AT TIME ZONE 'UTC', 'YYYYMMDD') || '-' ||
       cas_id::TEXT || '-' || hea_id::TEXT || '-' || media_position::TEXT || '.mp2',
    'mp2', 1000000, 'A', false, false, true,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0
FROM crown_populate_media_rows;

CREATE TEMP TABLE crown_populate_media_links ON COMMIT DROP AS
-- Link each hearing to its own media and hearings on either side in the same courtroom, controlled by p_no_of_hearings_linked_to_each_media_record.
WITH ranked_hearings AS (
    SELECT hearing.hea_id,
           hearing.cas_id,
           hearing.ctr_id,
           ROW_NUMBER() OVER (
               PARTITION BY hearing.ctr_id
               ORDER BY hearing.scheduled_start_time, hearing.hea_id
           ) AS hearing_rank
    FROM crown_populate_hearing_rows hearing
), media_link_config AS (
    SELECT current_setting('darts_load.no_of_hearings_linked_to_each_media')::BIGINT AS no_of_hearings_linked_to_each_media
), neighboring_hearings AS (
    SELECT current_hearing.hea_id AS target_hea_id,
           current_hearing.cas_id AS target_cas_id,
           neighboring_hearing.hea_id AS media_source_hea_id
    FROM ranked_hearings current_hearing
    CROSS JOIN media_link_config config
    JOIN ranked_hearings neighboring_hearing
      ON neighboring_hearing.ctr_id = current_hearing.ctr_id
     AND neighboring_hearing.hearing_rank BETWEEN current_hearing.hearing_rank -
                                                     (config.no_of_hearings_linked_to_each_media / 2)
                                                AND current_hearing.hearing_rank +
                                                     ((config.no_of_hearings_linked_to_each_media - 1) / 2)
)
SELECT neighboring_hearings.target_hea_id AS hea_id,
       neighboring_hearings.target_cas_id AS cas_id,
       media.med_id
FROM neighboring_hearings
         JOIN crown_populate_media_rows media
              ON media.hea_id = neighboring_hearings.media_source_hea_id;

INSERT INTO darts.media_linked_case (mlc_id, med_id, cas_id, source, created_ts, created_by)
SELECT nextval('darts.mlc_seq'), media_links.med_id, media_links.cas_id, 2, CURRENT_TIMESTAMP, 0
FROM crown_populate_media_links media_links;

INSERT INTO darts.hearing_media_ae (hea_id, med_id)
SELECT hea_id, med_id
FROM crown_populate_media_links;
DROP TABLE IF EXISTS crown_populate_media_rows;
DROP TABLE IF EXISTS crown_populate_media_links;
DROP TABLE IF EXISTS crown_populate_event_rows;
DROP TABLE IF EXISTS crown_populate_hearing_rows;
DROP TABLE IF EXISTS crown_populate_courtrooms;
END;
$procedure$;

-- Create procedure to loop across desired date range
-- Commits each day individually
CREATE OR REPLACE PROCEDURE darts.populate_crown_audio_linking_for_date_range(
    p_start_date DATE,
    p_end_date DATE,
    p_hearings_per_day BIGINT,
    p_total_events_per_day_excl_start_stop BIGINT,
    p_new_case_percentage NUMERIC,
    p_no_of_hearings_linked_to_each_media_record BIGINT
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
        RAISE NOTICE 'Populating Crown data for %', v_populate_date;
CALL darts.populate_crown_day(
    v_populate_date,
    p_hearings_per_day,
    p_total_events_per_day_excl_start_stop,
    p_new_case_percentage,
    p_no_of_hearings_linked_to_each_media_record
);
COMMIT;
END LOOP;
END;
$procedure$;
