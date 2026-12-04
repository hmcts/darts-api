package uk.gov.hmcts.darts.audio.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.darts.audio.model.ExternalAudioFileToIngest;
import uk.gov.hmcts.darts.audio.service.AudioBlobClientProvider;
import uk.gov.hmcts.darts.audio.service.AudioBlobPageReader;
import uk.gov.hmcts.darts.audio.service.FindFilesFromCvpOrCarService;
import uk.gov.hmcts.darts.common.entity.JobLastSuccessfulRunTimeEntity;
import uk.gov.hmcts.darts.common.repository.ExternalAudioFileToIngestRepository;
import uk.gov.hmcts.darts.common.repository.JobLastSuccessfulRunTimeRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

@Service
@Slf4j
@RequiredArgsConstructor
public class FindFilesFromCvpOrCarServiceImpl implements FindFilesFromCvpOrCarService {

    private final JobLastSuccessfulRunTimeRepository jobLastSuccessfulRunTimeRepository;
    private final Clock clock;
    private final AudioBlobClientProvider clientProvider;
    private final AudioBlobPageReader blobReader;
    private final ExternalAudioFileToIngestRepository fileRepository;

    @Override
    @Transactional
    public void findFiles(String storageAccountName, String containerName, String jobName, int batchSize) {
        try {
            Instant jobStartTime = clock.instant();
            JobLastSuccessfulRunTimeEntity lastRun = jobLastSuccessfulRunTimeRepository.findById(jobName)
                .orElseGet(() -> {
                    JobLastSuccessfulRunTimeEntity newLastRun = new JobLastSuccessfulRunTimeEntity();
                    newLastRun.setJobName(jobName);
                    return newLastRun;
                });
            Instant lastSuccessfulRunTime = lastRun.getLastSuccessfulRunTimestampUtc();
            log.info("Job {}, container={}, storageAccount={}, current time UTC is {}, last successful run time UTC is {}, and batch size is {}",
                     jobName, containerName, storageAccountName,
                     jobStartTime,
                     lastSuccessfulRunTime == null ? "none" : lastSuccessfulRunTime,
                     batchSize);
            var container = clientProvider.getContainer(storageAccountName, containerName);
            AtomicLong recorded = new AtomicLong();
            blobReader.readPages(container, lastSuccessfulRunTime, jobStartTime, batchSize, files -> {
                var records = files.stream().map(file -> new ExternalAudioFileToIngest(
                    container.getBlobClient(file.getName()).getBlobUrl(), file.getProperties().getLastModified().toInstant())).toList();
                recorded.addAndGet(fileRepository.insertNewFiles(records));
            });

            lastRun.setLastSuccessfulRunTimestampUtc(jobStartTime);
            jobLastSuccessfulRunTimeRepository.saveAndFlush(lastRun);
            log.info("Job {} successfully recorded {} new audio files", jobName, recorded.get());
        } catch (RuntimeException exception) {
            log.error("Job {} failed while recording audio files: {}", jobName, exception.getMessage(), exception);
            throw exception;
        }
    }
}
