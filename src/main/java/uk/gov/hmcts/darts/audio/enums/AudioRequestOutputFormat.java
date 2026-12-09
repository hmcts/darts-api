package uk.gov.hmcts.darts.audio.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum AudioRequestOutputFormat {

    MP3("mp3"),
    MP4("mp4"),
    M4A("m4a"),
    ZIP("zip");

    private final String extension;

    public static AudioRequestOutputFormat fromExtension(String extension) {
        for (AudioRequestOutputFormat outputFormat : values()) {
            if (outputFormat.extension.equalsIgnoreCase(extension)) {
                return outputFormat;
            }
        }
        return MP3;
    }
}
