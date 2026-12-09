package uk.gov.hmcts.darts.transcriptions.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompareMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.darts.audit.api.AuditApi;
import uk.gov.hmcts.darts.authorisation.component.UserIdentity;
import uk.gov.hmcts.darts.common.entity.ExternalLocationTypeEntity;
import uk.gov.hmcts.darts.common.entity.ObjectRecordStatusEntity;
import uk.gov.hmcts.darts.common.entity.TranscriptionEntity;
import uk.gov.hmcts.darts.common.entity.UserAccountEntity;
import uk.gov.hmcts.darts.retention.enums.RetentionConfidenceScoreEnum;
import uk.gov.hmcts.darts.testutils.IntegrationBase;
import uk.gov.hmcts.darts.testutils.stubs.AuthorisationStub;
import uk.gov.hmcts.darts.testutils.stubs.TranscriptionStub;

import java.util.UUID;

import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.CONTENT_TYPE;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gov.hmcts.darts.audit.api.AuditActivity.DOWNLOAD_TRANSCRIPTION;
import static uk.gov.hmcts.darts.common.enums.ExternalLocationTypeEnum.ARM;
import static uk.gov.hmcts.darts.common.enums.ObjectRecordStatusEnum.STORED;

@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "darts.storage.blob.arm-down-for-maintenance=true"
})
@Transactional
class TranscriptionControllerDownloadTranscriptArmDownIntTest extends IntegrationBase {

    private static final String URL_TEMPLATE = "/transcriptions/{transcription_id}/document";

    @Autowired
    private AuthorisationStub authorisationStub;
    @Autowired
    private TranscriptionStub transcriptionStub;
    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private UserIdentity mockUserIdentity;
    @MockitoBean
    private AuditApi mockAuditApi;

    private TranscriptionEntity transcriptionEntity;
    private UserAccountEntity testUser;
    private Long transcriptionId;

    @BeforeEach
    void setUp() {
        authorisationStub.givenTestSchema();
        transcriptionEntity = authorisationStub.getTranscriptionEntity();
        transcriptionId = transcriptionEntity.getId();
        testUser = authorisationStub.getTestUser();

        when(mockUserIdentity.getUserAccount()).thenReturn(testUser);
        doNothing().when(mockAuditApi)
            .record(DOWNLOAD_TRANSCRIPTION, testUser, transcriptionEntity.getCourtCase());
    }

    @Test
    void downloadTranscript_shouldReturnServiceUnavailable_whenArmIsDownForMaintenance() throws Exception {
        ObjectRecordStatusEntity storedStatus = dartsDatabase.getObjectRecordStatusEntity(STORED);
        ExternalLocationTypeEntity armLocation = dartsDatabase.getExternalLocationTypeEntity(ARM);
        transcriptionStub.updateTranscriptionWithDocument(
            transcriptionEntity,
            "Test Document.docx",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            11_937,
            testUser,
            storedStatus,
            armLocation,
            UUID.randomUUID().toString(),
            "xi/XkzD2HuqTUzDafW8Cgw==",
            RetentionConfidenceScoreEnum.CASE_PERFECTLY_CLOSED,
            "reason"
        );

        MvcResult mvcResult = mockMvc.perform(MockMvcRequestBuilders.get(URL_TEMPLATE, transcriptionId))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().string(CONTENT_TYPE, "application/problem+json"))
            .andReturn();

        JSONAssert.assertEquals(
            "{\"type\":\"ARM_DOWN_FOR_MAINTENTANCE_100\",\"title\":\"ARM is down for maintenance\",\"status\":503}",
            mvcResult.getResponse().getContentAsString(),
            JSONCompareMode.NON_EXTENSIBLE
        );
        verify(mockAuditApi).record(DOWNLOAD_TRANSCRIPTION, testUser, transcriptionEntity.getCourtCase());
    }
}
