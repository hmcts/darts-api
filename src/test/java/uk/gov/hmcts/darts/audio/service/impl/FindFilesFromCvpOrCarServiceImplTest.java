package uk.gov.hmcts.darts.audio.service.impl;

import com.azure.core.http.rest.PagedIterable;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClient;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.ListBlobsOptions;
import nl.altindag.log.LogCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.gov.hmcts.darts.common.datamanagement.component.DataManagementAzureClientFactory;
import uk.gov.hmcts.darts.common.entity.JobLastSuccessfulRunTimeEntity;
import uk.gov.hmcts.darts.common.repository.JobLastSuccessfulRunTimeRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(MockitoExtension.class)
class FindFilesFromCvpOrCarServiceImplTest {

    private static final Instant START_TIME = Instant.parse("2026-11-06T10:00:00Z");
    private static final Instant PREVIOUS_TIME = START_TIME.minusSeconds(600);
    private static final String TEST_CONTAINER = "test-container";
    private static final String TEST_JOB = "find-files-test";
    private static final String TEST_STORAGE_ACCOUNT = "test-storage";
    private static final int TEST_BATCH_SIZE = 1000;

    @Mock
    private JobLastSuccessfulRunTimeRepository repository;

    @Mock
    private Clock clock;

    @Mock
    private DataManagementAzureClientFactory dataManagementAzureClientFactory;

    @Mock
    private BlobServiceClient blobServiceClient;

    @Mock
    private BlobContainerClient blobContainerClient;

    @Mock
    private PagedIterable<BlobItem> blobItems;

    @Mock
    private BlobItem blobItem;

    @BeforeEach
    void setUp() {
        lenient().when(dataManagementAzureClientFactory.getBlobServiceClientWithIdentity(any())).thenReturn(blobServiceClient);
        lenient().when(dataManagementAzureClientFactory.getBlobContainerClient(TEST_CONTAINER, blobServiceClient)).thenReturn(blobContainerClient);
        lenient().when(blobContainerClient.listBlobs(any(ListBlobsOptions.class), any(Duration.class))).thenReturn(blobItems);
        lenient().when(blobItems.iterator()).thenReturn(Collections.singleton(blobItem).iterator());
        lenient().when(blobItem.getName()).thenReturn("test-file");
    }

    @ParameterizedTest
    @ValueSource(strings = {"test-job-cvp", "test-job-car"})
    void findFiles_shouldSetStartTimeBeforeRepositoryCall_whenNoPreviousRunExists(String jobName) {
        when(repository.findById(jobName)).thenReturn(Optional.empty());
        when(clock.instant()).thenReturn(START_TIME);

        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);
        service.findFiles(TEST_STORAGE_ACCOUNT, TEST_CONTAINER, jobName, TEST_BATCH_SIZE);

        ArgumentCaptor<JobLastSuccessfulRunTimeEntity> savedRun = ArgumentCaptor.forClass(JobLastSuccessfulRunTimeEntity.class);
        verify(repository).save(savedRun.capture());
        InOrder inOrder = inOrder(clock, repository);

        inOrder.verify(clock).instant();
        inOrder.verify(repository).findById(jobName);
    }

    @ParameterizedTest
    @ValueSource(strings = {"test-job-cvp", "test-job-car"})
    void findFiles_shouldSaveJobStartTime_whenNoPreviousRunExists(String jobName) {
        when(repository.findById(jobName)).thenReturn(Optional.empty());
        when(clock.instant()).thenReturn(START_TIME);

        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);
        service.findFiles(TEST_STORAGE_ACCOUNT, TEST_CONTAINER, jobName, TEST_BATCH_SIZE);

        ArgumentCaptor<JobLastSuccessfulRunTimeEntity> savedRun = ArgumentCaptor.forClass(JobLastSuccessfulRunTimeEntity.class);
        verify(repository).save(savedRun.capture());
        assertThat(savedRun.getValue().getJobName()).isEqualTo(jobName);
        assertThat(savedRun.getValue().getLastSuccessfulRunTimestampUtc()).isEqualTo(START_TIME);
    }

    @ParameterizedTest
    @ValueSource(strings = {"test-job-cvp", "test-job-car"})
    void findFiles_shouldLogTimesAndBatchSize_whenNoPreviousRunExists(String jobName) {
        when(repository.findById(jobName)).thenReturn(Optional.empty());
        when(clock.instant()).thenReturn(START_TIME);

        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);

        try (LogCaptor logCaptor = LogCaptor.forClass(FindFilesFromCvpOrCarServiceImpl.class)) {
            service.findFiles(TEST_STORAGE_ACCOUNT, TEST_CONTAINER, jobName, TEST_BATCH_SIZE);

            assertThat(logCaptor.getInfoLogs()).anySatisfy(message ->
                   assertThat(message).contains(
                       "Job=%s".formatted(jobName),
                       "current time UTC is %s".formatted(START_TIME.toString()),
                       "last successful run time UTC is %s".formatted("none"),
                       "batch size is %s.".formatted(Integer.toString(TEST_BATCH_SIZE))
                   )
            );
        }
    }


    @ParameterizedTest
    @ValueSource(strings = {"test-job-cvp", "test-job-car"})
    void findFiles_shouldSetStartTimeBeforeRepositoryCall_whenPreviousRunExists(String jobName) {
        JobLastSuccessfulRunTimeEntity previousRun = new JobLastSuccessfulRunTimeEntity();
        previousRun.setJobName(jobName);
        previousRun.setLastSuccessfulRunTimestampUtc(PREVIOUS_TIME);
        when(repository.findById(jobName)).thenReturn(Optional.of(previousRun));
        when(clock.instant()).thenReturn(START_TIME);

        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);
        service.findFiles(TEST_STORAGE_ACCOUNT, TEST_CONTAINER, jobName, TEST_BATCH_SIZE);

        ArgumentCaptor<JobLastSuccessfulRunTimeEntity> savedRun = ArgumentCaptor.forClass(JobLastSuccessfulRunTimeEntity.class);
        verify(repository).save(savedRun.capture());
        InOrder inOrder = inOrder(clock, repository);

        inOrder.verify(clock).instant();
        inOrder.verify(repository).findById(jobName);
    }

    @ParameterizedTest
    @ValueSource(strings = {"test-job-cvp", "test-job-car"})
    void findFiles_shouldSaveJobStartTime_whenPreviousRunExists(String jobName) {
        JobLastSuccessfulRunTimeEntity previousRun = new JobLastSuccessfulRunTimeEntity();
        previousRun.setJobName(jobName);
        previousRun.setLastSuccessfulRunTimestampUtc(PREVIOUS_TIME);
        when(repository.findById(jobName)).thenReturn(Optional.of(previousRun));
        when(clock.instant()).thenReturn(START_TIME);

        FindFilesFromCvpOrCarServiceImpl service =
            new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);
        service.findFiles(TEST_STORAGE_ACCOUNT, TEST_CONTAINER, jobName, TEST_BATCH_SIZE);

        ArgumentCaptor<JobLastSuccessfulRunTimeEntity> savedRun =
            ArgumentCaptor.forClass(JobLastSuccessfulRunTimeEntity.class);

        verify(repository).save(savedRun.capture());
        assertThat(savedRun.getValue().getJobName()).isEqualTo(jobName);
        assertThat(savedRun.getValue().getLastSuccessfulRunTimestampUtc()).isEqualTo(START_TIME);
    }

    @ParameterizedTest
    @ValueSource(strings = {"test-job-cvp", "test-job-car"})
    void findFiles_shouldLogTimesAndBatchSize_whenPreviousRunExists(String jobName) {
        JobLastSuccessfulRunTimeEntity previousRun = new JobLastSuccessfulRunTimeEntity();
        previousRun.setJobName(jobName);
        previousRun.setLastSuccessfulRunTimestampUtc(PREVIOUS_TIME);
        when(repository.findById(jobName)).thenReturn(Optional.of(previousRun));
        when(clock.instant()).thenReturn(START_TIME);

        FindFilesFromCvpOrCarServiceImpl service =
            new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);

        try (LogCaptor logCaptor = LogCaptor.forClass(FindFilesFromCvpOrCarServiceImpl.class)) {
            service.findFiles(TEST_STORAGE_ACCOUNT, TEST_CONTAINER, jobName, TEST_BATCH_SIZE);

            assertThat(logCaptor.getInfoLogs()).anySatisfy(message ->
               assertThat(message).contains(
                   "Job=%s".formatted(jobName),
                   "current time UTC is %s".formatted(START_TIME.toString()),
                   "last successful run time UTC is %s".formatted(PREVIOUS_TIME.toString()),
                   "batch size is %s.".formatted(Integer.toString(TEST_BATCH_SIZE))
               )
            );
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"test-job-cvp", "test-job-car"})
    void findFiles_shouldNotSaveTimestamp_whenReadFails(String jobName) {
        IllegalStateException failure = new IllegalStateException("Read failed");
        when(repository.findById(jobName)).thenThrow(failure);
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);
        when(clock.instant()).thenReturn(START_TIME);

        assertThatThrownBy(() -> service.findFiles(TEST_STORAGE_ACCOUNT, TEST_CONTAINER, jobName, TEST_BATCH_SIZE)).isSameAs(failure);

        verify(repository, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"test-job-cvp", "test-job-car"})
    void findFiles_shouldPropagateFailure_whenSaveFails(String jobName) {
        when(repository.findById(jobName)).thenReturn(Optional.empty());
        IllegalStateException failure = new IllegalStateException("Save failed");
        when(repository.save(any())).thenThrow(failure);
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);
        when(clock.instant()).thenReturn(START_TIME);

        assertThatThrownBy(() -> service.findFiles(TEST_STORAGE_ACCOUNT, TEST_CONTAINER, jobName, TEST_BATCH_SIZE)).isSameAs(failure);
    }

    @Test
    void findFiles_shouldThrowIllegalArgumentException_whenStorageAccountIsNull() {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);

        assertThatThrownBy(() -> service.findFiles(null, TEST_CONTAINER, TEST_JOB, TEST_BATCH_SIZE))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Storage account name must be configured");
        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void findFiles_shouldThrowIllegalArgumentException_whenStorageAccountIsBlank(String storageAccountName) {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);

        assertThatThrownBy(() -> service.findFiles(storageAccountName, TEST_CONTAINER, TEST_JOB, TEST_BATCH_SIZE))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Storage account name must be configured");
        verifyNoInteractions(repository);
    }

    @Test
    void findFiles_shouldThrowIllegalArgumentException_whenContainerIsNull() {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);

        assertThatThrownBy(() -> service.findFiles(TEST_STORAGE_ACCOUNT, null, TEST_JOB, TEST_BATCH_SIZE))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Container name must be configured");
        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void findFiles_shouldThrowIllegalArgumentException_whenContainerIsBlank(String containerName) {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, dataManagementAzureClientFactory, clock);

        assertThatThrownBy(() -> service.findFiles(TEST_STORAGE_ACCOUNT, containerName, TEST_JOB, 1000))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Container name must be configured");
        verifyNoInteractions(repository);
    }
}
