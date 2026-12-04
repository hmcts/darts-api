package uk.gov.hmcts.darts.common.repository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;
import uk.gov.hmcts.darts.audio.model.ExternalAudioFileToIngest;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ExternalAudioFileToIngestRepositoryTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ExternalAudioFileToIngestRepository repository = new ExternalAudioFileToIngestRepository(jdbc);

    @Test
    void insertNewFiles_skipDatabaseCall_emptyPage() {
        assertThat(repository.insertNewFiles(List.of())).isZero();
        verifyNoInteractions(jdbc);
    }

    @Test
    void insertNewFiles_bindFullUrlsAndTimestampsAndCountNewRows_mixedBatch() throws SQLException {
        Instant modified = Instant.parse("2026-12-03T10:00:00Z");
        var first = new ExternalAudioFileToIngest("https://cvp.blob.core.windows.net/crime-recordings/2026/12/03/COURT/first.mp4", modified);
        var second = new ExternalAudioFileToIngest("https://cvp.blob.core.windows.net/crime-recordings/2026/12/03/COURT/second.mp4", modified);
        List<ExternalAudioFileToIngest> files = List.of(first, second);
        try (PreparedStatement statement = mock(PreparedStatement.class)) {
            when(jdbc.batchUpdate(anyString(), eq(files), eq(2), any())).thenAnswer(invocation -> {
                ParameterizedPreparedStatementSetter<ExternalAudioFileToIngest> setter = invocation.getArgument(3);
                setter.setValues(statement, first);
                setter.setValues(statement, second);
                return new int[][]{{1, 0}};
            });

            assertThat(repository.insertNewFiles(files)).isEqualTo(1);
            verify(statement).setString(1, first.sourceFullFilepath());
            verify(statement).setString(1, second.sourceFullFilepath());
            verify(statement, times(2)).setObject(2, modified.atOffset(ZoneOffset.UTC));
        }
    }

    @Test
    void insertNewFiles_returnZero_allPathsAlreadyExist() {
        List<ExternalAudioFileToIngest> files = List.of(new ExternalAudioFileToIngest("https://cvp/existing.mp4", Instant.EPOCH));
        when(jdbc.batchUpdate(anyString(), eq(files), eq(1), any())).thenReturn(new int[][]{{0}});

        assertThat(repository.insertNewFiles(files)).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {-2, -3})
    void insertNewFiles_failInsteadOfLoggingIncorrectCount_unknownOrFailedBatch(int count) {
        List<ExternalAudioFileToIngest> files = List.of(new ExternalAudioFileToIngest("https://cvp/audio.mp4", Instant.EPOCH));
        when(jdbc.batchUpdate(anyString(), eq(files), eq(1), any())).thenReturn(new int[][]{{count}});

        assertThatThrownBy(() -> repository.insertNewFiles(files)).isInstanceOf(DataRetrievalFailureException.class);
    }
}
