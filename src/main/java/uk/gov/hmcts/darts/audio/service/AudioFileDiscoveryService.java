package uk.gov.hmcts.darts.audio.service;

import com.azure.core.http.rest.PagedResponse;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.ListBlobsOptions;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import uk.gov.hmcts.darts.audio.config.AudioDiscoverySpikeConfig;
import uk.gov.hmcts.darts.audio.model.DiscoveredAudioFile;
import uk.gov.hmcts.darts.common.datamanagement.component.DataManagementAzureClientFactory;
import uk.gov.hmcts.darts.common.entity.JobLastSuccessfulRunTimeEntity;
import uk.gov.hmcts.darts.common.repository.ExternalAudioFileToIngestRepository;
import uk.gov.hmcts.darts.common.repository.JobLastSuccessfulRunTimeRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@Slf4j
@RequiredArgsConstructor
public class AudioFileDiscoveryService {
    private final DataManagementAzureClientFactory factory;
    private final AudioDiscoverySpikeConfig config;
    private final ExternalAudioFileToIngestRepository queueRepository;
    private final JobLastSuccessfulRunTimeRepository checkpointRepository;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public void discoverCvp(int pageSize) {
        discover("CVP", "audio-spike-cvp", config.getCvpContainer(), pageSize);
    }

    public void discoverCar(int pageSize) {
        discover("CAR", "audio-spike-car", config.getCarContainer(), pageSize);
    }

    private void discover(String source, String jobName, String containerName, int pageSize) {
        UUID runId = UUID.randomUUID();
        Instant startTime = clock.instant();
        long started = System.nanoTime();
        try {
            validateSettings(containerName, pageSize);
            Long recorded = transactionTemplate.execute(status -> {
                var checkpoint = checkpointRepository.findById(jobName).orElseGet(() -> {
                    var newCheckpoint = new JobLastSuccessfulRunTimeEntity();
                    newCheckpoint.setJobName(jobName);
                    return newCheckpoint;
                });
                Instant previousTime = checkpoint.getLastSuccessfulRunTimestampUtc();
                log.info("AudioDiscoverySpike run={} mode={} container={} currentTimeUtc={} lastSuccessfulRunTimeUtc={} status=STARTED",
                         runId, source, containerName, startTime, previousTime == null ? "none" : previousTime);
                var storage = factory.getBlobServiceClient(config.getConnectionString());
                var container = factory.getBlobContainerClient(containerName, storage);
                long inserted = recordFiles(container, previousTime, startTime, pageSize);
                checkpoint.setLastSuccessfulRunTimestampUtc(startTime);
                checkpointRepository.saveAndFlush(checkpoint);
                checkInterrupted();
                return inserted;
            });
            // execute returns only after commit, so a commit failure cannot be logged as success.
            log.info("AudioDiscoverySpike run={} mode={} container={} recordedCount={} elapsedMs={} status=SUCCESS",
                     runId, source, containerName, recorded, elapsed(started));
        } catch (RuntimeException exception) {
            log.error("AudioDiscoverySpike run={} mode={} container={} elapsedMs={} status=FAILED reason={}",
                      runId, source, containerName, elapsed(started), exception.getMessage(), exception);
            throw exception;
        }
    }

    private long recordFiles(BlobContainerClient container, Instant previousTime, Instant startTime, int pageSize) {
        long inserted = 0;
        var options = new ListBlobsOptions().setMaxResultsPerPage(Math.min(pageSize, 5000));
        for (PagedResponse<BlobItem> page : container.listBlobs(options, Duration.ofSeconds(30)).iterableByPage()) {
            try (page) {
                checkInterrupted();
                var candidates = candidates(container, page.getElements(), previousTime, startTime);
                inserted += queueRepository.insertNewFiles(candidates);
            } catch (IOException exception) {
                throw new UncheckedIOException("Unable to close blob listing page", exception);
            }
        }
        checkInterrupted();
        return inserted;
    }

    private List<DiscoveredAudioFile> candidates(BlobContainerClient container, Iterable<BlobItem> blobs,
                                                Instant previousTime, Instant startTime) {
        var candidates = new ArrayList<DiscoveredAudioFile>();
        for (BlobItem blob : blobs) {
            checkInterrupted();
            if (blob.getProperties() == null || blob.getProperties().getLastModified() == null) {
                throw new IllegalStateException("Blob listing did not include LastModified metadata");
            }
            Instant modified = blob.getProperties().getLastModified().toInstant();
            if ((previousTime == null || modified.isAfter(previousTime)) && !modified.isAfter(startTime)) {
                candidates.add(new DiscoveredAudioFile(container.getBlobClient(blob.getName()).getBlobUrl(), modified));
            }
        }
        return candidates;
    }

    private void validateSettings(String containerName, int pageSize) {
        if (!StringUtils.hasText(config.getConnectionString()) || !StringUtils.hasText(containerName) || pageSize <= 0) {
            throw new IllegalArgumentException("Configure discovery storage, container and a positive page size");
        }
    }

    // The automated-task framework cancels timed-out work by interrupting its worker thread.
    @SuppressWarnings("PMD.DoNotUseThreads")
    private void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException("Audio discovery interrupted before completion");
        }
    }

    private long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
