package uk.gov.hmcts.darts.audio.model;

import java.time.Instant;

public record DiscoveredAudioFile(String sourceFullFilepath, Instant lastModified) {
}
