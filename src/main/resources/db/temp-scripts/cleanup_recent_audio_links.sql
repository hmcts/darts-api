-- Removes audio-linking rows for cases created by load_recent.sql.
-- The recent-load script creates source 2 links; the audio-linking task creates source 3 links.
-- hearing_media_ae has no source column, so its rows are matched through source 3
-- media/case pairs and the hearing's associated case.

DROP PROCEDURE IF EXISTS darts.cleanup_recent_audio_links();

CREATE OR REPLACE PROCEDURE darts.cleanup_recent_audio_links(
    p_load_date DATE
)
LANGUAGE plpgsql
AS $procedure$
DECLARE
    v_hearing_media_deleted BIGINT;
    v_media_case_deleted BIGINT;
BEGIN
    IF p_load_date IS NULL THEN
        RAISE EXCEPTION 'A recent-load date must be supplied';
    END IF;

    DELETE FROM darts.hearing_media_ae link
    USING darts.hearing hearing,
          darts.media_linked_case media_case,
          darts.court_case recent_case
    WHERE link.hea_id = hearing.hea_id
      AND link.med_id = media_case.med_id
      AND hearing.cas_id = media_case.cas_id
      AND media_case.cas_id = recent_case.cas_id
      AND media_case.source = 3
      AND recent_case.case_number LIKE 'MAG-RECENT-LOAD-%-' || TO_CHAR(p_load_date, 'YYYYMMDD') || '-%';
    GET DIAGNOSTICS v_hearing_media_deleted = ROW_COUNT;

    DELETE FROM darts.media_linked_case link
    USING darts.court_case recent_case
    WHERE link.cas_id = recent_case.cas_id
      AND link.source = 3
      AND recent_case.case_number LIKE 'MAG-RECENT-LOAD-%-' || TO_CHAR(p_load_date, 'YYYYMMDD') || '-%';
    GET DIAGNOSTICS v_media_case_deleted = ROW_COUNT;

    RAISE NOTICE 'Deleted % hearing_media_ae links and % media_linked_case links for recent-load date %.',
        v_hearing_media_deleted,
        v_media_case_deleted,
        p_load_date;
END;
$procedure$;

-- Run as a standalone statement: CALL darts.cleanup_recent_audio_links(DATE '2026-01-01');
