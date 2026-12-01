-- WARNING
-- THIS SCRIPT DELETES DATA AND SHOULD ONLY BE RUN IN THROWAWAY TEST ENVIRONMENTS
-- NEVER RUN IT ON ANY REAL DATA OR ON TEST DATA THAT CANNOT EASILY BE REBUILT

SET darts_load.magistrates_courthouse_count = '145';
SET darts_load.magistrates_courtroom_count = '643';
SET darts_load.crown_courthouse_count = '109';
SET darts_load.crown_courtroom_count = '650';

BEGIN;
-- Clear the selected tables so the data can be rebuilt from scratch.
-- CASCADE also clears rows in other tables that reference these records.
TRUNCATE TABLE event_linked_case, hearing_event_ae, hearing_media_ae,
    media_linked_case, event, media, hearing, court_case,
    courtroom, courthouse CASCADE;

CREATE TEMP TABLE crown_setup_courthouses ON COMMIT DROP AS
SELECT nextval('darts.cth_seq') AS cth_id,
       generated.courthouse_index
FROM GENERATE_SERIES(
    0,
    current_setting('darts_load.crown_courthouse_count')::INTEGER - 1
) AS generated(courthouse_index);

INSERT INTO courthouse (
    cth_id, courthouse_name, display_name, created_ts, created_by,
    last_modified_ts, last_modified_by
)
SELECT cth_id,
       'CROWN AUDIO LINKING COURTHOUSE ' || (courthouse_index + 1)::TEXT,
       'Crown audio linking courthouse ' || (courthouse_index + 1)::TEXT,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0
FROM crown_setup_courthouses;

CREATE TEMP TABLE crown_setup_courtrooms ON COMMIT DROP AS
SELECT nextval('darts.ctr_seq') AS ctr_id,
       generated.courtroom_index,
       courts.cth_id
FROM GENERATE_SERIES(
    0,
    current_setting('darts_load.crown_courtroom_count')::INTEGER - 1
) AS generated(courtroom_index)
JOIN crown_setup_courthouses courts
  ON courts.courthouse_index = generated.courtroom_index %
     current_setting('darts_load.crown_courthouse_count')::BIGINT;

INSERT INTO courtroom (ctr_id, cth_id, courtroom_name, created_ts, created_by)
SELECT ctr_id, cth_id,
       'CROWN AUDIO LINKING COURTROOM ' || (courtroom_index + 1)::TEXT,
       CURRENT_TIMESTAMP, 0
FROM crown_setup_courtrooms;

CREATE TEMP TABLE mags_setup_courthouses ON COMMIT DROP AS
SELECT nextval('darts.cth_seq') AS cth_id,
       generated.courthouse_index
FROM GENERATE_SERIES(
    0,
    current_setting('darts_load.magistrates_courthouse_count')::INTEGER - 1
) AS generated(courthouse_index);

INSERT INTO courthouse (
    cth_id, courthouse_name, display_name, created_ts, created_by,
    last_modified_ts, last_modified_by
)
SELECT cth_id,
       'MAGS AUDIO LINKING COURTHOUSE ' || (courthouse_index + 1)::TEXT,
       'Mags audio linking courthouse ' || (courthouse_index + 1)::TEXT,
       CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, 0
FROM mags_setup_courthouses;

CREATE TEMP TABLE mags_setup_courtrooms ON COMMIT DROP AS
SELECT nextval('darts.ctr_seq') AS ctr_id,
       generated.courtroom_index,
       courts.cth_id
FROM GENERATE_SERIES(
    0,
    current_setting('darts_load.magistrates_courtroom_count')::INTEGER - 1
) AS generated(courtroom_index)
JOIN mags_setup_courthouses courts
  ON courts.courthouse_index = generated.courtroom_index %
     current_setting('darts_load.magistrates_courthouse_count')::BIGINT;

INSERT INTO courtroom (ctr_id, cth_id, courtroom_name, created_ts, created_by)
SELECT ctr_id, cth_id,
       'MAGS AUDIO LINKING COURTROOM ' || (courtroom_index + 1)::TEXT,
       CURRENT_TIMESTAMP, 0
FROM mags_setup_courtrooms;

COMMIT;
