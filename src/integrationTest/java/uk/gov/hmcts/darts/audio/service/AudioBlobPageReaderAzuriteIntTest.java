package uk.gov.hmcts.darts.audio.service;

import com.azure.core.util.BinaryData;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.BlobStorageException;
import com.azure.storage.blob.models.ListBlobsOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

/**
 * Opt-in tests against an already running Azurite. No Spring context, PostgreSQL or Testcontainers required.
 * AZURITE_TEST_CONNECTION_STRING must target the local emulator. Each test creates and removes its own container.
 */
@EnabledIfEnvironmentVariable(named = "AZURITE_TEST_CONNECTION_STRING", matches = ".+")
class AudioBlobPageReaderAzuriteIntTest {
    private final AudioBlobPageReader reader = new AudioBlobPageReader();
    private BlobContainerClient container;

    @BeforeEach
    void createContainer() {
        var service = new BlobServiceClientBuilder()
            .connectionString(System.getenv("AZURITE_TEST_CONNECTION_STRING"))
            .buildClient();
        container = spy(service.createBlobContainer("cvp-reader-it-" + UUID.randomUUID()));
    }

    @AfterEach
    void deleteContainer() {
        if (container != null) {
            container.deleteIfExists();
        }
    }

    @ParameterizedTest
    @CsvSource({
        "2026-11-19T10:00:00Z,2026-11-19T10:10:00Z,2026/11/19/",
        "2026-11-19T23:50:00Z,2026-11-20T00:00:00Z,2026/11/19/",
        "2026-11-20T00:00:00Z,2026-11-20T00:10:00Z,2026/11/20/",
        "2026-11-19T23:50:00Z,2026-11-20T00:00:01Z,2026/11/19/;2026/11/20/",
        "2026-11-18T12:00:00Z,2026-11-20T09:00:00Z,2026/11/18/;2026/11/19/;2026/11/20/"
    })
    void readPages_queryExpectedPrefixes_ticketWindow(String from, String until, String prefixes) {
        List<BlobItem> actual = new ArrayList<>();
        // These historical windows verify real list requests, including empty date folders.
        reader.readPages(container, Instant.parse(from), Instant.parse(until), 2, actual::addAll);

        var options = ArgumentCaptor.forClass(ListBlobsOptions.class);
        verify(container, atLeastOnce()).listBlobs(options.capture(), nullable(String.class), any(Duration.class));
        assertThat(options.getAllValues()).extracting(ListBlobsOptions::getPrefix).containsExactly(prefixes.split(";"));
        assertThat(actual).isEmpty();
    }

    @Test
    void readPages_followContinuationTokensWithoutDuplicates_eightFiles() {
        String folder = prefix(LocalDate.now(ZoneOffset.UTC));
        List<String> expected = new ArrayList<>();
        for (int index = 0; index < 8; index++) {
            String name = folder + "MAGS-COURTHOUSE1/" + UUID.randomUUID() + ".mp4";
            upload(name);
            expected.add(name);
        }
        List<BlobItem> actual = new ArrayList<>();
        List<Integer> pageSizes = new ArrayList<>();
        Instant until = latestModified(expected).plusSeconds(1);
        long count = reader.readPages(container, until.minusSeconds(3600), until, 2, files -> {
            actual.addAll(files);
            pageSizes.add(files.size());
        });

        assertThat(count).isEqualTo(8);
        assertThat(actual).extracting(BlobItem::getName).containsExactlyInAnyOrderElementsOf(expected);
        var tokens = ArgumentCaptor.forClass(String.class);
        verify(container, atLeastOnce()).listBlobs(any(ListBlobsOptions.class), tokens.capture(), any(Duration.class));
        assertThat(tokens.getAllValues()).containsNull().anySatisfy(token -> assertThat(token).isNotBlank());
        assertThat(pageSizes).hasSizeGreaterThan(1).allSatisfy(size -> assertThat(size).isBetween(1, 2));
    }

    @Test
    void readPages_includeOldFolderWithRecentUpload_filesAcrossDates() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        List<String> expected = List.of(prefix(today.minusDays(2)) + "COURT/old.mp4",
                                        prefix(today.minusDays(1)) + "COURT/yesterday.mp4",
                                        prefix(today) + "COURT/today.mp4");
        expected.forEach(this::upload);
        upload(prefix(today.minusDays(3)) + "COURT/outside-prefix.mp4");
        Instant until = latestModified(expected).plusSeconds(1);
        List<BlobItem> actual = new ArrayList<>();

        long count = reader.readPages(container, today.minusDays(2).atStartOfDay().toInstant(ZoneOffset.UTC), until, 2, actual::addAll);

        assertThat(count).isEqualTo(3);
        assertThat(actual).extracting(BlobItem::getName).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void readPages_includeLowerAndExcludeUpperBoundary_modifiedAtBoundary() {
        String name = prefix(LocalDate.now(ZoneOffset.UTC)) + "COURT/boundary.mp4";
        upload(name);
        Instant modified = latestModified(List.of(name));
        List<BlobItem> actual = new ArrayList<>();

        assertThat(reader.readPages(container, modified, modified.plusSeconds(1), 2, actual::addAll)).isEqualTo(1);
        assertThat(actual).extracting(BlobItem::getName).containsExactly(name);
        actual.clear();
        assertThat(reader.readPages(container, modified.minusSeconds(1), modified, 2, actual::addAll)).isZero();
        assertThat(reader.readPages(container, modified.plusSeconds(1), modified.plusSeconds(2), 2, actual::addAll)).isZero();
        assertThat(actual).isEmpty();
    }

    @Test
    void readPages_includeAllFolders_noPreviousRun() {
        List<String> names = List.of("2026/11/27/COURT/first.mp4", "2026/12/03/COURT/second.mp4");
        names.forEach(this::upload);
        List<BlobItem> actual = new ArrayList<>();

        assertThat(reader.readPages(container, null, latestModified(names).plusSeconds(1), 1, actual::addAll)).isEqualTo(2);
        assertThat(actual).extracting(BlobItem::getName).containsExactlyInAnyOrderElementsOf(names);
    }

    @Test
    void readPages_propagateStorageFailure_missingContainer() {
        container.delete();
        assertThatThrownBy(() -> reader.readPages(container, null, Instant.now(), 2, files -> { }))
            .isInstanceOf(BlobStorageException.class)
            .satisfies(exception -> assertThat(((BlobStorageException) exception).getStatusCode()).isEqualTo(404));
    }

    private void upload(String name) {
        container.getBlobClient(name).upload(BinaryData.fromString("local reader test"));
    }

    private Instant latestModified(List<String> names) {
        return names.stream().map(name -> container.getBlobClient(name).getProperties().getLastModified().toInstant())
            .max(Instant::compareTo).orElseThrow();
    }

    private String prefix(LocalDate date) {
        return date.format(DateTimeFormatter.ofPattern("uuuu/MM/dd/"));
    }
}
