package uk.gov.hmcts.darts.audio.service;

import com.azure.storage.blob.BlobContainerClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import uk.gov.hmcts.darts.common.datamanagement.component.DataManagementAzureClientFactory;

@Component
@RequiredArgsConstructor
public class AudioBlobClientProvider {
    private final DataManagementAzureClientFactory clientFactory;

    public BlobContainerClient getContainer(String storageAccountName, String containerName) {
        Assert.hasText(storageAccountName, "Storage account name must be configured");
        Assert.hasText(containerName, "Container name must be configured");
        var service = clientFactory.getBlobServiceClientWithManagedIdentity(storageAccountName);
        return clientFactory.getBlobContainerClient(containerName, service);
    }
}
