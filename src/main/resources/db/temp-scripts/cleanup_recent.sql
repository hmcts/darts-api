-- Remove rows created by load_recent.sql.
-- Media chunks are created by populate_mags_day.sql so these are retained.

BEGIN;

CREATE TEMP TABLE mags_recent_cleanup_cases ON COMMIT DROP AS
SELECT cas_id
FROM court_case
WHERE case_number LIKE 'MAG-RECENT-LOAD-%';

ANALYZE mags_recent_cleanup_cases;

CREATE TEMP TABLE mags_recent_cleanup_hearings ON COMMIT DROP AS
SELECT hea_id
FROM hearing
WHERE cas_id IN (SELECT cas_id FROM mags_recent_cleanup_cases);

CREATE TEMP TABLE mags_recent_cleanup_events ON COMMIT DROP AS
SELECT DISTINCT eve_id
FROM event_linked_case
WHERE cas_id IN (SELECT cas_id FROM mags_recent_cleanup_cases);

ANALYZE mags_recent_cleanup_hearings;
ANALYZE mags_recent_cleanup_events;

SELECT 'cases' AS target, COUNT(*) AS rows_to_delete FROM mags_recent_cleanup_cases
UNION ALL SELECT 'hearings', COUNT(*) FROM mags_recent_cleanup_hearings
UNION ALL SELECT 'events', COUNT(*) FROM mags_recent_cleanup_events;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM mags_recent_cleanup_hearings) THEN
        DELETE FROM hearing_media_ae link
        USING mags_recent_cleanup_hearings hearing_ids
        WHERE link.hea_id = hearing_ids.hea_id;

        DELETE FROM hearing_event_ae link
        USING mags_recent_cleanup_hearings hearing_ids
        WHERE link.hea_id = hearing_ids.hea_id;
    END IF;

    IF EXISTS (SELECT 1 FROM mags_recent_cleanup_events) THEN
        DELETE FROM event_linked_case link
        USING mags_recent_cleanup_events event_ids
        WHERE link.eve_id = event_ids.eve_id;

        DELETE FROM hearing_event_ae link
        USING mags_recent_cleanup_events event_ids
        WHERE link.eve_id = event_ids.eve_id;

        DELETE FROM event event_row
        USING mags_recent_cleanup_events event_ids
        WHERE event_row.eve_id = event_ids.eve_id;
    END IF;

    IF EXISTS (SELECT 1 FROM mags_recent_cleanup_cases) THEN
        DELETE FROM media_linked_case link
        USING mags_recent_cleanup_cases case_ids
        WHERE link.cas_id = case_ids.cas_id;

        DELETE FROM event_linked_case link
        USING mags_recent_cleanup_cases case_ids
        WHERE link.cas_id = case_ids.cas_id;

        DELETE FROM hearing hearing_row
        USING mags_recent_cleanup_hearings hearing_ids
        WHERE hearing_row.hea_id = hearing_ids.hea_id;

        DELETE FROM court_case case_row
        USING mags_recent_cleanup_cases case_ids
        WHERE case_row.cas_id = case_ids.cas_id;
    END IF;

END $$;

COMMIT;
