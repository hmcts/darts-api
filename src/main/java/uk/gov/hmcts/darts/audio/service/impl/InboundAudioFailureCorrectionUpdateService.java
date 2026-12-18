package uk.gov.hmcts.darts.audio.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.darts.common.repository.ExternalObjectDirectoryRepository;

import java.util.List;

@Service
@RequiredArgsConstructor
class InboundAudioFailureCorrectionUpdateService {

    private final ExternalObjectDirectoryRepository externalObjectDirectoryRepository;

    @Transactional
    public void resetUnstructuredTransferAttempts(Long unstructuredEodId, Integer userId) {
        externalObjectDirectoryRepository.updateEodTransferAttemptsWhereIdIn(0, userId, List.of(unstructuredEodId));
    }
}

