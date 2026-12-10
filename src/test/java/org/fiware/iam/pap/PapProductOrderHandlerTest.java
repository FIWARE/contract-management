package org.fiware.iam.pap;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import org.fiware.iam.domain.ContractManagement;
import org.fiware.iam.domain.ServicePolicy;
import org.fiware.iam.tmforum.OrganizationResolver;
import org.fiware.iam.tmforum.PolicyResolver;
import org.fiware.iam.tmforum.productorder.model.ProductOrderVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PapProductOrderHandlerTest {

	private static final String ORDER_ID = "urn:ngsi-ld:product-order:the-order";
	private static final String CONSUMER_ID = "urn:ngsi-ld:organization:the-consumer";
	private static final String CONSUMER_DID = "did:web:the-consumer.org";
	private static final String PAP_SERVICE_ID = "pap-service";
	private static final Map<String, Object> POLICY = Map.of("odrl:uid", "https://mp-operation.org/policy/test");
	private static final String REMOTE_ADDRESS = "https://remote-cm.org";
	private static final String REMOTE_CLIENT_ID = "remote-cm";
	private static final String REMOTE_SCOPE = "external-marketplace";
	private static final ServicePolicy REMOTE_POLICY =
			new ServicePolicy(null, Map.of("odrl:uid", "https://mp-operation.org/policy/remote"));

	private PolicyResolver policyResolver;
	private PAPAdapter papAdapter;
	private PapProductOrderHandler handler;

	@BeforeEach
	public void prepare() {
		policyResolver = mock(PolicyResolver.class);
		papAdapter = mock(PAPAdapter.class);
		OrganizationResolver organizationResolver = mock(OrganizationResolver.class);
		when(organizationResolver.getDID(any())).thenReturn(Mono.just(CONSUMER_DID));
		handler = new PapProductOrderHandler(policyResolver, organizationResolver, papAdapter);
	}

	@Test
	public void anOrderWithoutPolicyIsAnsweredInsteadOfLeftEmpty() {
		// completing empty would render as 404 and the TM Forum API would redeliver the notification
		// indefinitely, re-running every order handler on each delivery
		when(policyResolver.getAuthorizationPolicy(any())).thenReturn(Mono.just(List.of()));

		HttpResponse<?> response = handler
				.handleProductOrderComplete(CONSUMER_ID, new ProductOrderVO().id(ORDER_ID)).block();

		assertNotNull(response, "An order without a policy must still be answered.");
		assertEquals(HttpStatus.NO_CONTENT, response.getStatus(), "Nothing to publish is not a failure.");
		verify(papAdapter, never()).createPolicy(any(), any(), any(ServicePolicy.class));
	}

	@Test
	public void aStoppedOrderWithoutPolicyIsAnsweredInsteadOfLeftEmpty() {
		when(policyResolver.getAuthorizationPolicy(any())).thenReturn(Mono.just(List.of()));

		HttpResponse<?> response = handler
				.handleProductOrderStop(CONSUMER_ID, new ProductOrderVO().id(ORDER_ID)).block();

		assertNotNull(response, "A stopped order without a policy must still be answered.");
		assertEquals(HttpStatus.NO_CONTENT, response.getStatus(), "Nothing to delete is not a failure.");
		verify(papAdapter, never()).deletePolicy(any(), any(ServicePolicy.class));
	}

	private static Stream<ServicePolicy> localPolicies() {
		return Stream.of(new ServicePolicy(null, POLICY), new ServicePolicy(PAP_SERVICE_ID, POLICY));
	}

	@ParameterizedTest
	@MethodSource("localPolicies")
	public void aCompletedOrderCreatesTheLocalPolicyWithItsService(ServicePolicy policy) {
		mockResolvedPolicies(policy);
		when(papAdapter.createPolicy(any(), any(), any(ServicePolicy.class))).thenReturn(Mono.just(true));

		HttpResponse<?> response = handler
				.handleProductOrderComplete(CONSUMER_ID, new ProductOrderVO().id(ORDER_ID)).block();

		assertNotNull(response);
		assertEquals(HttpStatus.OK, response.getStatus());
		verify(papAdapter).createPolicy(eq(CONSUMER_DID), eq(ORDER_ID), eq(policy));
		verify(papAdapter, never()).createPolicy(any(), any(), eq(REMOTE_POLICY));
	}

	@ParameterizedTest
	@MethodSource("localPolicies")
	public void aStoppedOrderDeletesTheLocalPolicyWithItsService(ServicePolicy policy) {
		mockResolvedPolicies(policy);
		when(papAdapter.deletePolicy(any(), any(ServicePolicy.class))).thenReturn(Mono.just(true));

		HttpResponse<?> response = handler
				.handleProductOrderStop(CONSUMER_ID, new ProductOrderVO().id(ORDER_ID)).block();

		assertNotNull(response);
		assertEquals(HttpStatus.OK, response.getStatus());
		verify(papAdapter).deletePolicy(eq(ORDER_ID), eq(policy));
		verify(papAdapter, never()).deletePolicy(any(), eq(REMOTE_POLICY));
	}

	private void mockResolvedPolicies(ServicePolicy localPolicy) {
		when(policyResolver.getAuthorizationPolicy(any())).thenReturn(Mono.just(List.of(
				new PolicyResolver.PolicyConfig(new ContractManagement(true), List.of(localPolicy)),
				new PolicyResolver.PolicyConfig(new ContractManagement(false, REMOTE_ADDRESS, REMOTE_CLIENT_ID, Set.of(REMOTE_SCOPE)), List.of(REMOTE_POLICY)))));
	}
}
