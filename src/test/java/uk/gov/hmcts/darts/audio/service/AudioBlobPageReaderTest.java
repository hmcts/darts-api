package uk.gov.hmcts.darts.audio.service;

import com.azure.core.http.rest.PagedIterable;
import com.azure.core.http.rest.PagedResponse;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.BlobItemProperties;
import com.azure.storage.blob.models.ListBlobsOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AudioBlobPageReaderTest {
    @Mock
    private BlobContainerClient container;
    @Mock
    private PagedIterable<BlobItem> listing;
    @Mock
    private PagedResponse<BlobItem> firstPage;
    @Mock
    private PagedResponse<BlobItem> secondPage;
    @Mock
    private PagedIterable<BlobItem> secondListing;
    private final AudioBlobPageReader reader = new AudioBlobPageReader();

    @ParameterizedTest
    @CsvSource({
        "2026-11-19T10:00:00Z,2026-11-19T10:10:00Z,2026/11/19/",
        "2026-11-19T23:50:00Z,2026-11-20T00:00:00Z,2026/11/19/",
        "2026-11-20T00:00:00Z,2026-11-20T00:10:00Z,2026/11/20/",
        "2026-11-19T23:50:00Z,2026-11-20T00:00:01Z,2026/11/19/;2026/11/20/",
        "2026-11-18T12:00:00Z,2026-11-20T09:00:00Z,2026/11/18/;2026/11/19/;2026/11/20/",
        "2026-12-31T10:10:00Z,2027-01-03T09:00:00Z,2026/12/31/;2027/01/01/;2027/01/02/;2027/01/03/",
        "2026-12-31T23:50:00Z,2027-01-01T00:00:00Z,2026/12/31/",
        "2026-12-31T23:50:00Z,2027-01-01T00:00:00.000000001Z,2026/12/31/;2027/01/01/",
        "2027-01-01T00:00:00Z,2027-01-01T00:00:00.000000001Z,2027/01/01/",
        "2027-01-31T23:50:00Z,2027-02-01T00:10:00Z,2027/01/31/;2027/02/01/",
        "2027-04-30T23:50:00Z,2027-05-01T00:10:00Z,2027/04/30/;2027/05/01/",
        "2027-02-28T23:50:00Z,2027-03-01T00:10:00Z,2027/02/28/;2027/03/01/",
        "2028-02-28T12:00:00Z,2028-03-01T09:00:00Z,2028/02/28/;2028/02/29/;2028/03/01/",
        "2028-02-29T23:50:00Z,2028-03-01T00:00:00Z,2028/02/29/",
        "2100-02-28T23:50:00Z,2100-03-01T00:10:00Z,2100/02/28/;2100/03/01/",
        "2000-02-28T23:50:00Z,2000-03-01T00:10:00Z,2000/02/28/;2000/02/29/;2000/03/01/",
        "2026-12-31T23:30:00-02:00,2027-01-01T02:00:00Z,2027/01/01/",
        "2027-01-01T00:30:00+02:00,2026-12-31T23:00:00Z,2026/12/31/",
        "2026-03-29T00:30:00Z,2026-03-29T02:30:00Z,2026/03/29/",
        "2026-10-25T00:30:00Z,2026-10-25T02:30:00Z,2026/10/25/"
    })
    void readPages_selectExpectedUtcPrefixes_runWindow(String from, String until, String prefixes) {
        List<String> actual = new ArrayList<>();
        when(container.listBlobs(any(ListBlobsOptions.class), nullable(String.class), any(Duration.class))).thenAnswer(invocation -> {
            actual.add(((ListBlobsOptions) invocation.getArgument(0)).getPrefix());
            return listing;
        });
        when(listing.iterableByPage()).thenReturn(List.of());

        assertThat(reader.readPages(container, Instant.parse(from), Instant.parse(until), 100, files -> { })).isZero();
        assertThat(actual).containsExactly(prefixes.split(";"));
    }

    @Test
    void readPages_filterBoundariesAndConsumeAllPages_multiplePages() throws Exception {
        Instant from = Instant.parse("2026-11-19T10:00:00Z");
        Instant until = from.plusSeconds(600);
        BlobItem lowerBoundary = blob("at-start", from);
        BlobItem inside = blob("inside", from.plusSeconds(1));
        when(container.listBlobs(any(ListBlobsOptions.class), nullable(String.class), any(Duration.class))).thenReturn(listing);
        when(container.listBlobs(any(ListBlobsOptions.class), eq("next-page"), any(Duration.class))).thenReturn(secondListing);
        when(listing.iterableByPage()).thenReturn(List.of(firstPage));
        when(secondListing.iterableByPage()).thenReturn(List.of(secondPage));
        when(firstPage.getContinuationToken()).thenReturn("next-page");
        when(firstPage.getValue()).thenReturn(List.of(blob("old", from.minusSeconds(1)), lowerBoundary));
        when(secondPage.getValue()).thenReturn(List.of(inside, blob("at-end", until)));
        List<List<BlobItem>> consumed = new ArrayList<>();

        assertThat(reader.readPages(container, from, until, 1, consumed::add)).isEqualTo(2);
        assertThat(consumed).containsExactly(List.of(lowerBoundary), List.of(inside));
        var options = ArgumentCaptor.forClass(ListBlobsOptions.class);
        verify(container).listBlobs(options.capture(), isNull(), any(Duration.class));
        assertThat(options.getValue().getMaxResultsPerPage()).isEqualTo(1);
        verify(firstPage).close();
        verify(secondPage).close();
        verify(container).listBlobs(any(ListBlobsOptions.class), eq("next-page"), any(Duration.class));
    }

    @Test
    void readPages_listWithoutDatePrefix_firstRun() {
        when(container.listBlobs(any(ListBlobsOptions.class), nullable(String.class), any(Duration.class))).thenReturn(listing);
        when(listing.iterableByPage()).thenReturn(List.of());
        assertThat(reader.readPages(container, null, Instant.now(), 100, files -> { })).isZero();
        var options = ArgumentCaptor.forClass(ListBlobsOptions.class);
        verify(container).listBlobs(options.capture(), isNull(), any(Duration.class));
        assertThat(options.getValue().getPrefix()).isNull();
    }

    @Test
    void readPages_rejectBeforeStorageCall_invalidWindow() {
        Instant now = Instant.parse("2026-11-19T10:00:00Z");
        assertThatThrownBy(() -> reader.readPages(container, now.plusSeconds(1), now, 100, files -> { }))
            .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(container);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 5000, 5001})
    void readPages_passValueToAzure_pageSize(int pageSize) {
        when(container.listBlobs(any(ListBlobsOptions.class), isNull(), any(Duration.class))).thenReturn(listing);
        when(listing.iterableByPage()).thenReturn(List.of());

        assertThat(reader.readPages(container, null, Instant.now(), pageSize, files -> { })).isZero();

        var options = ArgumentCaptor.forClass(ListBlobsOptions.class);
        verify(container).listBlobs(options.capture(), isNull(), any(Duration.class));
        assertThat(options.getValue().getMaxResultsPerPage()).isEqualTo(pageSize);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void readPages_azureSdkRejectsValue_nonPositivePageSize(int pageSize) {
        assertThatThrownBy(() -> reader.readPages(container, null, Instant.now(), pageSize, files -> { }))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("MaxResultsPerPage must be greater than 0.");
        verifyNoInteractions(container);
    }

    @Test
    void readPages_failAndClosePage_missingModifiedTime() throws Exception {
        when(container.listBlobs(any(ListBlobsOptions.class), nullable(String.class), any(Duration.class))).thenReturn(listing);
        when(listing.iterableByPage()).thenReturn(List.of(firstPage));
        when(firstPage.getValue()).thenReturn(List.of(mock(BlobItem.class)));
        assertThatThrownBy(() -> reader.readPages(container, null, Instant.now(), 100, files -> { }))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("last-modified");
        verify(firstPage).close();
    }

    @Test
    void readPages_propagateFailure_laterPageFails() {
        when(container.listBlobs(any(ListBlobsOptions.class), nullable(String.class), any(Duration.class))).thenReturn(listing);
        when(listing.iterableByPage()).thenReturn(List.of(firstPage));
        when(firstPage.getValue()).thenReturn(List.of());
        when(firstPage.getContinuationToken()).thenReturn("next-page");
        when(container.listBlobs(any(ListBlobsOptions.class), eq("next-page"), any(Duration.class)))
            .thenThrow(new IllegalStateException("Second page failed"));
        assertThatThrownBy(() -> reader.readPages(container, null, Instant.now(), 100, files -> { }))
            .isInstanceOf(IllegalStateException.class).hasMessage("Second page failed");
    }

    @Test
    void readPages_makeNoStorageCalls_emptyWindow() {
        Instant now = Instant.parse("2026-11-19T10:00:00Z");
        assertThat(reader.readPages(container, now, now, 2, files -> { })).isZero();
        verifyNoInteractions(container);
    }

    @Test
    void readPages_propagateAndClosePage_consumerFailure() throws Exception {
        Instant modified = Instant.parse("2026-11-19T10:00:00Z");
        when(container.listBlobs(any(ListBlobsOptions.class), nullable(String.class), any(Duration.class))).thenReturn(listing);
        when(listing.iterableByPage()).thenReturn(List.of(firstPage));
        when(firstPage.getValue()).thenReturn(List.of(blob("audio.mp4", modified)));
        var failure = new IllegalStateException("Page processing failed");
        assertThatThrownBy(() -> reader.readPages(container, modified, modified.plusSeconds(1), 2, files -> {
            throw failure;
        })).isSameAs(failure);
        verify(firstPage).close();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void readPages_continueToMatchingPage_pageWithoutMatchesAndToken(boolean emptyPage) throws Exception {
        Instant from = Instant.parse("2026-11-19T10:00:00Z");
        BlobItem matching = blob("matching.mp4", from);
        when(container.listBlobs(any(ListBlobsOptions.class), isNull(), any(Duration.class))).thenReturn(listing);
        when(container.listBlobs(any(ListBlobsOptions.class), eq("next"), any(Duration.class))).thenReturn(secondListing);
        when(listing.iterableByPage()).thenReturn(List.of(firstPage));
        when(secondListing.iterableByPage()).thenReturn(List.of(secondPage));
        when(firstPage.getValue()).thenReturn(emptyPage ? List.of() : List.of(blob("old.mp4", from.minusSeconds(1))));
        when(firstPage.getContinuationToken()).thenReturn("next");
        when(secondPage.getValue()).thenReturn(List.of(matching));
        List<BlobItem> actual = new ArrayList<>();

        assertThat(reader.readPages(container, from, from.plusSeconds(600), 2, actual::addAll)).isEqualTo(1);
        assertThat(actual).containsExactly(matching);
        verify(container, times(2)).listBlobs(any(ListBlobsOptions.class), nullable(String.class), any(Duration.class));
        verify(firstPage).close();
        verify(secondPage).close();
    }

    @Test
    void readPages_restartTokenForEachPrefix_multipleDates() {
        Instant from = Instant.parse("2026-11-19T23:50:00Z");
        when(container.listBlobs(any(ListBlobsOptions.class), isNull(), any(Duration.class))).thenReturn(listing);
        when(container.listBlobs(any(ListBlobsOptions.class), eq("next"), any(Duration.class))).thenReturn(secondListing);
        when(listing.iterableByPage()).thenReturn(List.of(firstPage));
        when(secondListing.iterableByPage()).thenReturn(List.of(secondPage));
        when(firstPage.getValue()).thenReturn(List.of());
        when(firstPage.getContinuationToken()).thenReturn("next");
        when(secondPage.getValue()).thenReturn(List.of());
        var options = ArgumentCaptor.forClass(ListBlobsOptions.class);
        var tokens = ArgumentCaptor.forClass(String.class);

        assertThat(reader.readPages(container, from, from.plusSeconds(601), 2, files -> { })).isZero();
        verify(container, times(4)).listBlobs(options.capture(), tokens.capture(), any(Duration.class));
        assertThat(tokens.getAllValues()).containsExactly(null, "next", null, "next");
        assertThat(options.getAllValues()).extracting(ListBlobsOptions::getPrefix)
            .containsExactly("2026/11/19/", "2026/11/19/", "2026/11/20/", "2026/11/20/");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void readPages_makeOnlyOneRequest_terminalMarker(String marker) {
        when(container.listBlobs(any(ListBlobsOptions.class), isNull(), any(Duration.class))).thenReturn(listing);
        when(listing.iterableByPage()).thenReturn(List.of(firstPage));
        when(firstPage.getValue()).thenReturn(List.of());
        when(firstPage.getContinuationToken()).thenReturn(marker);

        assertThat(reader.readPages(container, null, Instant.now(), 2, files -> { })).isZero();
        verify(container, times(1)).listBlobs(any(ListBlobsOptions.class), nullable(String.class), any(Duration.class));
    }

    @Test
    void readPages_propagateFailure_pageCloseFailure() throws Exception {
        when(container.listBlobs(any(ListBlobsOptions.class), isNull(), any(Duration.class))).thenReturn(listing);
        when(listing.iterableByPage()).thenReturn(List.of(firstPage));
        when(firstPage.getValue()).thenReturn(List.of());
        doThrow(new IOException("Close failed")).when(firstPage).close();

        assertThatThrownBy(() -> reader.readPages(container, null, Instant.now(), 2, files -> { }))
            .isInstanceOf(UncheckedIOException.class).hasCauseInstanceOf(IOException.class);
    }

    @Test
    @SuppressWarnings("PMD.DoNotUseThreads")
    void readPages_makeNoStorageCalls_cancelledRead() {
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> reader.readPages(container, null, Instant.now(), 2, files -> { }))
                .isInstanceOf(IllegalStateException.class).hasMessage("Blob listing interrupted");
            verifyNoInteractions(container);
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @CsvSource({
        "2027-01-01T00:00:00Z,2027-02-01T00:00:00Z,31,2027/01/01/,2027/01/31/",
        "2027-01-01T00:00:00Z,2028-01-01T00:00:00Z,365,2027/01/01/,2027/12/31/",
        "2028-01-01T00:00:00Z,2029-01-01T00:00:00Z,366,2028/01/01/,2028/12/31/"
    })
    void readPages_visitEveryDateOnce_longGap(String from, String until, int expectedDays, String first, String last) {
        List<String> prefixes = new ArrayList<>();
        when(container.listBlobs(any(ListBlobsOptions.class), isNull(), any(Duration.class))).thenAnswer(invocation -> {
            prefixes.add(((ListBlobsOptions) invocation.getArgument(0)).getPrefix());
            return listing;
        });
        when(listing.iterableByPage()).thenReturn(List.of());

        assertThat(reader.readPages(container, Instant.parse(from), Instant.parse(until), 2, files -> { })).isZero();
        assertThat(prefixes).hasSize(expectedDays).doesNotHaveDuplicates().isSorted();
        assertThat(prefixes.getFirst()).isEqualTo(first);
        assertThat(prefixes.getLast()).isEqualTo(last);
    }

    @ParameterizedTest
    @CsvSource({
        "2026-12-31T10:09:59.999999999Z,false",
        "2026-12-31T10:10:00Z,true",
        "2026-12-31T10:10:00.000000001Z,true",
        "2027-01-01T12:00:00Z,true",
        "2027-01-03T08:59:59.999999999Z,true",
        "2027-01-03T09:00:00Z,false",
        "2027-01-03T09:00:00.000000001Z,false"
    })
    void readPages_filterWithNanosecondPrecision_yearBoundaryWindow(String timestamp, boolean included) {
        BlobItem file = blob("2026/12/31/COURT/audio.mp4", Instant.parse(timestamp));
        when(container.listBlobs(any(ListBlobsOptions.class), isNull(), any(Duration.class))).thenReturn(listing);
        // Only the first date has a file. Other date prefixes return no pages.
        when(listing.iterableByPage()).thenReturn(List.of(firstPage)).thenReturn(List.of());
        when(firstPage.getValue()).thenReturn(List.of(file));
        List<BlobItem> actual = new ArrayList<>();

        long count = reader.readPages(container, Instant.parse("2026-12-31T10:10:00Z"),
                                      Instant.parse("2027-01-03T09:00:00Z"), 2, actual::addAll);

        assertThat(count).isEqualTo(included ? 1 : 0);
        assertThat(actual).containsExactlyElementsOf(included ? List.of(file) : List.of());
    }

    @ParameterizedTest
    @CsvSource({"2026-12-31T00:00:00Z", "2026-12-31T23:59:59.999999999Z", "2028-02-29T12:00:00Z"})
    void readPages_makeNoStorageCalls_equalTimestamps(Instant timestamp) {
        assertThat(reader.readPages(container, timestamp, timestamp, 2, files -> { })).isZero();
        verifyNoInteractions(container);
    }

    @ParameterizedTest
    @CsvSource({
        "2026-12-31T23:59:59Z,true",
        "2027-01-01T00:00:00Z,false",
        "2027-01-01T00:00:00.000000001Z,false"
    })
    void readPages_filterAtCurrentRun_firstRun(String timestamp, boolean included) {
        Instant until = Instant.parse("2027-01-01T00:00:00Z");
        BlobItem file = blob("audio.mp4", Instant.parse(timestamp));
        when(container.listBlobs(any(ListBlobsOptions.class), isNull(), any(Duration.class))).thenReturn(listing);
        when(listing.iterableByPage()).thenReturn(List.of(firstPage));
        when(firstPage.getValue()).thenReturn(List.of(file));
        List<BlobItem> actual = new ArrayList<>();

        long count = reader.readPages(container, null, until, 2, actual::addAll);

        assertThat(count).isEqualTo(included ? 1 : 0);
        assertThat(actual).containsExactlyElementsOf(included ? List.of(file) : List.of());
    }

    private BlobItem blob(String name, Instant modified) {
        return new BlobItem().setName(name).setProperties(new BlobItemProperties().setLastModified(modified.atOffset(ZoneOffset.UTC)));
    }
}
