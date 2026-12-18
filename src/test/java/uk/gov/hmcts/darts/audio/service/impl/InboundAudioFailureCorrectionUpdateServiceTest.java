package uk.gov.hmcts.darts.audio.service.impl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.darts.common.repository.ExternalObjectDirectoryRepository;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class InboundAudioFailureCorrectionUpdateServiceTest {

    private static final long EOD_ID = 123L;
    private static final int USER_ID = 987;

    @Mock
    private ExternalObjectDirectoryRepository externalObjectDirectoryRepository;

    @InjectMocks
    private InboundAudioFailureCorrectionUpdateService service;

    @Test
    void resetUnstructuredTransferAttempts_shouldSetAttemptsToZero_whenInvoked() {
        service.resetUnstructuredTransferAttempts(EOD_ID, USER_ID);

        verify(externalObjectDirectoryRepository).updateEodTransferAttemptsWhereIdIn(
            0,
            USER_ID,
            List.of(EOD_ID)
        );
    }

    @Test
    void resetUnstructuredTransferAttempts_shouldBeTransactional() throws NoSuchMethodException {
        assertThat(InboundAudioFailureCorrectionUpdateService.class.getMethod(
            "resetUnstructuredTransferAttempts", Long.class, Integer.class
        )
                       .isAnnotationPresent(Transactional.class))
            .isTrue();
    }
}


