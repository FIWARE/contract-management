package org.fiware.iam.management;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import org.fiware.iam.cm.model.OdrlPolicyJsonVO;
import org.fiware.iam.cm.model.OrderEventVO;
import org.fiware.iam.domain.ContractManagement;
import org.fiware.iam.domain.ServicePolicy;
import org.fiware.iam.tmforum.CredentialsConfigResolver;
import org.fiware.iam.tmforum.OrganizationResolver;
import org.fiware.iam.tmforum.PolicyResolver;
import org.fiware.iam.tmforum.productorder.model.ProductOrderVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class ContractManagementProductOrderHandlerTest {

	private static final String ORDER_ID = "urn:ngsi-ld:product-order:the-order";
	private static final String CONSUMER_ID = "urn:ngsi-ld:organization:the-consumer";
	private static final String CONSUMER_DID = "did:web:the-consumer.org";
	private static final String PAP_SERVICE_ID = "pap-service";
	private static final String OTHER_PAP_SERVICE_ID = "other-pap-service";
	private static final String UID_KEY = "odrl:uid";
	private static final Map<String, Object> MAIN_POLICY = Map.of(UID_KEY, "https://mp-operation.org/policy/main");
	private static final Map<String, Object> SERVICE_POLICY = Map.of(UID_KEY, "https://mp-operation.org/policy/service");
	private static final Map<String, Object> OTHER_SERVICE_POLICY = Map.of(UID_KEY, "https://mp-operation.org/policy/other");
	private static final ContractManagement REMOTE_CM =
			new ContractManagement(false, "https://remote-cm.org", "remote-cm", Set.of("external-marketplace"));

	private ContractManagementAdapter contractManagementAdapter;
	private PolicyResolver policyResolver;
	private ContractManagementProductOrderHandler handler;

	@BeforeEach
	public void prepare() {
		contractManagementAdapter = mock(ContractManagementAdapter.class);
		policyResolver = mock(PolicyResolver.class);
		OrganizationResolver organizationResolver = mock(OrganizationResolver.class);
		CredentialsConfigResolver credentialsConfigResolver = mock(CredentialsConfigResolver.class);
		when(organizationResolver.getDID(any())).thenReturn(Mono.just(CONSUMER_DID));
		when(credentialsConfigResolver.getCredentialsConfig(any())).thenReturn(Mono.just(List.of()));
		when(contractManagementAdapter.handleOrderStart(any(), any())).thenReturn(Mono.just(HttpResponse.ok()));
		when(contractManagementAdapter.handleOrderStop(any(), any())).thenReturn(Mono.just(HttpResponse.ok()));
		handler = new ContractManagementProductOrderHandler(contractManagementAdapter, organizationResolver,
				credentialsConfigResolver, policyResolver, new CMMapperImpl());
	}

	private static Stream<Arguments> policyConfigs() {
		ServicePolicy main = new ServicePolicy(null, MAIN_POLICY);
		ServicePolicy scoped = new ServicePolicy(PAP_SERVICE_ID, SERVICE_POLICY);
		ServicePolicy otherScoped = new ServicePolicy(OTHER_PAP_SERVICE_ID, OTHER_SERVICE_POLICY);
		return Stream.of(
				Arguments.of(List.of(List.of(main)), List.of(MAIN_POLICY), List.of()),
				Arguments.of(List.of(List.of(scoped)), List.of(), List.of(scoped)),
				Arguments.of(List.of(List.of(main, scoped)), List.of(MAIN_POLICY), List.of(scoped)),
				// several configs of the same contract management are merged into one event
				Arguments.of(List.of(List.of(main, scoped), List.of(otherScoped)),
						List.of(MAIN_POLICY), List.of(scoped, otherScoped)));
	}

	private static Stream<Arguments> policyConfigsPerAction() {
		return Stream.of(true, false)
				.flatMap(start -> policyConfigs().map(arguments -> {
					Object[] values = arguments.get();
					return Arguments.of(start, values[0], values[1], values[2]);
				}));
	}

	@ParameterizedTest
	@MethodSource("policyConfigsPerAction")
	public void serviceEntriesAreForwardedSeparately(boolean start, List<List<ServicePolicy>> configs,
			List<Map<String, Object>> expectedPolicies, List<ServicePolicy> expectedServicePolicies) {
		mockResolvedPolicies(configs);
		ProductOrderVO order = new ProductOrderVO().id(ORDER_ID);

		HttpResponse<?> response = (start
				? handler.handleProductOrderComplete(CONSUMER_ID, order)
				: handler.handleProductOrderStop(CONSUMER_ID, order)).block();

		assertEquals(HttpStatus.NO_CONTENT, response.getStatus());
		ArgumentCaptor<OrderEventVO> sent = ArgumentCaptor.forClass(OrderEventVO.class);
		if (start) {
			verify(contractManagementAdapter).handleOrderStart(eq(REMOTE_CM), sent.capture());
		} else {
			verify(contractManagementAdapter).handleOrderStop(eq(REMOTE_CM), sent.capture());
		}
		// the generated models compare by identity, so their content is compared
		assertEquals(expectedPolicies,
				sent.getValue().getPolicies().stream().map(OdrlPolicyJsonVO::getAdditionalProperties).toList(),
				"Main policies go to the policies.");
		assertEquals(expectedServicePolicies,
				sent.getValue().getServicePolicies().stream()
						.map(sp -> new ServicePolicy(sp.getServiceId(), sp.getPolicy().getAdditionalProperties()))
						.toList(),
				"Service entries go to the servicePolicies, with their service.");
	}

	private void mockResolvedPolicies(List<List<ServicePolicy>> configs) {
		when(policyResolver.getAuthorizationPolicy(any())).thenReturn(Mono.just(configs.stream()
				.map(policies -> new PolicyResolver.PolicyConfig(REMOTE_CM, policies))
				.toList()));
	}
}
