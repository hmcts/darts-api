package uk.gov.hmcts.darts.event.controller;


import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import uk.gov.hmcts.darts.audio.service.impl.MagistratesAudioLinkingJobOption1;
import uk.gov.hmcts.darts.audio.service.impl.MagistratesAudioLinkingJobOption2;
import uk.gov.hmcts.darts.audio.service.impl.MagistratesAudioLinkingJobOption3;
import uk.gov.hmcts.darts.authorisation.annotation.Authorisation;
import uk.gov.hmcts.darts.authorisation.component.UserIdentity;
import uk.gov.hmcts.darts.common.model.PostAdminSearchRequest;
import uk.gov.hmcts.darts.common.service.DataAnonymisationService;
import uk.gov.hmcts.darts.common.util.AdminSearchRequestValidator;
import uk.gov.hmcts.darts.event.component.DartsEventMapper;
import uk.gov.hmcts.darts.event.http.api.EventApi;
import uk.gov.hmcts.darts.event.model.AdminEventSearch;
import uk.gov.hmcts.darts.event.model.AdminGetEventById200Response;
import uk.gov.hmcts.darts.event.model.AdminGetVersionsByEventIdResponseResult;
import uk.gov.hmcts.darts.event.model.AdminObfuscateEveByIdsRequest;
import uk.gov.hmcts.darts.event.model.AdminSearchEventResponseResult;
import uk.gov.hmcts.darts.event.model.CourtLog;
import uk.gov.hmcts.darts.event.model.CourtLogsPostRequestBody;
import uk.gov.hmcts.darts.event.model.DartsEvent;
import uk.gov.hmcts.darts.event.model.EventMapping;
import uk.gov.hmcts.darts.event.model.EventsResponse;
import uk.gov.hmcts.darts.event.model.PatchAdminEventByIdRequest;
import uk.gov.hmcts.darts.event.service.CourtLogsService;
import uk.gov.hmcts.darts.event.service.EventDispatcher;
import uk.gov.hmcts.darts.event.service.EventMappingService;
import uk.gov.hmcts.darts.event.service.EventSearchService;
import uk.gov.hmcts.darts.event.service.EventService;
import uk.gov.hmcts.darts.event.service.handler.EventHandlerEnumerator;
import uk.gov.hmcts.darts.util.DataUtil;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import javax.validation.Valid;

import static uk.gov.hmcts.darts.authorisation.constants.AuthorisationConstants.SECURITY_SCHEMES_BEARER_AUTH;
import static uk.gov.hmcts.darts.authorisation.enums.ContextIdEnum.ANY_ENTITY_ID;
import static uk.gov.hmcts.darts.common.enums.SecurityRoleEnum.CPP;
import static uk.gov.hmcts.darts.common.enums.SecurityRoleEnum.MID_TIER;
import static uk.gov.hmcts.darts.common.enums.SecurityRoleEnum.SUPER_ADMIN;
import static uk.gov.hmcts.darts.common.enums.SecurityRoleEnum.SUPER_USER;
import static uk.gov.hmcts.darts.common.enums.SecurityRoleEnum.XHIBIT;

@Slf4j
@RequiredArgsConstructor
@RestController
@ConditionalOnProperty(prefix = "darts", name = "api-pod", havingValue = "true")
@SuppressWarnings({
    "checkstyle.LineLengthCheck",
    "PMD.TooManyMethods",
    "PMD.CouplingBetweenObjects"//TODO - refactor to reduce coupling when this class is next edited
})
public class EventsController implements EventApi {

    private static final String DATE_QUERY_PARAMETER_NAME = "date";
    private static final String CASE_TYPE_QUERY_PARAMETER_NAME = "caseType";

    private final CourtLogsService courtLogsService;
    private final EventDispatcher eventDispatcher;
    private final DartsEventMapper dartsEventMapper;
    private final EventMappingService eventMappingService;
    private final EventHandlerEnumerator eventHandlers;
    private final EventSearchService eventSearchService;
    private final EventService eventService;
    private final DataAnonymisationService dataAnonymisationService;
    private final UserIdentity userIdentity;
    private final AdminSearchRequestValidator adminSearchRequestValidator;
    private final MagistratesAudioLinkingJobOption1 magistratesAudioLinkingJobOption1;
    private final MagistratesAudioLinkingJobOption2 magistratesAudioLinkingJobOption2;
    private final MagistratesAudioLinkingJobOption3 magistratesAudioLinkingJobOption3;

    @RequestMapping(method = RequestMethod.POST, value = "/events/temporary-mags-audio-linking-option1")
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN})
    public ResponseEntity<Void> runTemporaryMagistratesAudioLinkingOption1(
        @Parameter(name = DATE_QUERY_PARAMETER_NAME, description = "UTC date to process", in = ParameterIn.QUERY)
        @Valid @RequestParam(name = DATE_QUERY_PARAMETER_NAME) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        LocalDate date,
        @Parameter(name = CASE_TYPE_QUERY_PARAMETER_NAME,
            description = "Case type to process: CROWN, MAGS, or BOTH", in = ParameterIn.QUERY)
        @Valid @RequestParam(name = CASE_TYPE_QUERY_PARAMETER_NAME) String caseType
    ) {
        validateTemporaryAudioLinkingCaseType(caseType);
        log.info("entering runTemporaryMagistratesAudioLinkingOption1");
        magistratesAudioLinkingJobOption1.runNightly(date, caseType);
        log.info("returning from runTemporaryMagistratesAudioLinkingOption1");
        return ResponseEntity.noContent().build();
    }

    @RequestMapping(method = RequestMethod.POST, value = "/events/temporary-mags-audio-linking-option2")
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN})
    public ResponseEntity<Void> runTemporaryMagistratesAudioLinkingOption2(
        @Parameter(name = DATE_QUERY_PARAMETER_NAME, description = "UTC date to process", in = ParameterIn.QUERY)
        @Valid @RequestParam(name = DATE_QUERY_PARAMETER_NAME) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        LocalDate date,
        @Parameter(name = CASE_TYPE_QUERY_PARAMETER_NAME,
            description = "Case type to process: CROWN, MAGS, or BOTH", in = ParameterIn.QUERY)
        @Valid @RequestParam(name = CASE_TYPE_QUERY_PARAMETER_NAME) String caseType
    ) {
        validateTemporaryAudioLinkingCaseType(caseType);
        log.info("entering runTemporaryMagistratesAudioLinkingOption2");
        magistratesAudioLinkingJobOption2.runNightly(date, caseType);
        log.info("returning from runTemporaryMagistratesAudioLinkingOption2");
        return ResponseEntity.noContent().build();
    }

    @RequestMapping(method = RequestMethod.POST, value = "/events/temporary-mags-audio-linking-option3")
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN})
    public ResponseEntity<Void> runTemporaryMagistratesAudioLinkingOption3(
        @Parameter(name = DATE_QUERY_PARAMETER_NAME, description = "UTC date to process", in = ParameterIn.QUERY)
        @Valid @RequestParam(name = DATE_QUERY_PARAMETER_NAME) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        LocalDate date,
        @Parameter(name = CASE_TYPE_QUERY_PARAMETER_NAME,
            description = "Case type to process: CROWN, MAGS, or BOTH", in = ParameterIn.QUERY)
        @Valid @RequestParam(name = CASE_TYPE_QUERY_PARAMETER_NAME) String caseType
    ) {
        validateTemporaryAudioLinkingCaseType(caseType);
        log.info("entering runTemporaryMagistratesAudioLinkingOption3");
        magistratesAudioLinkingJobOption3.runNightly(date, caseType);
        log.info("returning from runTemporaryMagistratesAudioLinkingOption3");
        return ResponseEntity.noContent().build();
    }

    private void validateTemporaryAudioLinkingCaseType(String caseType) {
        if (!"CROWN".equals(caseType) && !"MAGS".equals(caseType) && !"BOTH".equals(caseType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "caseType must be one of CROWN, MAGS, or BOTH");
        }
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(bodyAuthorisation = true, contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {XHIBIT, CPP})
    public ResponseEntity<EventsResponse> eventsPost(
        @Parameter(name = "DartsEvent") @Valid @RequestBody DartsEvent dartsEvent
    ) {
        DataUtil.preProcess(dartsEvent);
        eventDispatcher.receive(dartsEvent);

        var addDocumentResponse = new EventsResponse();

        var status = HttpStatus.CREATED;
        addDocumentResponse.setCode(String.valueOf(status.value()));
        addDocumentResponse.setMessage(status.name());

        return new ResponseEntity<>(addDocumentResponse, status);
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {MID_TIER})
    public ResponseEntity<EventsResponse> courtlogsPost(CourtLogsPostRequestBody courtLogsPostRequestBody) {
        DartsEvent dartsEvent = dartsEventMapper.toDartsEvent(courtLogsPostRequestBody);

        return eventsPost(dartsEvent);
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {XHIBIT, CPP})
    public ResponseEntity<List<CourtLog>> courtlogsGet(
        @Parameter(name = "courthouse", description = "", in = ParameterIn.QUERY) @Valid @RequestParam(value = "courthouse", required = true) String courthouse,
        @Parameter(name = "case_number", description = "", in = ParameterIn.QUERY) @Valid @RequestParam(value = "case_number", required = true)
        String caseNumber,
        @Parameter(name = "start_date_time", description = "", in = ParameterIn.QUERY) @Valid @RequestParam(value = "start_date_time", required = true)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime startDateTime,
        @Parameter(name = "end_date_time", description = "", in = ParameterIn.QUERY) @Valid @RequestParam(value = "end_date_time", required = true)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime endDateTime
    ) {

        List<CourtLog> courtLogs = courtLogsService.getCourtLogs(courthouse, caseNumber, startDateTime, endDateTime);

        return new ResponseEntity<>(courtLogs, HttpStatus.OK);
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN})
    public ResponseEntity<EventMapping> adminPostEventMapping(EventMapping eventMapping, Boolean isRevision) {

        return new ResponseEntity<>(eventMappingService.postEventMapping(eventMapping, isRevision), HttpStatus.CREATED);
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN})
    public ResponseEntity<List<String>> adminGetEventHandlers() {
        return new ResponseEntity<>(eventHandlers.obtainHandlers(), HttpStatus.OK);
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN, SUPER_USER})
    public ResponseEntity<List<EventMapping>> adminGetEventMappings() {

        List<EventMapping> eventMappings = eventMappingService.getEventMappings();

        return new ResponseEntity<>(eventMappings, HttpStatus.OK);
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN, SUPER_USER})
    public ResponseEntity<EventMapping> adminGetEventMappingById(Integer eventHandlerId) {

        EventMapping eventMapping = eventMappingService.getEventMappingById(eventHandlerId);

        return new ResponseEntity<>(eventMapping, HttpStatus.OK);
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN})
    public ResponseEntity<Void> adminDeleteEventMappings(Integer eventHandlerId) {
        eventMappingService.deleteEventMapping(eventHandlerId);

        return new ResponseEntity<>(HttpStatus.OK);
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN, SUPER_USER})
    public ResponseEntity<List<AdminSearchEventResponseResult>> adminSearchEvents(AdminEventSearch adminEventSearch) {
        adminSearchRequestValidator.validate(PostAdminSearchRequest.builder()
                                                 .caseNumber(adminEventSearch.getCaseNumber())
                                                 .courthouseIds(adminEventSearch.getCourthouseIds())
                                                 .hearingStartAt(adminEventSearch.getHearingStartAt())
                                                 .hearingEndAt(adminEventSearch.getHearingEndAt())
                                                 .build());
        var adminSearchEventResponse = eventSearchService.searchForEvents(adminEventSearch);
        return new ResponseEntity<>(adminSearchEventResponse, HttpStatus.OK);
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN, SUPER_USER})
    public ResponseEntity<AdminGetEventById200Response> adminGetEventById(Long eventId) {
        return new ResponseEntity<>(eventService.adminGetEventById(eventId), HttpStatus.OK);
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN})
    public ResponseEntity<AdminGetVersionsByEventIdResponseResult> adminGetVersionsByEventId(Long eventId) {
        return new ResponseEntity<>(eventService.adminGetVersionsByEventId(eventId), HttpStatus.OK);
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID,
        globalAccessSecurityRoles = {SUPER_ADMIN})
    public ResponseEntity<Void> adminObfuscateEveByIds(AdminObfuscateEveByIdsRequest adminObfuscateEveByIdsRequest) {
        this.dataAnonymisationService.anonymiseEventByIds(userIdentity.getUserAccount(), adminObfuscateEveByIdsRequest.getEveIds(), true);
        return ResponseEntity.ok().build();
    }

    @Override
    @SecurityRequirement(name = SECURITY_SCHEMES_BEARER_AUTH)
    @Authorisation(contextId = ANY_ENTITY_ID, globalAccessSecurityRoles = {SUPER_ADMIN})
    public ResponseEntity<Void> patchAdminEventById(Long eventId, PatchAdminEventByIdRequest patchAdminEventByIdRequest) {
        eventService.patchEventById(eventId, patchAdminEventByIdRequest);
        return ResponseEntity.ok().build();
    }
}
