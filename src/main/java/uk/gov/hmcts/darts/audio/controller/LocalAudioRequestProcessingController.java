package uk.gov.hmcts.darts.audio.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.hmcts.darts.audio.service.AudioTransformationService;

@RestController
@Profile("local")
@RequiredArgsConstructor
public class LocalAudioRequestProcessingController {

    private final AudioTransformationService audioTransformationService;

    @PostMapping("/local/audio-requests/process")
    public ResponseEntity<Void> processOpenAudioRequests() {
        audioTransformationService.handleKedaInvocationForMediaRequests();
        return ResponseEntity.noContent().build();
    }
}
