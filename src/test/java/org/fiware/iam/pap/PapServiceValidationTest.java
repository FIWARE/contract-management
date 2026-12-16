package org.fiware.iam.pap;

import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import org.fiware.iam.cm.model.GenericJsonInputVO;
import org.fiware.iam.cm.model.MappingsVO;
import org.fiware.iam.cm.model.PolicyValidationVO;
import org.fiware.iam.cm.model.RemoteContractManagementVO;
import org.fiware.iam.cm.model.TestRequestHeadersVO;
import org.fiware.iam.cm.model.TestRequestVO;
import org.fiware.iam.cm.model.ValidationRequestVO;
import org.fiware.iam.cm.model.ValidationResponseVO;
import org.fiware.iam.domain.ContractManagement;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.PapOperationException;
import org.fiware.iam.management.RemoteContractManagementClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.contains;
import static org.mockito.Matchers.eq;
import static org.mockito.Matchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

@SuppressWarnings({"unchecked", "rawtypes"})
class PapServiceValidationTest {

	private static final ContractManagement REMOTE = new ContractManagement(false, "https://cm.other.org", "did:web:me.org", Set.of("templates"));

	private PapValidationAdapter pap;
	private RemoteContractManagementClient contractManagement;
	private PapService service;
	private PolicyValidationVO validation;

	@BeforeEach
	void setUp() {
		pap = mock(PapValidationAdapter.class);
		contractManagement = mock(RemoteContractManagementClient.class);
		service = new PapService(Optional.empty(), Optional.of(pap), Optional.of(contractManagement), new PapMapperImpl());
		validation = new PolicyValidationVO().policy(Map.of("odrl:uid", "policy-1"))
				.testRequest(new TestRequestVO().method(TestRequestVO.Method.GET).host("example.org").path("/ngsi-ld/v1/entities")
						.protocol(TestRequestVO.Protocol.HTTPS).headers(new TestRequestHeadersVO().authorization("Bearer token")));
	}

	private ValidationRequestVO request(RemoteContractManagementVO remote) {
		return new ValidationRequestVO().validation(validation).contractManagement(remote);
	}

	private static RemoteContractManagementVO remote() {
		return new RemoteContractManagementVO().address("https://cm.other.org").clientId("did:web:me.org").scope(new LinkedHashSet<>(List.of("templates")));
	}

	@Test
	void withoutARemoteThePolicyIsValidatedAtTheLocalPapWithTheMappedRequest() {
		org.fiware.iam.odrl.pap.model.ValidationResponseVO answer = new org.fiware.iam.odrl.pap.model.ValidationResponseVO();
		answer.setAllow(false);
		answer.setExplanation(List.of("no permission matched"));
		when(pap.validatePolicy(any(org.fiware.iam.odrl.pap.model.ValidationRequestVO.class))).thenReturn(Mono.just(HttpResponse.ok(answer)));

		HttpResponse<ValidationResponseVO> response = service.validatePolicy(request(null)).block();

		// not allowed is an answer, not an error
		assertEquals(HttpStatus.OK, response.getStatus());
		assertEquals(false, response.body().getAllow());
		assertEquals(List.of("no permission matched"), response.body().getExplanation());
		ArgumentCaptor<org.fiware.iam.odrl.pap.model.ValidationRequestVO> sent = ArgumentCaptor.forClass(org.fiware.iam.odrl.pap.model.ValidationRequestVO.class);
		verify(pap).validatePolicy(sent.capture());
		assertEquals(Map.of("odrl:uid", "policy-1"), sent.getValue().getPolicy());
		assertEquals(org.fiware.iam.odrl.pap.model.TestRequestVO.Method.GET, sent.getValue().getTestRequest().getMethod());
		assertEquals("/ngsi-ld/v1/entities", sent.getValue().getTestRequest().getPath());
		assertEquals("Bearer token", sent.getValue().getTestRequest().getHeaders().getAuthorization());
		verifyZeroInteractions(contractManagement);
	}

	@Test
	void aJsonInputIsMappedAsWell() {
		validation.testRequest(null).jsonInput(new GenericJsonInputVO().payload(Map.of("a", 1)).subject(Map.of("role", "admin")));
		when(pap.validatePolicy(any(org.fiware.iam.odrl.pap.model.ValidationRequestVO.class)))
				.thenReturn(Mono.just(HttpResponse.ok(new org.fiware.iam.odrl.pap.model.ValidationResponseVO())));

		service.validatePolicy(request(null)).block();

		ArgumentCaptor<org.fiware.iam.odrl.pap.model.ValidationRequestVO> sent = ArgumentCaptor.forClass(org.fiware.iam.odrl.pap.model.ValidationRequestVO.class);
		verify(pap).validatePolicy(sent.capture());
		assertEquals(Map.of("a", 1), sent.getValue().getJsonInput().getPayload());
		assertEquals(Map.of("role", "admin"), sent.getValue().getJsonInput().getSubject());
	}

	@Test
	void aRemoteMakesTheSameValidationGoToThatContractManagementWithoutTheRemote() {
		ValidationResponseVO answer = new ValidationResponseVO().allow(true);
		when(contractManagement.forward(any(ContractManagement.class), any(HttpMethod.class), anyString(), any(), any(Argument.class), anyString()))
				.thenReturn(Mono.just(HttpResponse.ok(answer)));

		HttpResponse<ValidationResponseVO> response = service.validatePolicy(request(remote())).block();

		assertEquals(true, response.body().getAllow());
		// what is sent is the same request without the remote, so the remote validates at its own PAP
		verify(contractManagement).forward(eq(REMOTE), eq(HttpMethod.POST), eq("/pap/validate"), eq(new ValidationRequestVO().validation(validation)),
				any(Argument.class), contains("validate a policy"));
		verifyZeroInteractions(pap);
	}

	@Test
	void theMappingsComeFromTheLocalPapWithoutRemote() {
		org.fiware.iam.odrl.pap.model.MappingsVO mappings = new org.fiware.iam.odrl.pap.model.MappingsVO();
		org.fiware.iam.odrl.pap.model.MappingVO read = new org.fiware.iam.odrl.pap.model.MappingVO();
		read.setName("odrl:read");
		read.setParameterCount(0);
		mappings.setActions(List.of(read));
		when(pap.getMappings()).thenReturn(Mono.just(HttpResponse.ok(mappings)));

		HttpResponse<MappingsVO> response = service.getMappings(null, "", List.of()).block();

		assertEquals("odrl:read", response.body().getActions().get(0).getName());
		verifyZeroInteractions(contractManagement);
	}

	@Test
	void theMappingsOfARemoteAreAskedWithTheQueryRemote() {
		when(contractManagement.forward(any(ContractManagement.class), any(HttpMethod.class), anyString(), any(), any(Argument.class), anyString()))
				.thenReturn(Mono.just(HttpResponse.ok(new MappingsVO())));

		service.getMappings("https://cm.other.org", "did:web:me.org", List.of("templates")).block();

		verify(contractManagement).forward(eq(REMOTE), eq(HttpMethod.GET), eq("/pap/mappings"), isNull(), any(Argument.class), contains("get the mappings"));
		verifyZeroInteractions(pap);
	}

	@Test
	void anInvalidRequestIsABadRequestAndNothingIsSent() {
		assertThrows(IllegalArgumentException.class, () -> service.validatePolicy(null).block());
		assertThrows(IllegalArgumentException.class, () -> service.validatePolicy(new ValidationRequestVO()).block());
		assertThrows(IllegalArgumentException.class, () -> service.validatePolicy(request(null).validation(new PolicyValidationVO())).block());
		assertThrows(IllegalArgumentException.class, () -> service.validatePolicy(request(null).validation(new PolicyValidationVO().policy(Map.of()))).block());
		IllegalArgumentException both = assertThrows(IllegalArgumentException.class,
				() -> service.validatePolicy(request(null).validation(validation.jsonInput(new GenericJsonInputVO().payload(Map.of())))).block());
		assertTrue(both.getMessage().startsWith("[pap_request_invalid]"), both.getMessage());
		assertTrue(both.getMessage().contains("only one of them"), both.getMessage());
		verifyZeroInteractions(pap, contractManagement);
	}

	@Test
	void anIncompleteRemoteIsABadRequest() {
		IllegalArgumentException body = assertThrows(IllegalArgumentException.class,
				() -> service.validatePolicy(request(remote().clientId(null))).block());
		IllegalArgumentException query = assertThrows(IllegalArgumentException.class,
				() -> service.getMappings("https://cm.other.org", null, null).block());

		assertTrue(body.getMessage().contains("missing: clientId"), body.getMessage());
		assertTrue(query.getMessage().contains("missing: clientId, scope"), query.getMessage());
		verifyZeroInteractions(pap, contractManagement);
	}

	@Test
	void aDisabledPapOrCentralMarketplaceIsNotImplemented() {
		PapService withoutPap = new PapService(Optional.empty(), Optional.empty(), Optional.of(contractManagement), new PapMapperImpl());
		PapService withoutRemotes = new PapService(Optional.empty(), Optional.of(pap), Optional.empty(), new PapMapperImpl());

		PapOperationException local = assertThrows(PapOperationException.class, () -> withoutPap.validatePolicy(request(null)).block());
		PapOperationException remote = assertThrows(PapOperationException.class, () -> withoutRemotes.validatePolicy(request(remote())).block());

		assertEquals(HttpStatus.NOT_IMPLEMENTED, local.getStatus());
		assertEquals(HttpStatus.NOT_IMPLEMENTED, remote.getStatus());
		assertEquals(FailureReason.PAP_OPERATION_UNAVAILABLE, remote.getReason());
	}

	@Test
	void theFailureOfADownstreamIsNotChangedByTheService() {
		PapOperationException failure = new PapOperationException(FailureReason.PAP_REJECTED_REQUEST, HttpStatus.BAD_REQUEST, "rejected");
		when(pap.validatePolicy(any(org.fiware.iam.odrl.pap.model.ValidationRequestVO.class))).thenReturn(Mono.error(failure));

		assertEquals(failure, assertThrows(PapOperationException.class, () -> service.validatePolicy(request(null)).block()));
	}
}
