package uk.gov.hmcts.darts.audio.service;

import com.azure.core.http.rest.PagedIterable;
import com.azure.core.http.rest.PagedResponse;
import com.azure.core.util.IterableStream;
import com.azure.storage.blob.BlobClient;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClient;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.BlobItemProperties;
import com.azure.storage.blob.models.ListBlobsOptions;
import nl.altindag.log.LogCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.darts.audio.config.AudioDiscoverySpikeConfig;
import uk.gov.hmcts.darts.audio.model.DiscoveredAudioFile;
import uk.gov.hmcts.darts.common.datamanagement.component.DataManagementAzureClientFactory;
import uk.gov.hmcts.darts.common.entity.JobLastSuccessfulRunTimeEntity;
import uk.gov.hmcts.darts.common.repository.ExternalAudioFileToIngestRepository;
import uk.gov.hmcts.darts.common.repository.JobLastSuccessfulRunTimeRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@Execution(ExecutionMode.SAME_THREAD)
class AudioFileDiscoveryServiceTest {
    private static final Instant START_TIME = Instant.parse("2026-11-30T10:10:00Z");
    private static final Instant PREVIOUS_TIME = Instant.parse("2026-11-30T10:00:00Z");
    @Mock
    private DataManagementAzureClientFactory factory;
    @Mock
    private ExternalAudioFileToIngestRepository queue;
    @Mock
    private JobLastSuccessfulRunTimeRepository checkpoints;
    @Mock
    private TransactionTemplate transactions;
    @Mock
    private BlobServiceClient storage;
    @Mock
    private BlobContainerClient container;
    @Mock
    private PagedIterable<BlobItem> listing;
    @Mock
    private PagedResponse<BlobItem> page;
    @Mock
    private PagedResponse<BlobItem> secondPage;
    private String listedContainer;
    private AudioFileDiscoveryService service;

    @BeforeEach
    void setup() {
        var config = new AudioDiscoverySpikeConfig();
        config.setConnectionString("test-connection");
        config.setCvpContainer("inbound");
        config.setCarContainer("unstructured");
        service = new AudioFileDiscoveryService(factory, config, queue, checkpoints, transactions, Clock.fixed(START_TIME, ZoneOffset.UTC));
        lenient().when(transactions.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(new SimpleTransactionStatus());
        });
    }

    @Test
    void discoverCvp_recordsAllPagesAndStartTime_whenNoCheckpointExists() {
        prepareListing("inbound");
        when(listing.iterableByPage()).thenReturn(List.of(page, secondPage));
        when(page.getElements()).thenReturn(new IterableStream<>(List.of(blob("first", PREVIOUS_TIME))));
        when(secondPage.getElements()).thenReturn(new IterableStream<>(List.of(blob("second", START_TIME))));
        when(queue.insertNewFiles(anyList())).thenReturn(1L);

        service.discoverCvp(1);

        verify(queue).insertNewFiles(List.of(new DiscoveredAudioFile("https://test/inbound/first", PREVIOUS_TIME)));
        verify(queue).insertNewFiles(List.of(new DiscoveredAudioFile("https://test/inbound/second", START_TIME)));
        verify(checkpoints).saveAndFlush(org.mockito.ArgumentMatchers.argThat(checkpoint ->
            "audio-spike-cvp".equals(checkpoint.getJobName()) && checkpoint.getLastSuccessfulRunTimestampUtc().equals(START_TIME)));
    }

    @Test
    void discoverCar_recordsOnlyNewBlobs_whenCheckpointExists() {
        prepareListing("unstructured");
        var checkpoint = new JobLastSuccessfulRunTimeEntity();
        checkpoint.setJobName("audio-spike-car");
        checkpoint.setLastSuccessfulRunTimestampUtc(PREVIOUS_TIME);
        when(checkpoints.findById("audio-spike-car")).thenReturn(Optional.of(checkpoint));
        when(page.getElements()).thenReturn(new IterableStream<>(List.of(
            metadata("older", PREVIOUS_TIME.minusSeconds(1)), metadata("equal", PREVIOUS_TIME),
            blob("new", PREVIOUS_TIME.plusSeconds(1)), metadata("future", START_TIME.plusSeconds(1)))));
        when(queue.insertNewFiles(anyList())).thenReturn(1L);

        service.discoverCar(1000);

        verify(queue).insertNewFiles(List.of(new DiscoveredAudioFile("https://test/unstructured/new", PREVIOUS_TIME.plusSeconds(1))));
        verify(checkpoints).saveAndFlush(checkpoint);
        assertThat(checkpoint.getLastSuccessfulRunTimestampUtc()).isEqualTo(START_TIME);
        verify(checkpoints, never()).findById("audio-spike-cvp");
    }

    @Test
    void discoverCvp_logsActualInsertedCount_whenDuplicatesAreSkipped() {
        prepareListing("inbound");
        when(page.getElements()).thenReturn(new IterableStream<>(List.of(blob("duplicate", PREVIOUS_TIME))));
        when(queue.insertNewFiles(anyList())).thenReturn(0L);

        try (LogCaptor logs = LogCaptor.forClass(AudioFileDiscoveryService.class)) {
            service.discoverCvp(1000);

            assertThat(logs.getInfoLogs()).anySatisfy(message -> assertThat(message)
                .contains("mode=CVP", "recordedCount=0", "status=SUCCESS"));
        }
    }

    @Test
    void discoverCvp_doesNotAdvanceCheckpoint_whenListingFails() {
        when(factory.getBlobServiceClient("test-connection")).thenReturn(storage);
        when(factory.getBlobContainerClient("inbound", storage)).thenReturn(container);
        var failure = new IllegalStateException("Listing failed");
        when(container.listBlobs(any(ListBlobsOptions.class), any(Duration.class))).thenThrow(failure);

        assertThatThrownBy(() -> service.discoverCvp(1000)).isSameAs(failure);

        verify(checkpoints, never()).saveAndFlush(any());
        verifyNoInteractions(queue);
    }

    @Test
    void discoverCvp_doesNotAccessStorage_whenCheckpointReadFails() {
        var failure = new IllegalStateException("Database unavailable");
        when(checkpoints.findById("audio-spike-cvp")).thenThrow(failure);

        assertThatThrownBy(() -> service.discoverCvp(1000)).isSameAs(failure);

        verifyNoInteractions(factory, queue);
        verify(checkpoints, never()).saveAndFlush(any());
    }

    @Test
    void discoverCvp_doesNotAdvanceCheckpoint_whenQueueWriteFails() {
        prepareListing("inbound");
        when(page.getElements()).thenReturn(new IterableStream<>(List.of(blob("new", PREVIOUS_TIME))));
        var failure = new IllegalStateException("Queue write failed");
        when(queue.insertNewFiles(anyList())).thenThrow(failure);

        assertThatThrownBy(() -> service.discoverCvp(1000)).isSameAs(failure);

        verify(checkpoints, never()).saveAndFlush(any());
    }

    @Test
    void discoverCvp_logsFailureReasonWithoutSuccess_whenCommitFails() {
        var failure = new IllegalStateException("Commit failed");
        doThrow(failure).when(transactions).execute(any());

        try (LogCaptor logs = LogCaptor.forClass(AudioFileDiscoveryService.class)) {
            assertThatThrownBy(() -> service.discoverCvp(1000)).isSameAs(failure);

            assertThat(logs.getErrorLogs()).anySatisfy(message -> assertThat(message).contains("status=FAILED", "reason=Commit failed"));
            assertThat(logs.getInfoLogs()).noneMatch(message -> message.contains("status=SUCCESS"));
        }
    }

    @Test
    void discoverCvp_rejectsBeforeTransaction_whenPageSizeInvalid() {
        assertThatThrownBy(() -> service.discoverCvp(0)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(factory, queue, checkpoints, transactions);
    }

    @Test
    void discoverCvp_doesNotAdvanceCheckpoint_whenTimestampMissing() {
        prepareListing("inbound");
        when(page.getElements()).thenReturn(new IterableStream<>(List.of(new BlobItem().setProperties(new BlobItemProperties()))));

        assertThatThrownBy(() -> service.discoverCvp(1000)).hasMessage("Blob listing did not include LastModified metadata");

        verify(checkpoints, never()).saveAndFlush(any());
        verifyNoInteractions(queue);
    }

    @Test
    void discoverCvp_savesCheckpoint_whenContainerEmpty() {
        prepareListing("inbound");
        when(listing.iterableByPage()).thenReturn(List.of());

        service.discoverCvp(1000);

        verify(checkpoints).saveAndFlush(any());
        verifyNoInteractions(queue);
    }

    @Test
    @SuppressWarnings("PMD.DoNotUseThreads")
    void discoverCvp_doesNotAdvanceCheckpoint_whenTaskInterrupted() {
        prepareListing("inbound");
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> service.discoverCvp(1000)).hasMessage("Audio discovery interrupted before completion");
        } finally {
            Thread.interrupted();
        }
        verify(checkpoints, never()).saveAndFlush(any());
        verifyNoInteractions(queue);
    }

    private void prepareListing(String name) {
        listedContainer = name;
        lenient().when(container.getBlobClient(any(String.class))).thenAnswer(invocation -> {
            var client = mock(BlobClient.class);
            when(client.getBlobUrl()).thenReturn("https://test/" + listedContainer + "/" + invocation.getArgument(0));
            return client;
        });
        when(factory.getBlobServiceClient("test-connection")).thenReturn(storage);
        when(factory.getBlobContainerClient(name, storage)).thenReturn(container);
        when(container.listBlobs(any(ListBlobsOptions.class), any(Duration.class))).thenAnswer(invocation -> {
            ListBlobsOptions options = invocation.getArgument(0);
            assertThat(options.getPrefix()).isNull();
            return listing;
        });
        lenient().when(listing.iterableByPage()).thenReturn(List.of(page));
    }

    private BlobItem metadata(String name, Instant modified) {
        return new BlobItem().setName(name).setProperties(new BlobItemProperties().setLastModified(modified.atOffset(ZoneOffset.UTC)));
    }

    private BlobItem blob(String name, Instant modified) {
        return metadata(name, modified);
    }
}
