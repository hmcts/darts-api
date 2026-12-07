package uk.gov.hmcts.darts.audio.service.impl;

import nl.altindag.log.LogCaptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.gov.hmcts.darts.common.entity.JobLastSuccessfulRunTimeEntity;
import uk.gov.hmcts.darts.common.repository.JobLastSuccessfulRunTimeRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(MockitoExtension.class)
class FindFilesFromCvpOrCarServiceImplTest {

    private static final Instant START_TIME = Instant.parse("2026-11-06T10:00:00Z");
    private static final Instant PREVIOUS_TIME = START_TIME.minusSeconds(600);

    @Mock
    private JobLastSuccessfulRunTimeRepository repository;

    @Test
    void findFilesFromCvp_logsTimesAndSavesStartTime_whenNoPreviousRunExists() {
        int batchSize = 1000;
        String jobName = "find-files-from-cvp";
        when(repository.findById(jobName)).thenReturn(Optional.empty());

        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        try (LogCaptor logCaptor = LogCaptor.forClass(FindFilesFromCvpOrCarServiceImpl.class)) {
            service.findFiles("test-storage", "cvp", "find-files-from-cvp", batchSize);

            assertThat(logCaptor.getInfoLogs()).anySatisfy(message ->
                   assertThat(message).contains(
                       "current time UTC is %s".formatted(START_TIME.toString()),
                       "last successful run time UTC is %s".formatted("none"),
                       "batch size is %s".formatted(Integer.toString(batchSize))
                   )
            );
        }
        ArgumentCaptor<JobLastSuccessfulRunTimeEntity> savedRun = ArgumentCaptor.forClass(JobLastSuccessfulRunTimeEntity.class);
        verify(repository).save(savedRun.capture());
        assertThat(savedRun.getValue().getJobName()).isEqualTo("find-files-from-cvp");
        assertThat(savedRun.getValue().getLastSuccessfulRunTimestampUtc()).isEqualTo(START_TIME);
    }

    @Test
    void findFilesFromCvp_logsTimesAndSavesStartTime_whenPreviousRunExists() {
        int batchSize = 1000;
        String jobName = "find-files-from-cvp";

        JobLastSuccessfulRunTimeEntity previousRun = new JobLastSuccessfulRunTimeEntity();
        previousRun.setJobName(jobName);
        previousRun.setLastSuccessfulRunTimestampUtc(PREVIOUS_TIME);
        when(repository.findById(jobName)).thenReturn(Optional.of(previousRun));

        FindFilesFromCvpOrCarServiceImpl service =
            new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        try (LogCaptor logCaptor = LogCaptor.forClass(FindFilesFromCvpOrCarServiceImpl.class)) {
            service.findFiles("test-storage", "cvp", "find-files-from-cvp", batchSize);

            assertThat(logCaptor.getInfoLogs()).anySatisfy(message ->
               assertThat(message).contains(
                   "current time UTC is %s".formatted(START_TIME.toString()),
                   "last successful run time UTC is %s".formatted(PREVIOUS_TIME.toString()),
                   "batch size is %s".formatted(Integer.toString(batchSize))
               )
            );
        }

        ArgumentCaptor<JobLastSuccessfulRunTimeEntity> savedRun =
            ArgumentCaptor.forClass(JobLastSuccessfulRunTimeEntity.class);

        verify(repository).save(savedRun.capture());
        assertThat(savedRun.getValue().getJobName()).isEqualTo(jobName);
        assertThat(savedRun.getValue().getLastSuccessfulRunTimestampUtc()).isEqualTo(START_TIME);
    }

    @Test
    void findFilesFromCvp_doesNotSaveTimestamp_whenReadFails() {
        IllegalStateException failure = new IllegalStateException("Read failed");
        when(repository.findById("find-files-from-cvp")).thenThrow(failure);
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles("test-storage", "cvp", "find-files-from-cvp", 1000)).isSameAs(failure);

        verify(repository, never()).save(any());
    }

    @Test
    void findFilesFromCvp_propagatesFailure_whenSaveFails() {
        when(repository.findById("find-files-from-cvp")).thenReturn(Optional.empty());
        IllegalStateException failure = new IllegalStateException("Save failed");
        when(repository.save(any())).thenThrow(failure);
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles("test-storage", "cvp", "find-files-from-cvp", 1000)).isSameAs(failure);
    }

    @Test
    void findFilesFromCvp_throwsIllegalArgumentException_whenStorageAccountIsNull() {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles(null, "cvp", "find-files-from-cvp", 1000))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Storage account name must be configured");
    }

    @Test
    void findFilesFromCvp_throwsIllegalArgumentException_whenStorageAccountIsEmpty() {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles("", "cvp", "find-files-from-cvp", 1000))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Storage account name must be configured");
    }

    @Test
    void findFilesFromCvp_throwsIllegalArgumentException_whenContainerIsNull() {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles("test-storage", null, "find-files-from-cvp", 1000))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Container name must be configured");
    }

    @Test
    void findFilesFromCvp_throwsIllegalArgumentException_whenContainerIsEmpty() {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles("test-storage", "", "find-files-from-cvp", 1000))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Container name must be configured");
    }

    @Test
    void findFilesFromCar_logsTimesAndSavesStartTime_whenNoPreviousRunExists() {
        int batchSize = 1000;
        String jobName = "find-files-from-car";
        when(repository.findById(jobName)).thenReturn(Optional.empty());

        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        try (LogCaptor logCaptor = LogCaptor.forClass(FindFilesFromCvpOrCarServiceImpl.class)) {
            service.findFiles("test-storage", "car", "find-files-from-car", batchSize);

            assertThat(logCaptor.getInfoLogs()).anySatisfy(message ->
                   assertThat(message).contains(
                       "Job=find-files-from-car", "container=car", "storageAccount=test-storage",
                       "current time UTC is %s".formatted(START_TIME.toString()),
                       "last successful run time UTC is %s".formatted("none"),
                       "batch size is %s".formatted(Integer.toString(batchSize))
                   )
            );
        }
        ArgumentCaptor<JobLastSuccessfulRunTimeEntity> savedRun = ArgumentCaptor.forClass(JobLastSuccessfulRunTimeEntity.class);
        verify(repository).save(savedRun.capture());
        assertThat(savedRun.getValue().getJobName()).isEqualTo("find-files-from-car");
        assertThat(savedRun.getValue().getLastSuccessfulRunTimestampUtc()).isEqualTo(START_TIME);
    }

    @Test
    void findFilesFromCar_logsTimesAndSavesStartTime_whenPreviousRunExists() {
        int batchSize = 1000;
        String jobName = "find-files-from-car";

        JobLastSuccessfulRunTimeEntity previousRun = new JobLastSuccessfulRunTimeEntity();
        previousRun.setJobName(jobName);
        previousRun.setLastSuccessfulRunTimestampUtc(PREVIOUS_TIME);
        when(repository.findById(jobName)).thenReturn(Optional.of(previousRun));

        FindFilesFromCvpOrCarServiceImpl service =
            new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        try (LogCaptor logCaptor = LogCaptor.forClass(FindFilesFromCvpOrCarServiceImpl.class)) {
            service.findFiles("test-storage", "car", "find-files-from-car", batchSize);

            assertThat(logCaptor.getInfoLogs()).anySatisfy(message ->
               assertThat(message).contains(
                   "current time UTC is %s".formatted(START_TIME.toString()),
                   "last successful run time UTC is %s".formatted(PREVIOUS_TIME.toString()),
                   "batch size is %s".formatted(Integer.toString(batchSize))
               )
            );
        }

        ArgumentCaptor<JobLastSuccessfulRunTimeEntity> savedRun =
            ArgumentCaptor.forClass(JobLastSuccessfulRunTimeEntity.class);

        verify(repository).save(savedRun.capture());
        assertThat(savedRun.getValue().getJobName()).isEqualTo(jobName);
        assertThat(savedRun.getValue().getLastSuccessfulRunTimestampUtc()).isEqualTo(START_TIME);
    }

    @Test
    void findFilesFromCar_doesNotSaveTimestamp_whenReadFails() {
        IllegalStateException failure = new IllegalStateException("Read failed");
        when(repository.findById("find-files-from-car")).thenThrow(failure);
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles("test-storage", "car", "find-files-from-car", 1000)).isSameAs(failure);

        verify(repository, never()).save(any());
    }

    @Test
    void findFilesFromCar_propagatesFailure_whenSaveFails() {
        when(repository.findById("find-files-from-car")).thenReturn(Optional.empty());
        IllegalStateException failure = new IllegalStateException("Save failed");
        when(repository.save(any())).thenThrow(failure);
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles("test-storage", "car", "find-files-from-car", 1000)).isSameAs(failure);
    }

    @Test
    void findFilesFromCar_throwsIllegalArgumentException_whenStorageAccountIsNull() {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles(null, "car", "find-files-from-car", 1000))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Storage account name must be configured");
    }

    @Test
    void findFilesFromCar_throwsIllegalArgumentException_whenStorageAccountIsEmpty() {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles("", "car", "find-files-from-car", 1000))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Storage account name must be configured");
    }

    @Test
    void findFilesFromCar_throwsIllegalArgumentException_whenContainerIsNull() {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles("test-storage", null, "find-files-from-car", 1000))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Container name must be configured");
    }

    @Test
    void findFilesFromCar_throwsIllegalArgumentException_whenContainerIsEmpty() {
        FindFilesFromCvpOrCarServiceImpl service = new FindFilesFromCvpOrCarServiceImpl(repository, Clock.fixed(START_TIME, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.findFiles("test-storage", "", "find-files-from-car", 1000))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Container name must be configured");
    }
}
