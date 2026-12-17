package uk.gov.hmcts.darts.audio.service.impl;

import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClient;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.ListBlobsOptions;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.darts.audio.service.FindFilesFromCvpOrCarService;
import uk.gov.hmcts.darts.common.datamanagement.component.DataManagementAzureClientFactory;
import uk.gov.hmcts.darts.common.entity.JobLastSuccessfulRunTimeEntity;
import uk.gov.hmcts.darts.common.repository.JobLastSuccessfulRunTimeRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@Service
@Slf4j
@RequiredArgsConstructor
public class FindFilesFromCvpOrCarServiceImpl implements FindFilesFromCvpOrCarService {

    private final JobLastSuccessfulRunTimeRepository jobLastSuccessfulRunTimeRepository;
    private final DataManagementAzureClientFactory dataManagementAzureClientFactory;
    private final Clock clock;

    @Override
    @Transactional
    public void findFiles(String storageAccountUrl, String containerName, String jobName, int batchSize) {
        log.info("Job={}, container={}, storageAccount={}, and batch size is {}.",
                 jobName, containerName, storageAccountUrl, batchSize);
        if (StringUtils.isBlank(storageAccountUrl)) {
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
                 jobName, containerName, storageAccountUrl,
                 jobStartTime,
                 lastSuccessfulRunTime == null ? "none" : lastSuccessfulRunTime,
                 batchSize);

        // lines 56 to 62 are temporarily proving that we can connect to the blob store and will be replaced by the find files logic
        BlobServiceClient blobServiceClient = dataManagementAzureClientFactory.getBlobServiceClientWithIdentity(storageAccountUrl);
        BlobContainerClient blobContainerClient = dataManagementAzureClientFactory.getBlobContainerClient(containerName, blobServiceClient);
        ListBlobsOptions options = new ListBlobsOptions().setMaxResultsPerPage(batchSize);
        for (BlobItem blobItem : blobContainerClient.listBlobs(options, Duration.ofSeconds(30))) {
            log.info("Job={}, container={}, storageAccount={}, found file={}",
                     jobName, containerName, storageAccountUrl, blobItem.getName());
        }

        lastRun.setLastSuccessfulRunTimestampUtc(jobStartTime);
        jobLastSuccessfulRunTimeRepository.save(lastRun);
    }
}
