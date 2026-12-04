package uk.gov.hmcts.darts.audio.model;

import java.time.Instant;

public record ExternalAudioFileToIngest(String sourceFullFilepath, Instant sourceLastModified) {
}
