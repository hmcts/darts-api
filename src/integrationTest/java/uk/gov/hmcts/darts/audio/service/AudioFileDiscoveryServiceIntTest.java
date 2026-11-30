package uk.gov.hmcts.darts.audio.service;

import com.azure.core.http.HttpHeaders;
import com.azure.core.http.rest.PagedIterable;
import com.azure.core.http.rest.PagedResponse;
import com.azure.core.http.rest.PagedResponseBase;
import com.azure.storage.blob.BlobClient;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClient;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.BlobItemProperties;
import com.azure.storage.blob.models.ListBlobsOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import uk.gov.hmcts.darts.audio.model.DiscoveredAudioFile;
import uk.gov.hmcts.darts.common.datamanagement.component.DataManagementAzureClientFactory;
import uk.gov.hmcts.darts.common.repository.ExternalAudioFileToIngestRepository;
import uk.gov.hmcts.darts.common.repository.JobLastSuccessfulRunTimeRepository;
import uk.gov.hmcts.darts.testutils.PostgresIntegrationBase;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Iterator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

@Execution(ExecutionMode.SAME_THREAD)
@TestPropertySource(properties = "darts.audio-discovery-spike.connection-string=test-connection")
@SuppressWarnings("unchecked")
class AudioFileDiscoveryServiceIntTest extends PostgresIntegrationBase {
    private static final Instant START_TIME = Instant.parse("2026-11-30T10:10:00Z");
    private static final Instant PREVIOUS_TIME = Instant.parse("2026-11-30T10:00:00Z");
    private static final String JOB_NAME = "audio-spike-cvp";
    @Autowired
    private AudioFileDiscoveryService service;
    @Autowired
    private ExternalAudioFileToIngestRepository queue;
    @Autowired
    private JdbcTemplate jdbc;
    @MockitoSpyBean
    private JobLastSuccessfulRunTimeRepository checkpoints;
    @MockitoBean
    private DataManagementAzureClientFactory factory;
    @MockitoBean
    private Clock clock;
    private PagedIterable<BlobItem> listing;

    @BeforeEach
    void setup() {
        when(clock.instant()).thenReturn(START_TIME);
        var container = mock(BlobContainerClient.class);
        listing = mock(PagedIterable.class);
        var storage = mock(BlobServiceClient.class);
        when(factory.getBlobServiceClient(anyString())).thenReturn(storage);
        when(factory.getBlobContainerClient(anyString(), any())).thenReturn(container);
        when(container.listBlobs(any(ListBlobsOptions.class), any(Duration.class))).thenReturn(listing);
        when(container.getBlobClient(anyString())).thenAnswer(invocation -> {
            var client = mock(BlobClient.class);
            when(client.getBlobUrl()).thenReturn("https://test/container/" + invocation.getArgument(0));
            return client;
        });
        cleanDatabase();
    }

    @AfterEach
    void cleanup() {
        reset(checkpoints);
        cleanDatabase();
    }

    @Test
    @SuppressWarnings("PMD.CloseResource")
    void discoverCvp_savesPathsAndCheckpoint_whenNoPreviousRunExists() {
        var first = page(List.of(blob("one", PREVIOUS_TIME), blob("two", START_TIME)));
        var second = page(List.of(blob("three", PREVIOUS_TIME)));
        when(listing.iterableByPage()).thenReturn(List.of(first, second));

        service.discoverCvp(1);

        assertThat(queueCount()).isEqualTo(3);
        assertThat(jdbc.queryForList("SELECT ingestion_status FROM darts.external_audio_file_to_ingest_from_blob_store", String.class))
            .containsOnly("NEW");
        assertThat(jdbc.queryForList("SELECT source_full_filepath FROM darts.external_audio_file_to_ingest_from_blob_store", String.class))
            .containsExactlyInAnyOrder("https://test/container/one", "https://test/container/two", "https://test/container/three");
        assertThat(checkpoints.findById(JOB_NAME).orElseThrow().getLastSuccessfulRunTimestampUtc()).isEqualTo(START_TIME);
        assertThat(checkpoints.findById("audio-spike-car")).isEmpty();
    }

    @Test
    void discoverCvp_filtersStrictlyAndAvoidsDuplicates_whenPreviousRunExists() {
        seedCheckpoint();
        queue.insertNewFiles(List.of(new DiscoveredAudioFile("https://test/container/new", PREVIOUS_TIME.plusSeconds(1))));
        when(listing.iterableByPage()).thenReturn(List.of(page(List.of(
            blob("old", PREVIOUS_TIME.minusSeconds(1)), blob("equal", PREVIOUS_TIME),
            blob("new", PREVIOUS_TIME.plusSeconds(1)), blob("future", START_TIME.plusSeconds(1))))));

        service.discoverCvp(1000);
        service.discoverCvp(1000);

        assertThat(queueCount()).isEqualTo(1);
        assertThat(checkpoints.findById(JOB_NAME).orElseThrow().getLastSuccessfulRunTimestampUtc()).isEqualTo(START_TIME);
    }

    @Test
    void discoverCvp_rollsBackQueueAndPreservesCheckpoint_whenLaterPageFails() {
        seedCheckpoint();
        Iterator<PagedResponse<BlobItem>> pages = mock(Iterator.class);
        when(pages.hasNext()).thenReturn(true);
        when(pages.next()).thenReturn(page(List.of(blob("new", PREVIOUS_TIME.plusSeconds(1)))))
            .thenThrow(new IllegalStateException("Second page failed"));
        when(listing.iterableByPage()).thenReturn(() -> pages);

        assertThatThrownBy(() -> service.discoverCvp(1)).hasMessage("Second page failed");

        assertThat(queueCount()).isZero();
        assertThat(checkpoints.findById(JOB_NAME).orElseThrow().getLastSuccessfulRunTimestampUtc()).isEqualTo(PREVIOUS_TIME);
    }

    @Test
    void discoverCvp_rollsBackQueue_whenCheckpointWriteFails() {
        when(listing.iterableByPage()).thenReturn(List.of(page(List.of(blob("new", PREVIOUS_TIME)))));
        doThrow(new CannotGetJdbcConnectionException("Checkpoint write unavailable")).when(checkpoints).saveAndFlush(any());

        assertThatThrownBy(() -> service.discoverCvp(1000)).isInstanceOf(CannotGetJdbcConnectionException.class);

        assertThat(queueCount()).isZero();
        assertThat(checkpoints.findById(JOB_NAME)).isEmpty();
    }

    @Test
    void discoverCar_usesIndependentCheckpoint_whenCvpAlreadyRan() {
        seedCheckpoint();
        when(listing.iterableByPage()).thenReturn(List.of(page(List.of(blob("car", PREVIOUS_TIME.minusSeconds(1))))));

        service.discoverCar(1000);

        assertThat(queueCount()).isEqualTo(1);
        assertThat(checkpoints.findById("audio-spike-car").orElseThrow().getLastSuccessfulRunTimestampUtc()).isEqualTo(START_TIME);
        assertThat(checkpoints.findById(JOB_NAME).orElseThrow().getLastSuccessfulRunTimestampUtc()).isEqualTo(PREVIOUS_TIME);
    }

    @Test
    void insertNewFiles_preservesClaimedRows_whenSamePathIsRediscovered() {
        var file = new DiscoveredAudioFile("https://test/container/claimed", PREVIOUS_TIME);
        assertThat(queue.insertNewFiles(List.of(file))).isEqualTo(1);
        jdbc.update("UPDATE darts.external_audio_file_to_ingest_from_blob_store SET ingestion_status='CLAIMED', claim_owner='worker-1'");

        assertThat(queue.insertNewFiles(List.of(file))).isZero();

        assertThat(jdbc.queryForObject("SELECT ingestion_status FROM darts.external_audio_file_to_ingest_from_blob_store", String.class))
            .isEqualTo("CLAIMED");
        assertThat(queue.insertNewFiles(List.of(new DiscoveredAudioFile("https://test/other/claimed", PREVIOUS_TIME)))).isEqualTo(1);
    }

    @Test
    void insertNewFiles_countsOnlyNewPaths_andBindsSpecialCharacters() {
        String path = "https://test/container/file'); DROP TABLE example; --";
        var existing = new DiscoveredAudioFile(path, PREVIOUS_TIME);
        var fresh = new DiscoveredAudioFile("https://test/container/fresh", START_TIME);
        assertThat(queue.insertNewFiles(List.of())).isZero();
        assertThat(queue.insertNewFiles(List.of(existing))).isEqualTo(1);
        assertThat(queue.insertNewFiles(List.of(existing, fresh, fresh))).isEqualTo(1);
        assertThat(queueCount()).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
            SELECT source_last_modified_ts_utc FROM darts.external_audio_file_to_ingest_from_blob_store
            WHERE source_full_filepath = ?
            """, java.sql.Timestamp.class, path).toInstant()).isEqualTo(PREVIOUS_TIME);
    }

    @Test
    void insertNewFiles_rejectsInvalidMetadata_whenLastModifiedMissing() {
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO darts.external_audio_file_to_ingest_from_blob_store (source_full_filepath)
            VALUES ('https://test/missing-metadata')
            """)).isInstanceOf(DataIntegrityViolationException.class);
    }

    private void cleanDatabase() {
        jdbc.update("DELETE FROM darts.external_audio_file_to_ingest_from_blob_store");
        checkpoints.deleteById(JOB_NAME);
        checkpoints.deleteById("audio-spike-car");
    }

    private long queueCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM darts.external_audio_file_to_ingest_from_blob_store", Long.class);
    }

    private void seedCheckpoint() {
        var checkpoint = new uk.gov.hmcts.darts.common.entity.JobLastSuccessfulRunTimeEntity();
        checkpoint.setJobName(JOB_NAME);
        checkpoint.setLastSuccessfulRunTimestampUtc(PREVIOUS_TIME);
        checkpoints.saveAndFlush(checkpoint);
    }

    private BlobItem blob(String name, Instant modified) {
        return new BlobItem().setName(name).setProperties(new BlobItemProperties().setLastModified(modified.atOffset(ZoneOffset.UTC)));
    }

    private PagedResponse<BlobItem> page(List<BlobItem> items) {
        return new PagedResponseBase<>(null, 200, new HttpHeaders(), items, null, null);
    }
}
