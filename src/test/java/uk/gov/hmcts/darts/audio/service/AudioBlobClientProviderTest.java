package uk.gov.hmcts.darts.audio.service;

import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.gov.hmcts.darts.common.datamanagement.component.DataManagementAzureClientFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AudioBlobClientProviderTest {
    @Mock
    private DataManagementAzureClientFactory factory;
    @Mock
    private BlobServiceClient service;
    @Mock
    private BlobContainerClient container;

    @Test
    void getContainer_returnConfiguredContainer_matchingAccount() {
        when(factory.getBlobServiceClientWithManagedIdentity("cvp")).thenReturn(service);
        when(factory.getBlobContainerClient("recordings", service)).thenReturn(container);

        assertThat(new AudioBlobClientProvider(factory).getContainer("cvp", "recordings")).isSameAs(container);
    }

    @ParameterizedTest
    @CsvSource({",recordings", "cvp,"})
    void getContainer_rejectBeforeBuildingClient_missingConfiguration(String account, String name) {
        var provider = new AudioBlobClientProvider(factory);
        assertThatThrownBy(() -> provider.getContainer(account, name)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(factory);
    }

}
