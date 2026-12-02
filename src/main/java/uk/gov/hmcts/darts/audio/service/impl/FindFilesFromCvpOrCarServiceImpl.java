package uk.gov.hmcts.darts.audio.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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

    private static final String JOB_NAME = "find-files-from-cvp";

    private final JobLastSuccessfulRunTimeRepository jobLastSuccessfulRunTimeRepository;
    private final Clock clock;

    @Override
    @Transactional
    public void findFilesFromCvp(int batchSize) {
        Instant jobStartTime = clock.instant();
        JobLastSuccessfulRunTimeEntity lastRun = jobLastSuccessfulRunTimeRepository.findById(JOB_NAME)
            .orElseGet(() -> {
                JobLastSuccessfulRunTimeEntity newLastRun = new JobLastSuccessfulRunTimeEntity();
                newLastRun.setJobName(JOB_NAME);
                return newLastRun;
            });
        Instant lastSuccessfulRunTime = lastRun.getLastSuccessfulRunTimestampUtc();
        log.info("FindFilesfromCVP job: current time UTC is {}, last successful run time UTC is {}, and batch size is {}",
                 jobStartTime,
                 lastSuccessfulRunTime == null ? "none" : lastSuccessfulRunTime,
                 batchSize);
        // Future file discovery belongs here, before advancing the successful run timestamp.

        lastRun.setLastSuccessfulRunTimestampUtc(jobStartTime);
        jobLastSuccessfulRunTimeRepository.save(lastRun);
    }
}
