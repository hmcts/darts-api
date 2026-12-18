package uk.gov.hmcts.darts.audio.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import uk.gov.hmcts.darts.audio.service.InboundAudioFailureCorrectionService;
import uk.gov.hmcts.darts.authorisation.component.UserIdentity;
import uk.gov.hmcts.darts.common.entity.ExternalObjectDirectoryEntity;
import uk.gov.hmcts.darts.common.entity.UserAccountEntity;
import uk.gov.hmcts.darts.common.repository.ExternalObjectDirectoryRepository;
import uk.gov.hmcts.darts.common.util.EodHelper;
import uk.gov.hmcts.darts.datamanagement.config.DataManagementConfiguration;
import uk.gov.hmcts.darts.datamanagement.service.DataManagementService;

import java.util.List;

import static java.util.Objects.nonNull;

@Service
@Slf4j
@RequiredArgsConstructor
public class InboundAudioFailureCorrectionServiceImpl implements InboundAudioFailureCorrectionService {

    // Define the maximum number of attempts allowed for correction
    public static final int MAX_ATTEMPTS = 3;
    private final ExternalObjectDirectoryRepository externalObjectDirectoryRepository;
    private final DataManagementService dataManagementService;
    private final DataManagementConfiguration dataManagementConfiguration;
    private final UserIdentity userIdentity;
    private final InboundAudioFailureCorrectionUpdateService inboundAudioFailureCorrectionUpdateService;

    @Override
    public void correctAudioFailure(int batchSize) {
        log.info("Correcting failed unstructured EODs for inbound audio using batch size {}", batchSize);

        List<ExternalObjectDirectoryEntity> failedEodsInUnstructured = externalObjectDirectoryRepository.findFailedAudiosWithMaxAttempts(
            EodHelper.unstructuredLocation(),
            EodHelper.failureStatus(),
            MAX_ATTEMPTS,
            Limit.of(batchSize)
        );

        log.info("Total number of failed unstructured EODs {} out of a batch size {}", failedEodsInUnstructured.size(), batchSize);

        var userAccount = userIdentity.getUserAccount();

        for (ExternalObjectDirectoryEntity eod : failedEodsInUnstructured) {
            try {
                restoreInboundBlobForFailedUnstructuredEod(eod, userAccount);
            } catch (Exception ex) {
                log.error("Failed to correct inbound audio file with EOD ID: {}.", eod.getId(), ex);
            }
        }
    }

    private void restoreInboundBlobForFailedUnstructuredEod(ExternalObjectDirectoryEntity unstructuredEod, UserAccountEntity userAccount) {
        if (!nonNull(unstructuredEod.getExternalLocation())) {
            log.warn("EOD ID: {} has no blob external location to restore.", unstructuredEod.getId());
            return;
        }

        String blobExternalLocation = unstructuredEod.getExternalLocation();
        boolean matchingInboundEodExists = externalObjectDirectoryRepository.existsByMediaAndExternalLocationTypeAndExternalLocation(
            unstructuredEod.getMedia(), EodHelper.inboundLocation(), blobExternalLocation
        );

        if (!matchingInboundEodExists) {
            log.warn("No matching inbound EOD found for failed unstructured EOD ID: {} and external location: {}",
                     unstructuredEod.getId(), blobExternalLocation);
            return;
        }

        log.info("Restoring inbound audio and resetting transfer attempts for failed unstructured EOD ID: {} from location: {}",
                 unstructuredEod.getId(), blobExternalLocation);
        dataManagementService.restoreBlobVersion(dataManagementConfiguration.getInboundContainerName(), blobExternalLocation);
        inboundAudioFailureCorrectionUpdateService.resetUnstructuredTransferAttempts(unstructuredEod.getId(), userAccount.getId());
    }
}
