package uk.gov.hmcts.darts.audio.service.impl;

import com.azure.storage.blob.BlobClient;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.BlobItemProperties;
import nl.altindag.log.LogCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.gov.hmcts.darts.audio.model.ExternalAudioFileToIngest;
import uk.gov.hmcts.darts.audio.service.AudioBlobClientProvider;
import uk.gov.hmcts.darts.audio.service.AudioBlobPageReader;
import uk.gov.hmcts.darts.common.entity.JobLastSuccessfulRunTimeEntity;
import uk.gov.hmcts.darts.common.repository.ExternalAudioFileToIngestRepository;
import uk.gov.hmcts.darts.common.repository.JobLastSuccessfulRunTimeRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(MockitoExtension.class)
class FindFilesFromCvpOrCarServiceImplTest {
    private static final String JOB = "find-files-from-cvp";
    private static final Instant NOW = Instant.parse("2026-12-03T11:00:00Z");
    private static final Instant PREVIOUS = NOW.minusSeconds(600);
    @Mock
    private JobLastSuccessfulRunTimeRepository repository;
    @Mock
    private AudioBlobClientProvider clientProvider;
    @Mock
    private AudioBlobPageReader reader;
    @Mock
    private ExternalAudioFileToIngestRepository files;
    @Mock
    private BlobContainerClient container;
    @Mock
    private BlobClient blobClient;
    private FindFilesFromCvpOrCarServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(NOW, ZoneOffset.UTC), clientProvider, reader, files);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void findFiles_saveRunStart_afterSuccessfulScan(boolean previousExists) {
        JobLastSuccessfulRunTimeEntity previous = previousRun();
        when(repository.findById(JOB)).thenReturn(previousExists ? Optional.of(previous) : Optional.empty());
        when(clientProvider.getContainer("account", "cvp")).thenReturn(container);

        service.findFiles("account", "cvp", JOB, 2);

        var saved = ArgumentCaptor.forClass(JobLastSuccessfulRunTimeEntity.class);
        var order = inOrder(reader, repository);
        order.verify(reader).readPages(eq(container), eq(previousExists ? PREVIOUS : null), eq(NOW), eq(2), any());
        order.verify(repository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getJobName()).isEqualTo(JOB);
        assertThat(saved.getValue().getLastSuccessfulRunTimestampUtc()).isEqualTo(NOW);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void findFiles_recordFullPathAndLogInsertedCount_matchingPage(int inserted) {
        when(repository.findById(JOB)).thenReturn(Optional.of(previousRun()));
        when(clientProvider.getContainer("account", "cvp")).thenReturn(container);
        when(container.getBlobClient("2026/12/03/COURT/audio.mp4")).thenReturn(blobClient);
        when(blobClient.getBlobUrl()).thenReturn("https://account.blob.core.windows.net/cvp/2026/12/03/COURT/audio.mp4");
        BlobItem blob = new BlobItem().setName("2026/12/03/COURT/audio.mp4")
            .setProperties(new BlobItemProperties().setLastModified(PREVIOUS.atOffset(ZoneOffset.UTC)));
        doAnswer(invocation -> {
            Consumer<List<BlobItem>> consumer = invocation.getArgument(4);
            consumer.accept(List.of(blob));
            return 1L;
        }).when(reader).readPages(eq(container), eq(PREVIOUS), eq(NOW), eq(2), any());
        when(files.insertNewFiles(any())).thenReturn(inserted);

        try (LogCaptor logs = LogCaptor.forClass(FindFilesFromCvpOrCarServiceImpl.class)) {
            service.findFiles("account", "cvp", JOB, 2);
            assertThat(logs.getInfoLogs()).contains("Job " + JOB + " successfully recorded " + inserted + " new audio files");
        }
        var order = inOrder(files, repository);
        order.verify(files).insertNewFiles(List.of(new ExternalAudioFileToIngest(
            "https://account.blob.core.windows.net/cvp/2026/12/03/COURT/audio.mp4", PREVIOUS)));
        order.verify(repository).saveAndFlush(any());
    }

    @Test
    void findFiles_logReasonAndKeepTimestamp_readFailure() {
        when(repository.findById(JOB)).thenReturn(Optional.of(previousRun()));
        when(clientProvider.getContainer("account", "cvp")).thenReturn(container);
        var failure = new IllegalStateException("Listing failed");
        doThrow(failure).when(reader).readPages(eq(container), eq(PREVIOUS), eq(NOW), eq(2), any());

        try (LogCaptor logs = LogCaptor.forClass(FindFilesFromCvpOrCarServiceImpl.class)) {
            assertThatThrownBy(() -> service.findFiles("account", "cvp", JOB, 2)).isSameAs(failure);
            assertThat(logs.getErrorLogs()).anySatisfy(message -> assertThat(message).contains(JOB, "Listing failed"));
        }
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void findFiles_keepTimestamp_fileInsertFailure() {
        when(repository.findById(JOB)).thenReturn(Optional.of(previousRun()));
        when(clientProvider.getContainer("account", "cvp")).thenReturn(container);
        when(container.getBlobClient("audio.mp4")).thenReturn(blobClient);
        when(blobClient.getBlobUrl()).thenReturn("https://account.blob.core.windows.net/cvp/audio.mp4");
        BlobItem blob = new BlobItem().setName("audio.mp4")
            .setProperties(new BlobItemProperties().setLastModified(PREVIOUS.atOffset(ZoneOffset.UTC)));
        var failure = new IllegalStateException("Insert failed");
        when(files.insertNewFiles(any())).thenThrow(failure);
        doAnswer(invocation -> {
            Consumer<List<BlobItem>> consumer = invocation.getArgument(4);
            consumer.accept(List.of(blob));
            return 1L;
        }).when(reader).readPages(eq(container), eq(PREVIOUS), eq(NOW), eq(2), any());

        assertThatThrownBy(() -> service.findFiles("account", "cvp", JOB, 2)).isSameAs(failure);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void findFiles_propagateFailure_timestampSaveFails() {
        when(repository.findById(JOB)).thenReturn(Optional.of(previousRun()));
        when(clientProvider.getContainer("account", "cvp")).thenReturn(container);
        var failure = new IllegalStateException("Timestamp save failed");
        when(repository.saveAndFlush(any())).thenThrow(failure);

        assertThatThrownBy(() -> service.findFiles("account", "cvp", JOB, 2)).isSameAs(failure);
    }

    private JobLastSuccessfulRunTimeEntity previousRun() {
        var entity = new JobLastSuccessfulRunTimeEntity();
        entity.setJobName(JOB);
        entity.setLastSuccessfulRunTimestampUtc(PREVIOUS);
        return entity;
    }
}
