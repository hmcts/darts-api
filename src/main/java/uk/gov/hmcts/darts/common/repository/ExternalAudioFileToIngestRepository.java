package uk.gov.hmcts.darts.common.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.darts.audio.model.DiscoveredAudioFile;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class ExternalAudioFileToIngestRepository {
    private final JdbcTemplate jdbcTemplate;

    public long insertNewFiles(List<DiscoveredAudioFile> files) {
        if (files.isEmpty()) {
            return 0;
        }
        String values = String.join(", ", Collections.nCopies(files.size(), "(?, ?, 'NEW')"));
        var parameters = new ArrayList<Object>();
        for (DiscoveredAudioFile file : files) {
            parameters.add(file.sourceFullFilepath());
            parameters.add(Timestamp.from(file.lastModified()));
        }
        // Only SQL placeholders are generated; all blob metadata is bound as parameters.
        String sql = """
            WITH inserted AS (
                INSERT INTO darts.external_audio_file_to_ingest_from_blob_store
                    (source_full_filepath, source_last_modified_ts_utc, ingestion_status)
                VALUES %s
                ON CONFLICT (source_full_filepath) DO NOTHING
                RETURNING id
            )
            SELECT COUNT(*) FROM inserted
            """.formatted(values);
        return jdbcTemplate.queryForObject(sql, Long.class, parameters.toArray());
    }
}
