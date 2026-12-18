package org.fiware.iam.management;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import org.fiware.iam.cm.model.OdrlPolicyJsonVO;
import org.fiware.iam.cm.model.OrderEventVO;
import org.fiware.iam.cm.model.ServicePolicyVO;
import org.fiware.iam.domain.ServicePolicy;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.PapException;
import org.fiware.iam.pap.PAPAdapter;
import org.fiware.iam.til.TrustedIssuersListAdapter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

public class ContractManagementControllerTest {

	private static final String ORDER_ID = "urn:ngsi-ld:product-order:the-order";
	private static final String CUSTOMER_DID = "did:web:the-consumer.org";
	private static final String PAP_SERVICE_ID = "pap-service";
	private static final String UID_KEY = "odrl:uid";
	private static final Map<String, Object> MAIN_POLICY = Map.of(UID_KEY, "https://mp-operation.org/policy/main");
	private static final Map<String, Object> SERVICE_POLICY = Map.of(UID_KEY, "https://mp-operation.org/policy/service");
	private static final String BLANK = "  ";

	private TrustedIssuersListAdapter trustedIssuersListAdapter;
	private PAPAdapter papAdapter;
	private ContractManagementController controller;

	/**
	 * The two order events of the controller, so each case runs against start and stop.
	 */
	enum Action {
		START, STOP;

		Mono<HttpResponse<Object>> handle(ContractManagementController controller, OrderEventVO event) {
			return this == START ? controller.handleOrderStart(event) : controller.handleOrderStop(event);
		}
	}

	@BeforeEach
	public void prepare() {
		trustedIssuersListAdapter = mock(TrustedIssuersListAdapter.class);
		papAdapter = mock(PAPAdapter.class);
		when(trustedIssuersListAdapter.allowIssuer(anyString(), anyString(), any())).thenReturn(Mono.just(true));
		when(trustedIssuersListAdapter.denyIssuer(anyString(), anyString()))
				.thenReturn(Mono.just(HttpResponse.noContent()));
		when(papAdapter.createPolicy(anyString(), anyString(), any(ServicePolicy.class))).thenReturn(Mono.just(true));
		when(papAdapter.deletePolicy(anyString(), any(ServicePolicy.class))).thenReturn(Mono.just(true));
		controller = new ContractManagementController(trustedIssuersListAdapter, papAdapter, new CMMapperImpl());
	}

	private static OdrlPolicyJsonVO odrl(Map<String, Object> policy) {
		OdrlPolicyJsonVO odrlPolicyJsonVO = new OdrlPolicyJsonVO();
		policy.forEach(odrlPolicyJsonVO::setAdditionalProperties);
		return odrlPolicyJsonVO;
	}

	private static OrderEventVO event(List<OdrlPolicyJsonVO> policies, List<ServicePolicyVO> servicePolicies) {
		return new OrderEventVO()
				.orderId(ORDER_ID)
				.customerId(CUSTOMER_DID)
				.policies(policies)
				.servicePolicies(servicePolicies);
	}

	private static Stream<Arguments> validEvents() {
		ServicePolicyVO serviceEntry = new ServicePolicyVO().serviceId(PAP_SERVICE_ID).policy(odrl(SERVICE_POLICY));
		ServicePolicy main = new ServicePolicy(null, MAIN_POLICY);
		ServicePolicy scoped = new ServicePolicy(PAP_SERVICE_ID, SERVICE_POLICY);
		return Arrays.stream(Action.values()).flatMap(action -> Stream.of(
				Arguments.of(action, event(List.of(odrl(MAIN_POLICY)), null), List.of(main)),
				Arguments.of(action, event(List.of(odrl(MAIN_POLICY)), List.of()), List.of(main)),
				Arguments.of(action, event(null, List.of(serviceEntry)), List.of(scoped)),
				Arguments.of(action, event(List.of(odrl(MAIN_POLICY)), List.of(serviceEntry)), List.of(main, scoped)),
				Arguments.of(action, event(null, null), List.of())));
	}

	@ParameterizedTest
	@MethodSource("validEvents")
	public void theEventIsHandedToTheAdapterWithItsServices(Action action, OrderEventVO event,
			List<ServicePolicy> expectedPolicies) {
		HttpResponse<Object> response = action.handle(controller, event).block();

		assertEquals(HttpStatus.OK, response.getStatus(), "All policies were handled successfully.");
		expectedPolicies.forEach(expected -> {
			if (action == Action.START) {
				verify(papAdapter).createPolicy(eq(CUSTOMER_DID), eq(ORDER_ID), eq(expected));
			} else {
				verify(papAdapter).deletePolicy(eq(ORDER_ID), eq(expected));
			}
		});
		if (expectedPolicies.isEmpty()) {
			verifyZeroInteractions(papAdapter);
		}
	}

	@ParameterizedTest
	@EnumSource(Action.class)
	public void aMissingPapServiceIsPropagated(Action action) {
		PapException missing = new PapException(FailureReason.PAP_SERVICE_NOT_FOUND, "Service is missing.");
		when(papAdapter.createPolicy(anyString(), anyString(), any(ServicePolicy.class))).thenReturn(Mono.error(missing));
		when(papAdapter.deletePolicy(anyString(), any(ServicePolicy.class))).thenReturn(Mono.error(missing));
		OrderEventVO event = event(null,
				List.of(new ServicePolicyVO().serviceId(PAP_SERVICE_ID).policy(odrl(SERVICE_POLICY))));

		PapException thrown = assertThrows(PapException.class, () -> action.handle(controller, event).block());

		assertEquals(FailureReason.PAP_SERVICE_NOT_FOUND, thrown.getReason());
	}

	private static Stream<Arguments> invalidEntries() {
		List<ServicePolicyVO> nullEntry = new ArrayList<>();
		nullEntry.add(null);
		BiFunction<String, OdrlPolicyJsonVO, List<ServicePolicyVO>> entry =
				(serviceId, policy) -> List.of(new ServicePolicyVO().serviceId(serviceId).policy(policy));
		return Arrays.stream(Action.values()).flatMap(action -> Stream.of(
				Arguments.of(action, nullEntry),
				Arguments.of(action, entry.apply(PAP_SERVICE_ID, null)),
				// the generated model defaults an absent policy to an empty one
				Arguments.of(action, List.of(new ServicePolicyVO().serviceId(PAP_SERVICE_ID))),
				Arguments.of(action, entry.apply(null, odrl(SERVICE_POLICY))),
				Arguments.of(action, entry.apply(BLANK, odrl(SERVICE_POLICY)))));
	}

	@ParameterizedTest
	@MethodSource("invalidEntries")
	public void anInvalidServiceEntryIsRejectedBeforeAnythingIsChanged(Action action, List<ServicePolicyVO> servicePolicies) {
		OrderEventVO event = event(List.of(odrl(MAIN_POLICY)), servicePolicies);

		IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
				() -> action.handle(controller, event).block());

		assertTrue(thrown.getMessage().contains(FailureReason.INVALID_SERVICE_POLICY.getCode()),
				"The rejection names its reason.");
		verifyZeroInteractions(trustedIssuersListAdapter, papAdapter);
	}

	private static Stream<Arguments> invalidPolicies() {
		List<OdrlPolicyJsonVO> nullEntry = new ArrayList<>();
		nullEntry.add(null);
		return Arrays.stream(Action.values()).flatMap(action -> Stream.of(
				Arguments.of(action, nullEntry),
				// the generated model carries no properties at all for an empty policy
				Arguments.of(action, List.of(new OdrlPolicyJsonVO()))));
	}

	@ParameterizedTest
	@MethodSource("invalidPolicies")
	public void anInvalidPolicyIsRejectedBeforeAnythingIsChanged(Action action, List<OdrlPolicyJsonVO> policies) {
		OrderEventVO event = event(policies, List.of(new ServicePolicyVO().serviceId(PAP_SERVICE_ID)
				.policy(odrl(SERVICE_POLICY))));

		IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
				() -> action.handle(controller, event).block());

		assertTrue(thrown.getMessage().contains(FailureReason.INVALID_POLICY.getCode()),
				"The rejection names its reason.");
		verifyZeroInteractions(trustedIssuersListAdapter, papAdapter);
	}
}
