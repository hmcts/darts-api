package uk.gov.hmcts.darts.common.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.darts.audio.model.DiscoveredAudioFile;

import java.util.List;

@Repository
@RequiredArgsConstructor
public class ExternalAudioFileToIngestRepository {
    private final JdbcTemplate jdbcTemplate;

    public long insertNewFiles(List<DiscoveredAudioFile> files) {
        if (files.isEmpty()) {
            return 0;
        }
        String[] paths = files.stream().map(DiscoveredAudioFile::sourceFullFilepath).toArray(String[]::new);
        String[] modifiedTimes = files.stream().map(file -> file.lastModified().toString()).toArray(String[]::new);
        String sql = """
            WITH inserted AS (
                INSERT INTO darts.external_audio_file_to_ingest_from_blob_store
                    (source_full_filepath, source_last_modified_ts_utc, ingestion_status)
                SELECT source_full_filepath, source_last_modified_ts_utc, 'NEW'
                FROM unnest(?::text[], ?::timestamptz[]) AS source(source_full_filepath, source_last_modified_ts_utc)
                ON CONFLICT (source_full_filepath) DO NOTHING
                RETURNING id
            )
            SELECT COUNT(*) FROM inserted
            """;
        return jdbcTemplate.queryForObject(sql, Long.class, new Object[]{paths, modifiedTimes});
    }
}
