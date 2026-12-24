-- Removes all media-to-case links for cases, and all hearing-to-media links for hearings,
-- populated by the Magistrates or Crown audio-linking date-range procedures for the supplied
-- date. This includes links created during population and later linking runs.
-- Run the CALL as a standalone statement so the deletes are committed atomically.

CREATE OR REPLACE PROCEDURE darts.remove_media_links_for_day(
    p_media_date DATE
)
LANGUAGE plpgsql
AS $procedure$
DECLARE
    v_target_case_count BIGINT;
    v_target_hearing_count BIGINT;
    v_media_linked_case_count BIGINT;
    v_hearing_media_count BIGINT;
BEGIN
    IF p_media_date IS NULL THEN
        RAISE EXCEPTION 'A population date must be supplied';
    END IF;

    DROP TABLE IF EXISTS media_links_for_day_target_hearings;
    DROP TABLE IF EXISTS media_links_for_day_target_cases;

    CREATE TEMP TABLE media_links_for_day_target_hearings ON COMMIT DROP AS
    SELECT hearing.hea_id,
           hearing.cas_id
    FROM darts.hearing hearing
    JOIN darts.court_case court_case ON court_case.cas_id = hearing.cas_id
    WHERE hearing.hearing_date = p_media_date
      AND (
          court_case.case_number LIKE 'CROWN-DAY-%'
          OR court_case.case_number LIKE 'MAGS-DAY-%'
          OR court_case.case_number LIKE 'UM-' || TO_CHAR(p_media_date, 'YYYYMMDD') || '-%'
      );

    CREATE TEMP TABLE media_links_for_day_target_cases ON COMMIT DROP AS
    SELECT DISTINCT cas_id
    FROM media_links_for_day_target_hearings;

    SELECT COUNT(*) INTO v_target_case_count
    FROM media_links_for_day_target_cases;

    SELECT COUNT(*) INTO v_target_hearing_count
    FROM media_links_for_day_target_hearings;

    SELECT COUNT(*)
    INTO v_media_linked_case_count
    FROM darts.media_linked_case link
    JOIN media_links_for_day_target_cases target_case ON target_case.cas_id = link.cas_id;

    SELECT COUNT(*)
    INTO v_hearing_media_count
    FROM darts.hearing_media_ae link
    JOIN media_links_for_day_target_hearings target_hearing ON target_hearing.hea_id = link.hea_id;

    RAISE NOTICE 'Generated cases/hearings for %: % cases and % hearings. Links to delete: % media_linked_case and % hearing_media_ae.',
                 p_media_date,
                 v_target_case_count,
                 v_target_hearing_count,
                 v_media_linked_case_count,
                 v_hearing_media_count;

    DELETE FROM darts.hearing_media_ae link
    USING media_links_for_day_target_hearings target_hearing
    WHERE link.hea_id = target_hearing.hea_id;
    GET DIAGNOSTICS v_hearing_media_count = ROW_COUNT;

    DELETE FROM darts.media_linked_case link
    USING media_links_for_day_target_cases target_case
    WHERE link.cas_id = target_case.cas_id;
    GET DIAGNOSTICS v_media_linked_case_count = ROW_COUNT;

    RAISE NOTICE 'Deleted % hearing_media_ae links and % media_linked_case links for population date %',
                 v_hearing_media_count, v_media_linked_case_count, p_media_date;
END;
$procedure$;

-- Example: remove generated case/hearing links for 1 January 2026.
-- CALL darts.remove_media_links_for_day(DATE '2026-01-01');
