package org.fiware.iam.management;

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseFactory;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.fiware.iam.pap.PAPAdapter;
import org.fiware.iam.cm.api.OrderApi;
import org.fiware.iam.cm.model.OdrlPolicyJsonVO;
import org.fiware.iam.cm.model.OrderEventVO;
import org.fiware.iam.cm.model.ServicePolicyVO;
import org.fiware.iam.configuration.GeneralProperties;
import org.fiware.iam.domain.ContractManagement;
import org.fiware.iam.domain.ServicePolicy;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.handlers.OrderAction;
import org.fiware.iam.http.HttpResponses;
import org.fiware.iam.til.TrustedIssuersListAdapter;
import org.fiware.iam.til.model.CredentialsVO;
import org.fiware.iam.tmforum.CredentialsConfigResolver;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

@Requires(condition = GeneralProperties.CentralMarketplaceCondition.class)
@Slf4j
@Controller("${general.basepath:/}")
@RequiredArgsConstructor
public class ContractManagementController implements OrderApi {

    private static final String POLICIES_FIELD = "policies";
    private static final String SERVICE_POLICIES_FIELD = "servicePolicies";
    private static final String SERVICE_ID_FIELD = "serviceId";
    private static final String POLICY_FIELD = "policy";

    private final TrustedIssuersListAdapter trustedIssuersListAdapter;
    private final PAPAdapter papAdapter;
    private final CMMapper cmMapper;

    @Override
    public Mono<HttpResponse<Object>> handleOrderStart(OrderEventVO orderVO) {
        log.info("Order {}: received start from a remote contract management for customer {}.",
                orderVO.getOrderId(), orderVO.getCustomerId());

        List<Mono<Boolean>> creationResults = toServicePolicies(orderVO)
                .stream()
                .map(policy -> papAdapter.createPolicy(orderVO.getCustomerId(), orderVO.getOrderId(), policy))
                .toList();
        List<CredentialsVO> credentialsVOS = Optional.ofNullable(orderVO.getCredentialsConfig()).orElse(List.of())
                .stream().map(cmMapper::map).toList();
        // the originating order scopes the grant here too, so this participant can revoke exactly it
        Mono<Boolean> tilResult = trustedIssuersListAdapter
                .allowIssuer(orderVO.getCustomerId(), orderVO.getOrderId(),
                        List.of(new CredentialsConfigResolver.CredentialConfig(new ContractManagement(true),
                                credentialsVOS)));

        List<Mono<Boolean>> successList = new ArrayList<>(creationResults);
        successList.add(tilResult);

        return toResponse(orderVO.getOrderId(), OrderAction.START, successList);
    }

    @Override
    public Mono<HttpResponse<Object>> handleOrderStop(OrderEventVO orderStopEventVO) {
        String orderId = orderStopEventVO.getOrderId();
        String issuerId = orderStopEventVO.getCustomerId();
        log.info("Order {}: received stop from a remote contract management for customer {}.", orderId, issuerId);
        List<Mono<Boolean>> policyDeleteResults = toServicePolicies(orderStopEventVO)
                .stream()
                .map(policy -> papAdapter.deletePolicy(orderId, policy))
                .toList();
        // what has to be revoked is what was granted, which the trusted-issuers-list records under
        // the order's id - the credentials in the event are not needed for it
        Mono<Boolean> issuerDenyResult = trustedIssuersListAdapter.denyIssuer(issuerId, orderId)
                .map(HttpResponses::isSuccess);
        List<Mono<Boolean>> successList = new ArrayList<>(policyDeleteResults);
        successList.add(issuerDenyResult);

        return toResponse(orderId, OrderAction.STOP, successList);
    }

    // called before the trusted-issuers-list is touched, so an invalid entry cannot leave a partial order behind
    private static List<ServicePolicy> toServicePolicies(OrderEventVO orderEvent) {
        return Stream.concat(
                        Optional.ofNullable(orderEvent.getPolicies()).orElse(List.of()).stream()
                                .map(policy -> toMainPolicy(orderEvent.getOrderId(), policy)),
                        Optional.ofNullable(orderEvent.getServicePolicies()).orElse(List.of()).stream()
                                .map(servicePolicy -> toServicePolicy(orderEvent.getOrderId(), servicePolicy)))
                .toList();
    }

    private static ServicePolicy toMainPolicy(String orderId, OdrlPolicyJsonVO policy) {
        // the generated model defaults a missing policy to an empty one, a null entry is a malformed event
        if (policy == null || policy.getAdditionalProperties() == null) {
            throw invalidPolicy(FailureReason.INVALID_POLICY, orderId, POLICIES_FIELD, "contains an empty entry");
        }
        return new ServicePolicy(null, policy.getAdditionalProperties());
    }

    private static ServicePolicy toServicePolicy(String orderId, ServicePolicyVO servicePolicy) {
        if (servicePolicy == null) {
            throw invalidServicePolicy(orderId, "contains an empty entry");
        }
        String serviceId = servicePolicy.getServiceId();
        if (serviceId == null || serviceId.isBlank()) {
            throw invalidServicePolicy(orderId, "contains an entry without a %s".formatted(SERVICE_ID_FIELD));
        }
        // the generated model defaults a missing policy to an empty one
        if (servicePolicy.getPolicy() == null || servicePolicy.getPolicy().getAdditionalProperties() == null) {
            throw invalidServicePolicy(orderId, "contains an entry for service %s without a %s".formatted(serviceId, POLICY_FIELD));
        }
        return new ServicePolicy(serviceId, servicePolicy.getPolicy().getAdditionalProperties());
    }

    private static IllegalArgumentException invalidServicePolicy(String orderId, String problem) {
        return invalidPolicy(FailureReason.INVALID_SERVICE_POLICY, orderId, SERVICE_POLICIES_FIELD, problem);
    }

    private static IllegalArgumentException invalidPolicy(FailureReason reason, String orderId, String field,
            String problem) {
        return new IllegalArgumentException(reason.format("Order %s: %s %s.".formatted(orderId, field, problem)));
    }

    private Mono<HttpResponse<Object>> toResponse(String orderId, OrderAction action, List<Mono<Boolean>> successList) {
        // delay errors, so that one failing call does not cancel the others and leave an unlogged partial state
        return Mono.<HttpResponse<Object>>zipDelayError(successList, results -> {
                    // the pap and trusted-issuers-list adapters log what failed
                    if (Arrays.asList(results).contains(false)) {
                        log.warn("Order {}: {} failed.", orderId, action);
                        return HttpResponseFactory.INSTANCE.<Object>status(HttpStatus.BAD_GATEWAY);
                    }
                    log.info("Order {}: {} succeeded.", orderId, action);
                    return HttpResponseFactory.INSTANCE.<Object>status(HttpStatus.OK);
                });
    }
}
