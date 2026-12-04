package uk.gov.hmcts.darts.audio.service;

import com.azure.core.http.rest.PagedResponse;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.ListBlobsOptions;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Lists blob properties without downloading content or updating job progress.
 * The caller handles matching files one page at a time and records success only after all pages complete.
 */
@Service
public class AudioBlobPageReader {
    private static final DateTimeFormatter DATE_PREFIX = DateTimeFormatter.ofPattern("uuuu/MM/dd/");
    private static final Duration LIST_TIMEOUT = Duration.ofSeconds(30);

    /**
     * Reads files modified in [lastSuccessfulRun, runStartedAt). A null previous run lists all prefixes.
     * Page size controls Azure paging, not the total number of matching files returned.
     */
    public long readPages(BlobContainerClient container, Instant lastSuccessfulRun, Instant runStartedAt,
                          int pageSize, Consumer<List<BlobItem>> pageConsumer) {
        Objects.requireNonNull(container, "container");
        Objects.requireNonNull(runStartedAt, "runStartedAt");
        Objects.requireNonNull(pageConsumer, "pageConsumer");
        if (lastSuccessfulRun == null) {
            return readPrefix(container, null, null, runStartedAt, pageSize, pageConsumer);
        }
        if (lastSuccessfulRun.isAfter(runStartedAt)) {
            throw new IllegalArgumentException("Last successful run must not be after the current run start");
        }
        if (lastSuccessfulRun.equals(runStartedAt)) {
            return 0;
        }
        long matched = 0;
        LocalDate day = lastSuccessfulRun.atOffset(ZoneOffset.UTC).toLocalDate();
        while (day.atStartOfDay().toInstant(ZoneOffset.UTC).isBefore(runStartedAt)) {
            matched += readPrefix(container, day.format(DATE_PREFIX), lastSuccessfulRun, runStartedAt, pageSize, pageConsumer);
            day = day.plusDays(1);
        }
        return matched;
    }

    private long readPrefix(BlobContainerClient container, String prefix, Instant from, Instant until,
                            int pageSize, Consumer<List<BlobItem>> pageConsumer) {
        var options = new ListBlobsOptions().setPrefix(prefix).setMaxResultsPerPage(pageSize);
        long matched = 0;
        String continuationToken = null;
        do {
            checkInterrupted();
            // Request one page and pass its marker into the next list request.
            Iterator<PagedResponse<BlobItem>> pages = container.listBlobs(options, continuationToken, LIST_TIMEOUT)
                .iterableByPage().iterator();
            if (!pages.hasNext()) {
                break;
            }
            try (PagedResponse<BlobItem> page = pages.next()) {
                checkInterrupted();
                List<BlobItem> files = page.getValue().stream().filter(blob -> isWithinWindow(blob, from, until)).toList();
                if (!files.isEmpty()) {
                    pageConsumer.accept(files);
                    matched += files.size();
                }
                continuationToken = page.getContinuationToken();
            } catch (IOException exception) {
                throw new UncheckedIOException("Unable to close blob listing page", exception);
            }
        } while (continuationToken != null && !continuationToken.isEmpty());
        checkInterrupted();
        return matched;
    }

    private boolean isWithinWindow(BlobItem blob, Instant from, Instant until) {
        if (blob.getProperties() == null || blob.getProperties().getLastModified() == null) {
            throw new IllegalStateException("Blob listing did not include last-modified time");
        }
        Instant modified = blob.getProperties().getLastModified().toInstant();
        return (from == null || !modified.isBefore(from)) && modified.isBefore(until);
    }

    @SuppressWarnings("PMD.DoNotUseThreads") // Stop reading further pages if the task thread is interrupted.
    private void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException("Blob listing interrupted");
        }
    }
}
