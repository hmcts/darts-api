package uk.gov.hmcts.darts.common.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.darts.audio.model.ExternalAudioFileToIngest;

import java.time.ZoneOffset;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class ExternalAudioFileToIngestRepository {
    private static final String INSERT_FILES = """
        INSERT INTO darts.external_audio_file_to_ingest_from_blob_store (source_full_filepath, source_last_modified_ts_utc)
        VALUES (?, ?)
        ON CONFLICT (source_full_filepath) DO NOTHING
        """;

    private final JdbcTemplate jdbcTemplate;

    public int insertNewFiles(List<ExternalAudioFileToIngest> files) {
        if (files.isEmpty()) {
            return 0;
        }
        int[][] results = jdbcTemplate.batchUpdate(INSERT_FILES, files, files.size(), (statement, file) -> {
            statement.setString(1, file.sourceFullFilepath());
            statement.setObject(2, file.sourceLastModified().atOffset(ZoneOffset.UTC));
        });
        int inserted = 0;
        for (int[] batch : results) {
            for (int count : batch) {
                if (count < 0) {
                    throw new DataRetrievalFailureException("Database did not return an exact inserted file count");
                }
                inserted += count;
            }
        }
        return inserted;
    }
}
