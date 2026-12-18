-- Run delete_data_setup_courthouses_courtrooms.sql first, then run populate_crown_day.sql and populate_mags_day.sql before running either CALL below
-- These procedures commit once per date
-- Run one procedure at a time as a standalone statement

--Crown data population
--The parameters below in order are:
--start date (inclusive)
--end date (exclusive)
--hearings per day (default is 4807)
--additional events per day (excluding start and end) - default is 11736 (which leads to 21,350 total events, including 9,614 start and end events)
--percentage of hearings with a new case. Run initial month with 100% new cases e.g. for January, then use 63% new cases from February onward.
--number of hearings to link each media to (including its own). Default is 5 to link media from each hearing and two on either side.
CALL darts.populate_crown_audio_linking_for_date_range(DATE '2026-01-01', DATE '2026-02-01', 4807, 11736, 100, 5);
CALL darts.populate_crown_audio_linking_for_date_range(DATE '2026-02-01', DATE '2026-03-01', 4807, 11736, 63, 5);

--Mags data population
--The parameters below in order are:
--start date (inclusive)
--end date (exclusive)
--hearings per day (default is 4350)
--number of hearings with start & stop events per day (default is same as hearings_per_day (4350) - we assume 100% of mags hearings have start and stop events according to NFR doc)
--number of hearings with pause & resume events per day (default is half of hearings_per_day (2175) - we assume 50% of mags hearings have pause and resume events according to NFR doc)
--additional total events per day (deafult is 578) these are the additional expected events according to NFR doc and in this script includes archive case and reporting restriction
--percentage of hearings with a new case. Run initial month with 100% new cases e.g. for January, then use 90% new cases from February onward.
CALL darts.populate_mags_audio_linking_for_date_range(DATE '2026-01-01', DATE '2026-02-01', 4350, 4350, 2175, 578, 100);
CALL darts.populate_mags_audio_linking_for_date_range(DATE '2026-02-01', DATE '2026-03-01', 4350, 4350, 2175, 578, 90);
