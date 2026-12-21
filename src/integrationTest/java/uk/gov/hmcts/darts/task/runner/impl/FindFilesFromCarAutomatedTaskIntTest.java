package uk.gov.hmcts.darts.task.runner.impl;

import com.azure.core.http.rest.PagedIterable;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClient;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.ListBlobsOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.darts.common.datamanagement.component.DataManagementAzureClientFactory;
import uk.gov.hmcts.darts.common.entity.AutomatedTaskEntity;
import uk.gov.hmcts.darts.common.entity.JobLastSuccessfulRunTimeEntity;
import uk.gov.hmcts.darts.common.repository.AutomatedTaskRepository;
import uk.gov.hmcts.darts.common.repository.JobLastSuccessfulRunTimeRepository;
import uk.gov.hmcts.darts.common.repository.UserAccountRepository;
import uk.gov.hmcts.darts.task.config.FindFilesFromCarAutomatedTaskConfig;
import uk.gov.hmcts.darts.task.status.AutomatedTaskStatus;
import uk.gov.hmcts.darts.testutils.PostgresIntegrationBase;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Execution(ExecutionMode.SAME_THREAD)
class FindFilesFromCarAutomatedTaskIntTest extends PostgresIntegrationBase {

    private static final String JOB_NAME = "find-files-from-car";
    private static final Instant PREVIOUS_RUN_TIME = Instant.parse("2026-11-06T10:00:00Z");
    private static final Instant NOW_UTC_TIME = Instant.parse("2026-11-06T10:10:00Z");

    @Autowired
    private AutomatedTaskRepository automatedTaskRepository;
    @MockitoSpyBean
    private JobLastSuccessfulRunTimeRepository lastRunRepository;
    @MockitoSpyBean
    private FindFilesFromCarAutomatedTask task;

    @Autowired
    private UserAccountRepository userAccountRepository;
    @Autowired
    private FindFilesFromCarAutomatedTaskConfig config;

    @MockitoBean
    private Clock clock;

    @MockitoBean
    private DataManagementAzureClientFactory dataManagementAzureClientFactory;

    @BeforeEach
    void setupConfig() {
        config.setContainerName("crime-car-recordings");
        config.setStorageAccountName("cvprecordingssboxsa");
    }

    @BeforeEach
    void setUpClock() {
        when(clock.instant()).thenReturn(NOW_UTC_TIME);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUpBlobListing() {
        BlobServiceClient blobServiceClient = mock(BlobServiceClient.class);
        BlobContainerClient blobContainerClient = mock(BlobContainerClient.class);
        PagedIterable<BlobItem> blobItems = mock(PagedIterable.class);

        when(dataManagementAzureClientFactory.getBlobServiceClientWithIdentity(any())).thenReturn(blobServiceClient);
        when(dataManagementAzureClientFactory.getBlobContainerClient(any(), same(blobServiceClient))).thenReturn(blobContainerClient);
        when(blobContainerClient.listBlobs(any(ListBlobsOptions.class), any(Duration.class))).thenReturn(blobItems);
        when(blobItems.iterator()).thenReturn(Collections.emptyIterator());
    }

    @AfterEach
    void cleanUp() {
        reset(lastRunRepository);
        lastRunRepository.deleteById(JOB_NAME);

        AutomatedTaskEntity taskDetails =
            automatedTaskRepository.findByTaskName("FindFilesFromCAR").orElseThrow();

        taskDetails.setTaskEnabled(false);
        automatedTaskRepository.saveAndFlush(taskDetails);
    }

    @Test
    @Transactional
    void findByTaskName_shouldReturnDisabledTask_whenFindFilesTaskExistsAndDisabled() {
        AutomatedTaskEntity taskDetails =
            automatedTaskRepository.findByTaskName("FindFilesFromCAR").orElseThrow();

        taskDetails.setTaskEnabled(false);
        automatedTaskRepository.saveAndFlush(taskDetails);

        assertThat(automatedTaskRepository.findByTaskName("FindFilesFromCAR").orElseThrow().getTaskEnabled())
            .isFalse();
    }

    @Test
    @Transactional
    void findByTaskName_shouldReturnEnabledTask_whenFindFilesTaskExistsAndEnabled() {
        AutomatedTaskEntity taskDetails =
            automatedTaskRepository.findByTaskName("FindFilesFromCAR").orElseThrow();

        taskDetails.setTaskEnabled(true);
        automatedTaskRepository.saveAndFlush(taskDetails);

        assertThat(automatedTaskRepository.findByTaskName("FindFilesFromCAR").orElseThrow().getTaskEnabled())
            .isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "2026-11-06T23:59:59, 2026-11-07T00:00:00",
        "2026-11-07T00:00:00, 2026-11-07T00:10:00",
        "2026-11-07T00:00:01, 2026-11-07T00:10:00"
    })
    @Transactional
    void findByTaskName_shouldReturnTenMinuteSchedule_whenFindFilesTaskExists(
        LocalDateTime currentTime, LocalDateTime expectedNextRun
    ) {
        AutomatedTaskEntity taskDetails =
            automatedTaskRepository.findByTaskName("FindFilesFromCAR").orElseThrow();

        CronExpression cron = CronExpression.parse(taskDetails.getCronExpression());

        assertThat(cron.next(currentTime)).isEqualTo(expectedNextRun);
    }

    @Test
    @Transactional
    void findFirstByEmailAddressIgnoreCase_shouldReturnUser_whenConfiguredSystemUser() {
        assertThat(userAccountRepository.findFirstByEmailAddressIgnoreCase(config.getSystemUserEmail()))
            .isPresent();
    }

    @Test
    @Transactional
    void runTask_shouldCreateLastSuccessfulRunTimestamp_whenNoPreviousRunExists() {
        assertThat(lastRunRepository.findById(JOB_NAME)).isEmpty();

        task.runTask();
        lastRunRepository.flush();

        assertThat(lastRunRepository.findById(JOB_NAME).orElseThrow().getLastSuccessfulRunTimestampUtc())
            .isEqualTo(NOW_UTC_TIME);
    }

    @Test
    @Transactional
    void runTask_shouldUpdateLastSuccessfulRunTimestamp_whenPreviousRunExists() {
        savePreviousSuccessfulRun();

        task.runTask();
        lastRunRepository.flush();

        assertThat(lastRunRepository.findById(JOB_NAME).orElseThrow().getLastSuccessfulRunTimestampUtc())
            .isEqualTo(NOW_UTC_TIME);
    }

    @Test
    @Transactional
    void run_shouldNotCreateLastSuccessfulRunTimestamp_whenTaskDisabled() {
        AutomatedTaskEntity taskDetails =
            automatedTaskRepository.findByTaskName("FindFilesFromCAR").orElseThrow();

        assertThat(taskDetails.getTaskEnabled()).isFalse();
        task.setLastCronExpression(taskDetails.getCronExpression());

        task.run(false);

        assertThat(task.getAutomatedTaskStatus()).isEqualTo(AutomatedTaskStatus.SKIPPED);
        assertThat(lastRunRepository.findById(JOB_NAME)).isEmpty();
    }

    @Test
    void run_shouldNotUpdateLastSuccessfulRunTimestamp_whenReadingFails() {
        savePreviousSuccessfulRun();
        enableTaskAndSetUpForExecution();

        doThrow(new CannotGetJdbcConnectionException("Simulated read failure"))
            .when(lastRunRepository).findById(JOB_NAME);

        task.run(false);

        assertThat(task.getAutomatedTaskStatus()).isEqualTo(AutomatedTaskStatus.FAILED);
        verify(lastRunRepository).findById(JOB_NAME);
        verify(lastRunRepository, never()).save(any(JobLastSuccessfulRunTimeEntity.class));

        reset(lastRunRepository);

        assertThat(lastRunRepository.findById(JOB_NAME).orElseThrow().getLastSuccessfulRunTimestampUtc())
            .isEqualTo(PREVIOUS_RUN_TIME);
    }

    @Test
    void run_shouldNotUpdateLastSuccessfulRunTimestamp_whenSavingFails() {
        savePreviousSuccessfulRun();
        enableTaskAndSetUpForExecution();

        doThrow(new CannotGetJdbcConnectionException("Simulated save failure"))
            .when(lastRunRepository).save(any(JobLastSuccessfulRunTimeEntity.class));

        task.run(false);

        assertThat(task.getAutomatedTaskStatus()).isEqualTo(AutomatedTaskStatus.FAILED);
        verify(lastRunRepository).save(any(JobLastSuccessfulRunTimeEntity.class));

        reset(lastRunRepository);

        assertThat(lastRunRepository.findById(JOB_NAME).orElseThrow().getLastSuccessfulRunTimestampUtc())
            .isEqualTo(PREVIOUS_RUN_TIME);
    }

    @Test
    void run_shouldKeepLastSuccessfulTimestamp_whenEmptyContainer() {
        savePreviousSuccessfulRun();
        config.setContainerName("");
        enableTaskAndSetUpForExecution();

        task.run(false);

        assertThat(task.getAutomatedTaskStatus()).isEqualTo(AutomatedTaskStatus.FAILED);
        assertThat(lastRunRepository.findById(JOB_NAME).orElseThrow().getLastSuccessfulRunTimestampUtc())
            .isEqualTo(PREVIOUS_RUN_TIME);
    }

    @Test
    void run_shouldKeepLastSuccessfulTimestamp_whenEmptyStorageAccount() {
        savePreviousSuccessfulRun();
        config.setStorageAccountName("");
        enableTaskAndSetUpForExecution();

        task.run(false);

        assertThat(task.getAutomatedTaskStatus()).isEqualTo(AutomatedTaskStatus.FAILED);
        assertThat(lastRunRepository.findById(JOB_NAME).orElseThrow().getLastSuccessfulRunTimestampUtc())
            .isEqualTo(PREVIOUS_RUN_TIME);
    }

    private void savePreviousSuccessfulRun() {
        JobLastSuccessfulRunTimeEntity previousRun = new JobLastSuccessfulRunTimeEntity();
        previousRun.setJobName(JOB_NAME);
        previousRun.setLastSuccessfulRunTimestampUtc(PREVIOUS_RUN_TIME);
        lastRunRepository.saveAndFlush(previousRun);
    }

    private void enableTaskAndSetUpForExecution() {
        AutomatedTaskEntity taskDetails =
            automatedTaskRepository.findByTaskName("FindFilesFromCAR").orElseThrow();

        taskDetails.setTaskEnabled(true);
        automatedTaskRepository.saveAndFlush(taskDetails);

        task.setLastCronExpression(taskDetails.getCronExpression());
        // Avoid waiting one minute between task executions.
        doReturn(Duration.ofMillis(1)).when(task).getLockAtLeastFor();
    }
}
