package org.fiware.iam.pap;

import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import org.fiware.iam.cm.model.RemoteContractManagementVO;
import org.fiware.iam.cm.model.TemplateCreateVO;
import org.fiware.iam.cm.model.TemplateDeleteRequestVO;
import org.fiware.iam.cm.model.TemplatePlaceholderVO;
import org.fiware.iam.cm.model.TemplateRequestVO;
import org.fiware.iam.cm.model.TemplateVO;
import org.fiware.iam.domain.ContractManagement;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.PapOperationException;
import org.fiware.iam.management.RemoteContractManagementClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyInt;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.contains;
import static org.mockito.Matchers.eq;
import static org.mockito.Matchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

@SuppressWarnings({"unchecked", "rawtypes"})
class PapServiceTemplatesTest {

	private static final ContractManagement REMOTE = new ContractManagement(false, "https://cm.other.org", "did:web:me.org", Set.of("templates"));

	private PapTemplateAdapter pap;
	private RemoteContractManagementClient contractManagement;
	private PapService service;
	private TemplateCreateVO template;

	@BeforeEach
	void setUp() {
		pap = mock(PapTemplateAdapter.class);
		contractManagement = mock(RemoteContractManagementClient.class);
		service = new PapService(Optional.of(pap), Optional.empty(), Optional.of(contractManagement), new PapMapperImpl());
		template = new TemplateCreateVO().name("template").odrl(Map.of("odrl:uid", "{{ID}}"))
				.placeholders(List.of(new TemplatePlaceholderVO().key("ID").name("Id").type(TemplatePlaceholderVO.Type.STRING)));
	}

	private TemplateRequestVO request(RemoteContractManagementVO remote) {
		return new TemplateRequestVO().template(template).contractManagement(remote);
	}

	private static RemoteContractManagementVO remote() {
		return new RemoteContractManagementVO().address("https://cm.other.org").clientId("did:web:me.org").scope(new LinkedHashSet<>(List.of("templates")));
	}

	private static org.fiware.iam.odrl.pap.model.TemplateVO papTemplate(String id) {
		org.fiware.iam.odrl.pap.model.TemplateVO template = new org.fiware.iam.odrl.pap.model.TemplateVO();
		template.setId(id);
		template.setName("template");
		template.setOdrl(Map.of("odrl:uid", "{{ID}}"));
		return template;
	}

	// local

	@Test
	void withoutARemoteTheTemplateIsCreatedAtTheLocalPapWithItsOwnId() {
		when(pap.createTemplate(isNull(String.class), any(org.fiware.iam.odrl.pap.model.TemplateCreateVO.class)))
				.thenReturn(Mono.just(HttpResponse.<org.fiware.iam.odrl.pap.model.TemplateVO>status(HttpStatus.CREATED).body(papTemplate("pap-id"))));

		HttpResponse<TemplateVO> response = service.createTemplate(null, request(null)).block();

		assertEquals(HttpStatus.CREATED, response.getStatus());
		assertEquals("pap-id", response.body().getId());
		ArgumentCaptor<org.fiware.iam.odrl.pap.model.TemplateCreateVO> sent = ArgumentCaptor.forClass(org.fiware.iam.odrl.pap.model.TemplateCreateVO.class);
		verify(pap).createTemplate(isNull(String.class), sent.capture());
		assertEquals("template", sent.getValue().getName());
		assertEquals(Map.of("odrl:uid", "{{ID}}"), sent.getValue().getOdrl());
		assertEquals("ID", sent.getValue().getPlaceholders().get(0).getKey());
		assertEquals(org.fiware.iam.odrl.pap.model.TemplatePlaceholderVO.Type.STRING, sent.getValue().getPlaceholders().get(0).getType());
		verifyZeroInteractions(contractManagement);
	}

	@Test
	void aServiceTemplateIsCreatedAtTheServiceOfThePap() {
		when(pap.createTemplate(eq("service-1"), any(org.fiware.iam.odrl.pap.model.TemplateCreateVO.class)))
				.thenReturn(Mono.just(HttpResponse.<org.fiware.iam.odrl.pap.model.TemplateVO>status(HttpStatus.CREATED).body(papTemplate("pap-id"))));

		assertEquals("pap-id", service.createTemplate("service-1", request(null)).block().body().getId());
	}

	@Test
	void withoutARemoteTheListIsReadFromTheLocalPapWithItsPage() {
		when(pap.getTemplates(isNull(String.class), eq(2), eq(10)))
				.thenReturn(Mono.just(HttpResponse.ok(List.of(papTemplate("a"), papTemplate("b")))));

		HttpResponse<List<TemplateVO>> response = service.getTemplates(null, 2, 10, null, null, null).block();

		assertEquals(List.of("a", "b"), response.body().stream().map(TemplateVO::getId).toList());
	}

	@Test
	void emptyQueryParametersMeanLocal() {
		when(pap.getTemplate(isNull(String.class), eq("t"))).thenReturn(Mono.just(HttpResponse.ok(papTemplate("t"))));

		assertEquals("t", service.getTemplate(null, "t", "", " ", List.of()).block().body().getId());
		verifyZeroInteractions(contractManagement);
	}

	@Test
	void withoutARemoteTheTemplateIsUpdatedAndDeletedAtTheLocalPap() {
		when(pap.updateTemplate(eq("service-1"), eq("t"), any(org.fiware.iam.odrl.pap.model.TemplateCreateVO.class)))
				.thenReturn(Mono.just(HttpResponse.ok(papTemplate("t"))));
		when(pap.deleteTemplate(eq("service-1"), eq("t"))).thenReturn(Mono.just(HttpResponse.<Object>noContent()));

		assertEquals("t", service.updateTemplate("service-1", "t", request(null)).block().body().getId());
		assertEquals(HttpStatus.NO_CONTENT, service.deleteTemplate("service-1", "t", null).block().getStatus());
		verifyZeroInteractions(contractManagement);
	}

	// remote

	@Test
	void aRemoteMakesTheSameOperationGoToThatContractManagementWithoutTheRemoteInformation() {
		TemplateVO created = new TemplateVO().id("remote-id");
		when(contractManagement.forward(any(ContractManagement.class), any(HttpMethod.class), anyString(), any(), any(Argument.class), anyString()))
				.thenReturn(Mono.just(HttpResponse.<TemplateVO>status(HttpStatus.CREATED).body(created)));

		HttpResponse<TemplateVO> response = service.createTemplate(null, request(remote())).block();

		// the id is the one of the remote pap
		assertEquals("remote-id", response.body().getId());
		assertEquals(HttpStatus.CREATED, response.getStatus());
		// what is sent is the same request without the remote, so the remote executes it at its own PAP
		verify(contractManagement).forward(eq(REMOTE), eq(HttpMethod.POST), eq("/pap/template"), eq(new TemplateRequestVO().template(template)), any(Argument.class), contains("create a template"));
		verifyZeroInteractions(pap);
	}

	@Test
	void theIdsAreEncodedInThePathOfTheRemote() {
		when(contractManagement.forward(any(ContractManagement.class), any(HttpMethod.class), anyString(), any(), any(Argument.class), anyString()))
				.thenReturn(Mono.just(HttpResponse.ok(new TemplateVO().id("t"))));

		service.updateTemplate("my service", "a/b?c", request(remote())).block();

		verify(contractManagement).forward(eq(REMOTE), eq(HttpMethod.PUT), eq("/pap/service/my%20service/template/a%2Fb%3Fc"), eq(new TemplateRequestVO().template(template)),
				any(Argument.class), anyString());
	}

	@Test
	void theQueryParametersSelectTheRemoteAndThePageIsPassedOn() {
		when(contractManagement.forward(any(ContractManagement.class), any(HttpMethod.class), anyString(), any(), any(Argument.class), anyString()))
				.thenReturn(Mono.just(HttpResponse.ok(List.of(new TemplateVO().id("t")))));

		HttpResponse<List<TemplateVO>> response = service.getTemplates(null, 2, 10, "https://cm.other.org", "did:web:me.org", List.of("templates")).block();

		assertEquals("t", response.body().get(0).getId());
		verify(contractManagement).forward(eq(REMOTE), eq(HttpMethod.GET), eq("/pap/template?page=2&pageSize=10"), isNull(), any(Argument.class), anyString());
		verifyZeroInteractions(pap);
	}

	@Test
	void aDeleteWithARemoteBodyIsSentToTheRemoteWithoutBody() {
		when(contractManagement.forward(any(ContractManagement.class), any(HttpMethod.class), anyString(), any(), any(Argument.class), anyString()))
				.thenReturn(Mono.just(HttpResponse.status(HttpStatus.NO_CONTENT)));

		HttpResponse<Object> response = service.deleteTemplate("service-1", "t", new TemplateDeleteRequestVO().contractManagement(remote())).block();

		assertEquals(HttpStatus.NO_CONTENT, response.getStatus());
		verify(contractManagement).forward(eq(REMOTE), eq(HttpMethod.DELETE), eq("/pap/service/service-1/template/t"), isNull(), any(Argument.class), anyString());
		verifyZeroInteractions(pap);
	}

	// errors

	static Stream<Arguments> invalidRemotes() {
		RemoteContractManagementVO valid = remote();
		return Stream.of(
				Arguments.of("no address", remote().address(null), "missing: address"),
				Arguments.of("blank address", remote().address(" "), "missing: address"),
				Arguments.of("no client id", remote().clientId(null), "missing: clientId"),
				Arguments.of("no scope", remote().scope(new LinkedHashSet<>()), "missing: scope"),
				Arguments.of("nothing", new RemoteContractManagementVO(), "missing: address, clientId, scope"),
				Arguments.of("a blank scope", remote().scope(new LinkedHashSet<>(List.of("templates", " "))), "blank entry"),
				Arguments.of("a file address", remote().address("file:///etc/passwd"), "http(s) URL"),
				Arguments.of("an address without a host", remote().address("https:///path"), "http(s) URL"),
				Arguments.of("an address that is no url", remote().address("not a url"), "not a valid URL"),
				Arguments.of("credentials in the address", remote().address("https://user:secret@cm.other.org"), "must not contain credentials"),
				Arguments.of("a query in the address", remote().address("https://cm.other.org?x=1"), "must not contain credentials, a query"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidRemotes")
	void anInvalidRemoteInTheBodyIsABadRequestAndNothingIsSent(String name, RemoteContractManagementVO remote, String expectedMessage) {
		IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> service.createTemplate(null, request(remote)).block());

		assertTrue(exception.getMessage().startsWith("[pap_request_invalid]"), exception.getMessage());
		assertTrue(exception.getMessage().contains(expectedMessage), exception.getMessage());
		// a secret of the address must not end up in the answer or the log
		assertTrue(!exception.getMessage().contains("secret"), exception.getMessage());
		verifyZeroInteractions(pap, contractManagement);
	}

	@Test
	void aPartlyGivenRemoteInTheQueryIsABadRequestNamingWhatIsMissing() {
		IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
				() -> service.getTemplate(null, "t", "https://cm.other.org", null, null).block());

		assertTrue(exception.getMessage().contains("missing: clientId, scope"), exception.getMessage());
		assertTrue(exception.getMessage().contains("cmAddress"), exception.getMessage());
		verifyZeroInteractions(pap, contractManagement);
	}

	@Test
	void anAddressWithTrailingBlanksIsStripped() {
		when(contractManagement.forward(any(ContractManagement.class), any(HttpMethod.class), anyString(), any(), any(Argument.class), anyString()))
				.thenReturn(Mono.just(HttpResponse.ok(new TemplateVO().id("t"))));

		service.getTemplate(null, "t", " https://cm.other.org ", " did:web:me.org ", List.of(" templates ")).block();

		verify(contractManagement).forward(eq(REMOTE), any(HttpMethod.class), anyString(), any(), any(Argument.class), anyString());
	}

	@Test
	void aRequestWithoutTemplateIsABadRequest() {
		assertThrows(IllegalArgumentException.class, () -> service.createTemplate(null, null).block());
		assertThrows(IllegalArgumentException.class, () -> service.createTemplate(null, new TemplateRequestVO()).block());
		assertThrows(IllegalArgumentException.class, () -> service.updateTemplate(null, "t", new TemplateRequestVO()).block());
		verifyZeroInteractions(pap, contractManagement);
	}

	@Test
	void blankIdsAreABadRequest() {
		assertThrows(IllegalArgumentException.class, () -> service.getTemplate(null, " ", null, null, null).block());
		assertThrows(IllegalArgumentException.class, () -> service.deleteTemplate(null, "", null).block());
		assertThrows(IllegalArgumentException.class, () -> service.getTemplate(" ", "t", null, null, null).block());
		assertThrows(IllegalArgumentException.class, () -> service.createTemplate(" ", request(null)).block());
		verifyZeroInteractions(pap, contractManagement);
	}

	@Test
	void aNegativePageOrAnEmptyPageSizeIsABadRequest() {
		IllegalArgumentException negativePage = assertThrows(IllegalArgumentException.class, () -> service.getTemplates(null, -1, 10, null, null, null).block());
		IllegalArgumentException emptyPage = assertThrows(IllegalArgumentException.class, () -> service.getTemplates(null, 0, 0, null, null, null).block());

		assertTrue(negativePage.getMessage().contains("page has to be 0 or greater"), negativePage.getMessage());
		assertTrue(emptyPage.getMessage().contains("pageSize has to be 1 or greater"), emptyPage.getMessage());
		verifyZeroInteractions(pap, contractManagement);
	}

	@Test
	void noPageGivenLeavesTheDefaultsToTheDownstream() {
		when(pap.getTemplates(isNull(String.class), isNull(Integer.class), isNull(Integer.class))).thenReturn(Mono.just(HttpResponse.ok(List.of())));

		assertEquals(List.of(), service.getTemplates(null, null, null, null, null, null).block().body());
	}

	@Test
	void aDisabledPapIsNotImplementedForLocalOperationsButRemoteOnesStillWork() {
		PapService withoutPap = new PapService(Optional.empty(), Optional.empty(), Optional.of(contractManagement), new PapMapperImpl());
		when(contractManagement.forward(any(ContractManagement.class), any(HttpMethod.class), anyString(), any(), any(Argument.class), anyString()))
				.thenReturn(Mono.just(HttpResponse.ok(new TemplateVO().id("t"))));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> withoutPap.getTemplate(null, "t", null, null, null).block());

		assertEquals(HttpStatus.NOT_IMPLEMENTED, exception.getStatus());
		assertEquals(FailureReason.PAP_OPERATION_UNAVAILABLE, exception.getReason());
		assertEquals("t", withoutPap.getTemplate(null, "t", "https://cm.other.org", "did:web:me.org", List.of("templates")).block().body().getId());
	}

	@Test
	void aDisabledCentralMarketplaceIsNotImplementedForRemoteOperationsButLocalOnesStillWork() {
		PapService withoutRemotes = new PapService(Optional.of(pap), Optional.empty(), Optional.empty(), new PapMapperImpl());
		when(pap.getTemplate(isNull(String.class), eq("t"))).thenReturn(Mono.just(HttpResponse.ok(papTemplate("t"))));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> withoutRemotes.createTemplate(null, request(remote())).block());

		assertEquals(HttpStatus.NOT_IMPLEMENTED, exception.getStatus());
		assertEquals(FailureReason.PAP_OPERATION_UNAVAILABLE, exception.getReason());
		assertEquals("t", withoutRemotes.getTemplate(null, "t", null, null, null).block().body().getId());
	}

	@Test
	void theFailureOfADownstreamIsNotChangedByTheService() {
		PapOperationException failure = new PapOperationException(FailureReason.PAP_REJECTED_REQUEST, HttpStatus.BAD_REQUEST, "rejected");
		when(pap.updateTemplate(isNull(String.class), eq("t"), any(org.fiware.iam.odrl.pap.model.TemplateCreateVO.class))).thenReturn(Mono.error(failure));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> service.updateTemplate(null, "t", request(null)).block());

		assertEquals(failure, exception);
		assertNull(exception.getCause());
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("relativeSegments")
	void aServiceOrTemplateIdThatIsARelativePathSegmentIsABadRequestAndNothingIsSent(String id) {
		for (Mono<?> call : List.of(
				service.createTemplate(id, request(remote())),
				service.getTemplate(null, id, null, null, null),
				service.getTemplate(id, "t", null, null, null),
				service.getTemplates(id, 0, 25, null, null, null),
				service.updateTemplate("s", id, request(remote())),
				service.deleteTemplate(id, "t", null))) {
			IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, call::block);

			assertTrue(exception.getMessage().startsWith("[pap_request_invalid]"), exception.getMessage());
			assertTrue(exception.getMessage().contains("relative path segment"), exception.getMessage());
		}
		verifyZeroInteractions(pap, contractManagement);
	}

	static Stream<Arguments> relativeSegments() {
		return Stream.of(Arguments.of(".."), Arguments.of("."), Arguments.of(" .. "));
	}
}
