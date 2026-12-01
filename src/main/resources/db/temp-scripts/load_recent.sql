-- Run after delete_data_setup_courthouses_courtrooms.sql and populate_mags_day.sql.
-- This script creates recent cases, hearings, events, and links to the existing media chunks.
-- Change start_date (inclusive) and end_date (exclusive) to adjust the load range.

SET darts_load.start_date = '2026-01-01';
SET darts_load.end_date = '2026-01-02';

BEGIN;

DROP TABLE IF EXISTS mags_recent_media_links, mags_recent_media_rows, mags_recent_event_rows,
                     mags_recent_hearings, mags_recent_case_rows, mags_recent_courtrooms,
                     mags_recent_courthouses, mags_recent_ids, mags_recent_event_handlers;

DO $$
BEGIN
    IF current_setting('darts_load.start_date')::DATE >=
       current_setting('darts_load.end_date')::DATE THEN
        RAISE EXCEPTION 'start_date must be before end_date; end_date is exclusive';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM user_account WHERE usr_id = 0) THEN
        RAISE EXCEPTION 'System user 0 is required for generated audit fields';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM courthouse
                   WHERE courthouse_name LIKE 'MAGS AUDIO LINKING COURTHOUSE %') THEN
        RAISE EXCEPTION 'Run delete_data_setup_courthouses_courtrooms.sql first';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM courtroom
                   WHERE courtroom_name LIKE 'MAGS AUDIO LINKING COURTROOM %') THEN
        RAISE EXCEPTION 'Run delete_data_setup_courthouses_courtrooms.sql first';
    END IF;
    IF EXISTS (
        SELECT 1
        FROM courtroom rooms
        CROSS JOIN GENERATE_SERIES(
            0,
            current_setting('darts_load.end_date')::DATE -
                current_setting('darts_load.start_date')::DATE - 1
        ) AS days(day_index)
        CROSS JOIN GENERATE_SERIES(0, 17) AS chunks(chunk_index)
        WHERE rooms.courtroom_name LIKE 'MAGS AUDIO LINKING COURTROOM %'
          AND NOT EXISTS (
              SELECT 1
              FROM media existing_media
              WHERE existing_media.ctr_id = rooms.ctr_id
                AND existing_media.media_file = 'mags-day-' || TO_CHAR(
                    current_setting('darts_load.start_date')::DATE + days.day_index::INTEGER,
                    'YYYYMMDD'
                ) || '-' || rooms.ctr_id::TEXT || '-' || chunks.chunk_index::TEXT || '.mp4'
          )
    ) THEN
        RAISE EXCEPTION 'Expected Magistrates media chunks are missing; run populate_mags_day.sql for the requested date range first';
    END IF;
    IF EXISTS (SELECT 1 FROM court_case WHERE case_number LIKE 'MAG-RECENT-LOAD-%') THEN
        RAISE EXCEPTION 'Recent-load rows already exist; run cleanup_recent.sql before loading again';
    END IF;
END; $$;

CREATE TEMP TABLE mags_recent_event_handlers ON COMMIT DROP AS
SELECT event_type, evh_id
FROM event_handler
WHERE (event_type, event_name) IN (
    ('1100', 'Hearing started'), ('1400', 'Hearing paused'),
    ('1500', 'Hearing resumed'), ('1200', 'Hearing ended')
);

CREATE TEMP TABLE mags_recent_ids (
    case_start BIGINT,
    hearing_start BIGINT,
    event_start BIGINT,
    event_link_start BIGINT,
    media_link_start BIGINT
) ON COMMIT DROP;

DO $$
DECLARE
    start_date DATE := current_setting('darts_load.start_date')::DATE;
    end_date DATE := current_setting('darts_load.end_date')::DATE;
    date_count BIGINT := end_date - start_date;
    courtroom_count BIGINT;
    cases_per_room_day BIGINT := 15;
    hearings_per_room_day BIGINT := 14;
    events_per_room_day BIGINT := 35;
    media_links_per_room_day BIGINT := 36;
    case_id BIGINT;
    hearing_id BIGINT;
    event_id BIGINT;
    event_link_id BIGINT;
    media_link_id BIGINT;
    total_cases BIGINT;
    total_hearings BIGINT;
    total_events BIGINT;
    total_media_links BIGINT;
BEGIN
    SELECT COUNT(*) INTO courtroom_count
    FROM courtroom
    WHERE courtroom_name LIKE 'MAGS AUDIO LINKING COURTROOM %';

    total_cases := date_count * courtroom_count * cases_per_room_day;
    total_hearings := date_count * courtroom_count * hearings_per_room_day;
    total_events := date_count * courtroom_count * events_per_room_day;
    total_media_links := date_count * courtroom_count * media_links_per_room_day;

    case_id := nextval('darts.cas_seq');
    PERFORM setval('darts.cas_seq', case_id + total_cases - 1, true);
    hearing_id := nextval('darts.hea_seq');
    PERFORM setval('darts.hea_seq', hearing_id + total_hearings - 1, true);
    event_id := nextval('darts.eve_seq');
    PERFORM setval('darts.eve_seq', event_id + total_events - 1, true);
    event_link_id := nextval('darts.elc_seq');
    PERFORM setval('darts.elc_seq', event_link_id + total_events - 1, true);
    media_link_id := nextval('darts.mlc_seq');
    PERFORM setval('darts.mlc_seq', media_link_id + total_media_links - 1, true);

    INSERT INTO mags_recent_ids VALUES (
        case_id, hearing_id, event_id, event_link_id, media_link_id
    );
END; $$;

CREATE TEMP TABLE mags_recent_courthouses ON COMMIT DROP AS
SELECT ROW_NUMBER() OVER (ORDER BY cth_id) - 1 AS courthouse_index,
       cth_id
FROM courthouse
WHERE courthouse_name LIKE 'MAGS AUDIO LINKING COURTHOUSE %';

CREATE TEMP TABLE mags_recent_courtrooms ON COMMIT DROP AS
SELECT ROW_NUMBER() OVER (ORDER BY room.ctr_id) - 1 AS courtroom_index,
       room.ctr_id,
       courts.courthouse_index,
       room.cth_id
FROM courtroom room
JOIN mags_recent_courthouses courts ON courts.cth_id = room.cth_id
WHERE room.courtroom_name LIKE 'MAGS AUDIO LINKING COURTROOM %';

CREATE TEMP TABLE mags_recent_case_rows ON COMMIT DROP AS
WITH days AS (
    SELECT day_index,
           current_setting('darts_load.start_date')::DATE + day_index::INTEGER AS load_date
    FROM GENERATE_SERIES(
        0,
        current_setting('darts_load.end_date')::DATE -
            current_setting('darts_load.start_date')::DATE - 1
    ) AS d(day_index)
), case_types AS (
    SELECT case_type, case_offset
    FROM (VALUES ('UNALLOCATED', 0), ('CASE', 1), ('CASE', 2), ('CASE', 3),
                 ('CASE', 4), ('CASE', 5), ('CASE', 6), ('CASE', 7), ('CASE', 8),
                 ('CASE', 9), ('CASE', 10), ('CASE', 11), ('CASE', 12), ('CASE', 13),
                 ('CASE', 14)
    ) AS t(case_type, case_offset)
), config AS (
    SELECT COUNT(*)::BIGINT AS courtroom_count
    FROM mags_recent_courtrooms
)
SELECT ids.case_start + ((days.day_index * config.courtroom_count + rooms.courtroom_index) * 15 +
                         case_types.case_offset) AS cas_id,
       days.day_index,
       days.load_date,
       rooms.courtroom_index,
       rooms.ctr_id,
       rooms.cth_id,
       case_types.case_offset AS case_number_in_room_day,
       case_types.case_type,
       'MAG-RECENT-LOAD-' || case_types.case_type || '-' || TO_CHAR(days.load_date, 'YYYYMMDD') ||
           '-ROOM-' || LPAD((rooms.courtroom_index + 1)::TEXT, 4, '0') ||
           CASE WHEN case_types.case_type = 'UNALLOCATED'
                THEN '-Unallocated Case ' || (rooms.courtroom_index + 1)::TEXT
                ELSE '-CASE-' || case_types.case_offset::TEXT END AS case_number
FROM days
CROSS JOIN mags_recent_courtrooms rooms
CROSS JOIN case_types
CROSS JOIN config
CROSS JOIN mags_recent_ids ids;

INSERT INTO court_case (
    cas_id, cth_id, case_number, case_closed, interpreter_used,
    created_ts, created_by, last_modified_ts, last_modified_by,
    is_retention_updated, is_deleted, is_data_anonymised
)
SELECT cas_id, cth_id, case_number, false, false,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0, false, false, false
FROM mags_recent_case_rows;

CREATE TEMP TABLE mags_recent_hearings ON COMMIT DROP AS
WITH hearing_times AS (
    SELECT hearing_number, start_time
    FROM (VALUES
        (1, TIME '09:00'), (2, TIME '09:03'), (3, TIME '09:04'),
        (4, TIME '09:07'), (5, TIME '09:10'), (6, TIME '09:12'),
        (7, TIME '12:07'), (8, TIME '12:09'), (9, TIME '12:11'),
        (10, TIME '12:14'), (11, TIME '12:17'), (12, TIME '12:33'),
        (13, TIME '15:00'), (14, TIME '15:31')
    ) AS t(hearing_number, start_time)
), hearing_rows AS (
    SELECT cases.day_index, cases.load_date, cases.courtroom_index,
           cases.ctr_id, cases.cth_id,
           cases.case_number_in_room_day AS hearing_number,
           cases.cas_id, hearing_times.start_time,
           ROW_NUMBER() OVER (
               ORDER BY cases.day_index, cases.courtroom_index, cases.case_number_in_room_day
           ) - 1 AS hearing_index
    FROM mags_recent_case_rows cases
    JOIN hearing_times ON hearing_times.hearing_number = cases.case_number_in_room_day
    WHERE cases.case_type = 'CASE'
)
SELECT ids.hearing_start + hearing_index AS hea_id,
       hearing_index, day_index, load_date, courtroom_index, ctr_id, cth_id,
       hearing_number, cas_id, start_time,
       (load_date + start_time) AT TIME ZONE 'UTC' AS hearing_start_ts
FROM hearing_rows
CROSS JOIN mags_recent_ids ids;

INSERT INTO hearing (
    hea_id, cas_id, ctr_id, hearing_date, scheduled_start_time, hearing_is_actual,
    created_ts, created_by, last_modified_ts, last_modified_by
)
SELECT hea_id, cas_id, ctr_id, load_date, start_time, true,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0
FROM mags_recent_hearings;

CREATE TEMP TABLE mags_recent_event_rows ON COMMIT DROP AS
WITH event_patterns AS (
    SELECT hearing_number, event_position, event_type, minute_of_day
    FROM (VALUES
        (1, 1, '1100', 540), (1, 2, '1400', 542), (1, 3, '1500', 545), (1, 4, '1200', 546),
        (2, 1, '1100', 543), (2, 2, '1200', 544),
        (3, 1, '1100', 544), (3, 2, '1200', 546),
        (4, 1, '1100', 547), (4, 2, '1400', 549), (4, 3, '1500', 552), (4, 4, '1200', 553),
        (5, 1, '1100', 550), (5, 2, '1200', 551),
        (6, 1, '1100', 552), (6, 2, '1200', 726),
        (7, 1, '1100', 727),
        (8, 1, '1100', 729),
        (9, 1, '1100', 731), (9, 2, '1400', 732), (9, 3, '1200', 733),
        (10, 1, '1100', 734), (10, 2, '1500', 735), (10, 3, '1200', 736),
        (11, 1, '1100', 737), (11, 2, '1400', 749),
        (11, 3, '1500', 751), (11, 4, '1200', 752),
        (12, 1, '1100', 753), (12, 2, '1200', 875),
        (13, 1, '1100', 900), (13, 2, '1200', 930),
        (14, 1, '1100', 931), (14, 2, '1200', 933), (14, 3, '1200', 934)
    ) AS pattern(hearing_number, event_position, event_type, minute_of_day)
), indexed_events AS (
    SELECT hearings.*,
           patterns.event_position,
           patterns.event_type,
           (hearings.load_date + TIME '00:00' + patterns.minute_of_day * INTERVAL '1 minute')
               AT TIME ZONE 'UTC' AS event_ts,
           ROW_NUMBER() OVER (
               ORDER BY hearings.day_index, hearings.courtroom_index,
                        hearings.hearing_number, patterns.event_position
           ) - 1 AS event_index
    FROM mags_recent_hearings hearings
    JOIN event_patterns patterns USING (hearing_number)
)
SELECT ids.event_start + indexed.event_index AS eve_id,
       ids.event_link_start + indexed.event_index AS elc_id,
       indexed.cas_id, indexed.hea_id, indexed.ctr_id, indexed.event_ts,
       handlers.evh_id, indexed.event_index
FROM indexed_events indexed
JOIN mags_recent_event_handlers handlers USING (event_type)
CROSS JOIN mags_recent_ids ids;

INSERT INTO event (
    eve_id, ctr_id, evh_id, event_id, event_text, event_ts,
    created_ts, created_by, last_modified_ts, last_modified_by,
    is_current, is_log_entry, is_data_anonymised
)
SELECT eve_id, ctr_id, evh_id, eve_id, 'Magistrates recent load test event', event_ts,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0, true, false, false
FROM mags_recent_event_rows;

INSERT INTO event_linked_case (elc_id, eve_id, cas_id)
SELECT elc_id, eve_id, cas_id
FROM mags_recent_event_rows;

INSERT INTO hearing_event_ae (hea_id, eve_id)
SELECT hea_id, eve_id
FROM mags_recent_event_rows;

CREATE TEMP TABLE mags_recent_media_rows ON COMMIT DROP AS
WITH days AS (
    SELECT day_index,
           current_setting('darts_load.start_date')::DATE + day_index::INTEGER AS load_date
    FROM GENERATE_SERIES(
        0,
        current_setting('darts_load.end_date')::DATE -
            current_setting('darts_load.start_date')::DATE - 1
    ) AS d(day_index)
), matching_media AS (
    SELECT days.day_index, days.load_date,
           rooms.courtroom_index, rooms.ctr_id,
           existing_media.med_id, existing_media.start_ts, existing_media.end_ts,
           ROW_NUMBER() OVER (
               PARTITION BY days.day_index, rooms.courtroom_index
               ORDER BY existing_media.start_ts, existing_media.med_id
           ) - 1 AS chunk_index
    FROM days
    CROSS JOIN mags_recent_courtrooms rooms
    JOIN media existing_media
      ON existing_media.ctr_id = rooms.ctr_id
     AND existing_media.media_file LIKE 'mags-day-' || TO_CHAR(days.load_date, 'YYYYMMDD') ||
         '-' || rooms.ctr_id::TEXT || '-%.mp4'
)
SELECT med_id, day_index, load_date, courtroom_index, ctr_id,
       chunk_index, start_ts, end_ts
FROM matching_media;

CREATE TEMP TABLE mags_recent_media_links ON COMMIT DROP AS
WITH hearing_chunk_links AS (
    SELECT hearings.day_index, hearings.courtroom_index,
           hearings.hearing_number, hearings.hea_id, hearings.cas_id,
           chunks.chunk_index
    FROM mags_recent_hearings hearings
    JOIN (VALUES
        (1, 0), (1, 1), -- existing chunks for hearing 1
        (2, 0), (2, 1), -- existing chunks for hearing 2
        (6, 0), (6, 1), (6, 5), (6, 6), (6, 7), -- existing chunks for hearing 6 etc
        (8, 5), (8, 6), (8, 7),
        (10, 5), (10, 6), (10, 7),
        (11, 5), (11, 6), (11, 7)
    ) AS chunks(hearing_number, chunk_index)
      ON chunks.hearing_number = hearings.hearing_number
), all_links AS (
    SELECT media.day_index, media.courtroom_index, media.chunk_index,
           cases.cas_id, NULL::BIGINT AS hea_id, 0 AS link_kind
    FROM mags_recent_media_rows media
    JOIN mags_recent_case_rows cases
      ON cases.day_index = media.day_index
     AND cases.courtroom_index = media.courtroom_index
     AND cases.case_type = 'UNALLOCATED'
    UNION ALL
    SELECT media.day_index, media.courtroom_index, media.chunk_index,
           hearings.cas_id, hearings.hea_id, 1 AS link_kind
    FROM hearing_chunk_links links
    JOIN mags_recent_media_rows media
      ON media.day_index = links.day_index
     AND media.courtroom_index = links.courtroom_index
     AND media.chunk_index = links.chunk_index
    JOIN mags_recent_hearings hearings
      ON hearings.hea_id = links.hea_id
)
SELECT ids.media_link_start + ROW_NUMBER() OVER (
           ORDER BY all_links.day_index, all_links.courtroom_index,
                    all_links.link_kind, all_links.chunk_index, all_links.cas_id
       ) - 1 AS mlc_id,
       media.med_id, all_links.cas_id, all_links.hea_id
FROM all_links
JOIN mags_recent_media_rows media
  ON media.day_index = all_links.day_index
 AND media.courtroom_index = all_links.courtroom_index
 AND media.chunk_index = all_links.chunk_index
CROSS JOIN mags_recent_ids ids;

INSERT INTO media_linked_case (mlc_id, med_id, cas_id, source, created_ts, created_by)
SELECT mlc_id, med_id, cas_id, 2, CURRENT_TIMESTAMP, 0
FROM mags_recent_media_links;

INSERT INTO hearing_media_ae (hea_id, med_id)
SELECT hea_id, med_id
FROM mags_recent_media_links
WHERE hea_id IS NOT NULL;

COMMIT;
