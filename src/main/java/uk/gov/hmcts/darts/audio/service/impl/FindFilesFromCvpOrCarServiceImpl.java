package uk.gov.hmcts.darts.audio.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.darts.audio.service.FindFilesFromCvpOrCarService;
import uk.gov.hmcts.darts.common.entity.JobLastSuccessfulRunTimeEntity;
import uk.gov.hmcts.darts.common.repository.JobLastSuccessfulRunTimeRepository;

import java.time.Clock;
import java.time.Instant;

@Service
@Slf4j
@RequiredArgsConstructor
public class FindFilesFromCvpOrCarServiceImpl implements FindFilesFromCvpOrCarService {

    private final JobLastSuccessfulRunTimeRepository jobLastSuccessfulRunTimeRepository;
    private final Clock clock;

    @Override
    @Transactional
    public void findFiles(String storageAccountName, String containerName, String jobName, int batchSize) {
        if (StringUtils.isBlank(storageAccountName)) {
            throw new IllegalArgumentException("Storage account name must be configured");
        }
        if (StringUtils.isBlank(containerName)) {
            throw new IllegalArgumentException("Container name must be configured");
        }
        Instant jobStartTime = clock.instant();
        JobLastSuccessfulRunTimeEntity lastRun = jobLastSuccessfulRunTimeRepository.findById(jobName)
            .orElseGet(() -> {
                JobLastSuccessfulRunTimeEntity newLastRun = new JobLastSuccessfulRunTimeEntity();
                newLastRun.setJobName(jobName);
                return newLastRun;
            });
        Instant lastSuccessfulRunTime = lastRun.getLastSuccessfulRunTimestampUtc();
        log.info("Job={}, container={}, storageAccount={}, current time UTC is {}, last successful run time UTC is {}, and batch size is {}.",
                 jobName, containerName, storageAccountName,
                 jobStartTime,
                 lastSuccessfulRunTime == null ? "none" : lastSuccessfulRunTime,
                 batchSize);
        // Future file discovery belongs here, before advancing the successful run timestamp.

        lastRun.setLastSuccessfulRunTimestampUtc(jobStartTime);
        jobLastSuccessfulRunTimeRepository.save(lastRun);
    }
}
