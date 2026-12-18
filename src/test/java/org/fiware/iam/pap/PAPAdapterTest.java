package org.fiware.iam.pap;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import org.fiware.iam.domain.ServicePolicy;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.PapException;
import org.fiware.iam.odrl.pap.api.PolicyApiClient;
import org.fiware.iam.odrl.pap.api.ServiceApiClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

public class PAPAdapterTest {

	private static final String CUSTOMER = "did:web:consumer";
	private static final String ORDER_ID = "order-1";
	private static final String SERVICE_ID = "the-service";
	private static final String POLICY_UID = "urn:policy";
	private static final String FULL_UID = POLICY_UID + "-" + ORDER_ID;
	private static final String UID_KEY = "odrl:uid";
	private static final String PERMISSION_KEY = "odrl:permission";
	private static final String ASSIGNEE_KEY = "odrl:assignee";

	private PolicyApiClient papClient;
	private ServiceApiClient serviceClient;
	private PAPAdapter papAdapter;

	/**
	 * How the declarative client signals a non-2xx answer: as a response, or (the default) as an exception.
	 */
	enum Reply {
		RESPONSE, EXCEPTION;

		<T> Mono<HttpResponse<T>> with(HttpStatus status) {
			MutableHttpResponse<T> response = HttpResponse.status(status);
			if (this == RESPONSE || status.getCode() < HttpStatus.BAD_REQUEST.getCode()) {
				return Mono.just(response);
			}
			return Mono.error(new HttpClientResponseException("The PAP answered " + status.getCode(), response));
		}
	}

	@BeforeEach
	public void setUp() {
		papClient = mock(PolicyApiClient.class);
		serviceClient = mock(ServiceApiClient.class);
		papAdapter = new PAPAdapter(papClient, serviceClient);
	}

	private static Map<String, Object> policy() {
		return new HashMap<>(Map.of(UID_KEY, POLICY_UID, PERMISSION_KEY, new HashMap<>(Map.of("odrl:action", "odrl:use"))));
	}

	private static Stream<Arguments> serviceIds() {
		return Stream.of(Arguments.of((String) null), Arguments.of(SERVICE_ID));
	}

	@ParameterizedTest
	@MethodSource("serviceIds")
	public void aPolicyWithoutUidIsAnInvalidArgumentAndNotSentToThePap(String serviceId) {
		Map<String, Object> policy = new HashMap<>(Map.of(PERMISSION_KEY, new HashMap<>()));

		// invalid input of whoever provided the policy - answered with 400, not as a failure of the PAP
		IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
				() -> papAdapter.createPolicy(CUSTOMER, ORDER_ID, new ServicePolicy(serviceId, policy)).block());

		assertTrue(exception.getMessage().startsWith("[policy_missing_uid] The policy has no string odrl:uid"), exception.getMessage());
		verifyZeroInteractions(papClient, serviceClient);
	}

	@ParameterizedTest
	@MethodSource("serviceIds")
	public void aPolicyIsCreatedAtItsPathWithTheOrderUidAndTheAssignee(String serviceId) {
		when(papClient.createPolicy(any())).thenReturn(Reply.RESPONSE.with(HttpStatus.OK));
		when(serviceClient.getService(SERVICE_ID)).thenReturn(Reply.RESPONSE.with(HttpStatus.OK));
		when(serviceClient.createServicePolicy(anyString(), any())).thenReturn(Reply.RESPONSE.with(HttpStatus.OK));

		assertTrue(papAdapter.createPolicy(CUSTOMER, ORDER_ID, new ServicePolicy(serviceId, policy())).block());

		@SuppressWarnings("unchecked")
		ArgumentCaptor<Map<String, Object>> sent = ArgumentCaptor.forClass((Class<Map<String, Object>>) (Class<?>) Map.class);
		if (serviceId == null) {
			verify(papClient).createPolicy(sent.capture());
			verifyZeroInteractions(serviceClient);
		} else {
			verify(serviceClient).createServicePolicy(eq(serviceId), sent.capture());
			verifyZeroInteractions(papClient);
		}
		assertEquals(FULL_UID, sent.getValue().get(UID_KEY));
		assertEquals(CUSTOMER, ((Map<?, ?>) sent.getValue().get(PERMISSION_KEY)).get(ASSIGNEE_KEY));
	}

	private static Stream<Arguments> serviceCreateFailures() {
		return Stream.of(
				// the service is checked before creating, so no orphan policy is stored under a missing service
				Arguments.of(Reply.RESPONSE, HttpStatus.NOT_FOUND, null, FailureReason.PAP_SERVICE_NOT_FOUND),
				Arguments.of(Reply.EXCEPTION, HttpStatus.NOT_FOUND, null, FailureReason.PAP_SERVICE_NOT_FOUND),
				// service deleted between check and create
				Arguments.of(Reply.RESPONSE, HttpStatus.OK, HttpStatus.NOT_FOUND, FailureReason.PAP_SERVICE_NOT_FOUND),
				Arguments.of(Reply.EXCEPTION, HttpStatus.OK, HttpStatus.NOT_FOUND, FailureReason.PAP_SERVICE_NOT_FOUND),
				Arguments.of(Reply.RESPONSE, HttpStatus.INTERNAL_SERVER_ERROR, null, FailureReason.PAP_REJECTED_POLICY),
				Arguments.of(Reply.EXCEPTION, HttpStatus.INTERNAL_SERVER_ERROR, null, FailureReason.PAP_REJECTED_POLICY),
				Arguments.of(Reply.RESPONSE, HttpStatus.OK, HttpStatus.CONFLICT, FailureReason.PAP_REJECTED_POLICY),
				Arguments.of(Reply.EXCEPTION, HttpStatus.OK, HttpStatus.BAD_REQUEST, FailureReason.PAP_REJECTED_POLICY));
	}

	@ParameterizedTest
	@MethodSource("serviceCreateFailures")
	public void aFailedServiceCreationIsAPapException(Reply reply, HttpStatus getServiceStatus, HttpStatus createStatus,
													 FailureReason expectedReason) {
		when(serviceClient.getService(SERVICE_ID)).thenReturn(reply.with(getServiceStatus));
		if (createStatus != null) {
			when(serviceClient.createServicePolicy(anyString(), any())).thenReturn(reply.with(createStatus));
		}

		PapException exception = assertThrows(PapException.class,
				() -> papAdapter.createPolicy(CUSTOMER, ORDER_ID, new ServicePolicy(SERVICE_ID, policy())).block());

		assertEquals(expectedReason, exception.getReason());
		assertTrue(exception.getMessage().contains(SERVICE_ID), exception.getMessage());
		if (createStatus == null) {
			verify(serviceClient, never()).createServicePolicy(anyString(), any());
		}
		verifyZeroInteractions(papClient);
	}

	@ParameterizedTest
	@MethodSource("serviceIds")
	public void aPolicyIsDeletedAtItsPathByTheOrderUid(String serviceId) {
		when(papClient.deletePolicyByUid(FULL_UID)).thenReturn(Reply.RESPONSE.with(HttpStatus.NO_CONTENT));
		when(serviceClient.deleteServicePolicyByUid(SERVICE_ID, FULL_UID)).thenReturn(Reply.RESPONSE.with(HttpStatus.NO_CONTENT));
		when(papClient.getPolicyByUid(FULL_UID)).thenReturn(Reply.EXCEPTION.with(HttpStatus.NOT_FOUND));

		assertTrue(papAdapter.deletePolicy(ORDER_ID, new ServicePolicy(serviceId, policy())).block());

		if (serviceId == null) {
			verify(papClient).deletePolicyByUid(FULL_UID);
			verify(papClient, never()).getPolicyByUid(anyString());
			verifyZeroInteractions(serviceClient);
		} else {
			verify(serviceClient).deleteServicePolicyByUid(SERVICE_ID, FULL_UID);
			verify(papClient).getPolicyByUid(FULL_UID);
			verify(papClient, never()).deletePolicyByUid(anyString());
		}
	}

	private static Stream<Arguments> serviceDeleteOutcomes() {
		return Stream.of(
				Arguments.of(Reply.RESPONSE, HttpStatus.NO_CONTENT, HttpStatus.NOT_FOUND, null),
				Arguments.of(Reply.EXCEPTION, HttpStatus.NO_CONTENT, HttpStatus.NOT_FOUND, null),
				// the lookup decides, a 404 on the delete itself is no failure
				Arguments.of(Reply.EXCEPTION, HttpStatus.NOT_FOUND, HttpStatus.NOT_FOUND, null),
				// still present, e.g. under another service: the PAP answers the delete with 204 anyway
				Arguments.of(Reply.RESPONSE, HttpStatus.NO_CONTENT, HttpStatus.OK, FailureReason.PAP_REJECTED_POLICY),
				Arguments.of(Reply.EXCEPTION, HttpStatus.NOT_FOUND, HttpStatus.OK, FailureReason.PAP_REJECTED_POLICY),
				Arguments.of(Reply.EXCEPTION, HttpStatus.NO_CONTENT, HttpStatus.INTERNAL_SERVER_ERROR, FailureReason.PAP_REJECTED_POLICY),
				Arguments.of(Reply.RESPONSE, HttpStatus.INTERNAL_SERVER_ERROR, HttpStatus.NOT_FOUND, FailureReason.PAP_REJECTED_POLICY),
				Arguments.of(Reply.EXCEPTION, HttpStatus.INTERNAL_SERVER_ERROR, HttpStatus.NOT_FOUND, FailureReason.PAP_REJECTED_POLICY));
	}

	@ParameterizedTest
	@MethodSource("serviceDeleteOutcomes")
	public void aServiceDeletionIsVerifiedByTheUnscopedLookup(Reply reply, HttpStatus deleteStatus, HttpStatus lookupStatus,
															  FailureReason expectedReason) {
		when(serviceClient.deleteServicePolicyByUid(SERVICE_ID, FULL_UID)).thenReturn(reply.with(deleteStatus));
		when(papClient.getPolicyByUid(FULL_UID)).thenReturn(reply.with(lookupStatus));
		ServicePolicy servicePolicy = new ServicePolicy(SERVICE_ID, policy());

		if (expectedReason == null) {
			assertTrue(papAdapter.deletePolicy(ORDER_ID, servicePolicy).block());
			return;
		}
		PapException exception = assertThrows(PapException.class, () -> papAdapter.deletePolicy(ORDER_ID, servicePolicy).block());
		assertEquals(expectedReason, exception.getReason());
		assertTrue(exception.getMessage().contains(SERVICE_ID) && exception.getMessage().contains(FULL_UID), exception.getMessage());
		verify(papClient, never()).deletePolicyByUid(anyString());
	}
}
