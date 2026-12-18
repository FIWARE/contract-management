package org.fiware.iam.tmforum;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.fiware.iam.configuration.GeneralProperties;
import org.fiware.iam.domain.ContractManagement;
import org.fiware.iam.domain.ServicePolicy;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.TMForumException;
import org.fiware.iam.tmforum.productcatalog.api.ProductOfferingApiClient;
import org.fiware.iam.tmforum.productcatalog.api.ProductSpecificationApiClient;
import org.fiware.iam.tmforum.productcatalog.model.ProductSpecificationRefVO;
import org.fiware.iam.tmforum.productcatalog.model.*;
import org.fiware.iam.tmforum.productorder.model.ProductOfferingRefVO;
import org.fiware.iam.tmforum.productorder.model.*;
import org.fiware.iam.tmforum.quote.api.QuoteApiClient;
import org.fiware.iam.tmforum.quote.model.QuoteItemVO;
import org.fiware.iam.tmforum.quote.model.QuoteStateTypeVO;
import org.fiware.iam.tmforum.quote.model.QuoteVO;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Extract policies from ProductOrders, either from the connected Quote or ProductSpec.
 * <p>
 * Resolution distinguishes two cases that used to look the same:
 * <ul>
 *     <li><b>Nothing is configured.</b> An order without items, an offering that bundles others
 *     instead of referencing a specification, a specification without an
 *     {@code authorizationPolicy} characteristic - all of these legitimately configure no policy and
 *     contribute an empty configuration. They must not fail the resolution, because the result is
 *     consumed inside a TMForum notification handler: an aborted resolution answers the hub with an
 *     error, the hub redelivers the notification, and every other handler of the same order runs
 *     again.</li>
 *     <li><b>A referenced configuration cannot be resolved.</b> An offering, specification or
 *     provider that is referenced but cannot be read is a broken catalog, not an empty
 *     configuration. It is logged and raised as a {@link TMForumException} rather than silently
 *     ignored - activating an order while parts of its configuration could not be read would grant
 *     access nobody can account for.</li>
 * </ul>
 * <p>
 * When the ordered specification is composed of {@code ServiceSpecification}s, the policies of every
 * part are <b>unioned</b>: the effective configuration of a product is the union over the product
 * and its parts, de-duplicated by {@code odrl:uid}, and no part narrows or replaces another. Two
 * different policies claiming the same {@code odrl:uid} are a hard error, because the ODRL-PAP keys
 * an installed policy by that uid plus the order id and would otherwise silently keep one of the
 * two.
 * <p>
 * An element {@code {"serviceId": <id>, "policy": {...}}} of the characteristic names the ODRL-PAP service the
 * policy belongs to; a plain policy element belongs to the main policy set.
 */
@Requires(condition = GeneralProperties.TmForumCondition.class)
@Singleton
@Slf4j
@RequiredArgsConstructor
public class PolicyResolver {

    private static final String AUTHORIZATION_POLICY_KEY = "authorizationPolicy";
    private static final String QUOTE_DELETE_ACTION = "delete";
    private static final String OFFERING_NOT_RESOLVABLE = "The referenced product offering %s could not be resolved.";
    private static final String SPECIFICATION_NOT_RESOLVABLE = "The product specification %s referenced by offering %s could not be resolved.";
    private static final String REMOTE_MISSING = "Product specification %s asks for the contract-management of its provider, which has none.";
    private static final String PROVIDER_NOT_RESOLVABLE = "The contract-management of provider %s referenced by product specification %s could not be resolved.";
    private static final String QUOTE_NOT_RESOLVABLE = "The quote %s referenced by the order could not be resolved.";
    private static final String CONFLICTING_POLICIES = "The composition of specification %s contains two different entries claiming the uid %s (%s vs. %s). Refusing to install either of them.";
    private static final String CONFLICTING_PROVIDERS = "The composition of specification %s declares more than one provider: %s. Composition across providers is not supported.";
    private static final String INVALID_SERVICE_POLICY = "A service entry of the %s characteristic needs a non-blank string '%s' and an object '%s' and nothing else; got serviceId %s with keys %s.";
    private static final String ODRL_UID_KEY = "odrl:uid";
    private static final String SERVICE_ID_KEY = "serviceId";
    private static final String SERVICE_POLICY_KEY = "policy";
    // servicePolicy.json sets additionalProperties: false, so an entry that validates has exactly these keys
    private static final Set<String> SERVICE_POLICY_KEYS = Set.of(SERVICE_ID_KEY, SERVICE_POLICY_KEY);
    static final String MAIN_POLICY_LABEL = "<main>";
    private static final TypeReference<Map<String, Object>> POLICY_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;

    private final ProductOfferingApiClient productOfferingApiClient;
    private final ProductSpecificationApiClient productSpecificationApiClient;
    private final QuoteApiClient quoteApiClient;
    private final OrganizationResolver organizationResolver;
    private final SpecificationGraphResolver specificationGraphResolver;

    /**
     * Resolve the authorization policies configured for the given order.
     * <p>
     * The policies are taken from the accepted quote when the order references one, and from the
     * ordered offerings otherwise.
     *
     * @param productOrder the completed (or stopped) order
     * @return one configuration per resolved offering, empty list if the order configures nothing
     * @throws TMForumException if a referenced offering, specification or provider cannot be resolved
     */
    public Mono<List<PolicyConfig>> getAuthorizationPolicy(ProductOrderVO productOrder) {
        if (productOrder.getQuote() != null && !productOrder.getQuote().isEmpty()) {
            return getAuthorizationPolicyFromQuote(productOrder.getQuote());
        }
        log.debug("Order {} references no quote, the policies are taken from the ordered offerings.", productOrder.getId());
        List<Mono<PolicyConfig>> policyConfigMonoList = Optional
                .ofNullable(productOrder.getProductOrderItem())
                .orElseGet(List::of)
                .stream()
                .filter(Objects::nonNull)
                .filter(poi -> poi.getAction() == OrderItemActionTypeVO.ADD || poi.getAction() == OrderItemActionTypeVO.MODIFY)
                .map(ProductOrderItemVO::getProductOffering)
                .filter(Objects::nonNull)
                .map(ProductOfferingRefVO::getId)
                .filter(Objects::nonNull)
                .map(this::getAuthorizationPolicyFromOffer)
                .toList();

        return zipToList(policyConfigMonoList);
    }

    /**
     * Combine the per-offering resolutions into one list.
     * <p>
     * {@link Mono#zip(Iterable, java.util.function.Function)} completes <i>empty</i> for an empty
     * iterable, which would silently drop the whole order, so the empty case is answered with an
     * empty list instead. Every element mono is guaranteed to either emit exactly one value or fail.
     */
    private static <T> Mono<List<T>> zipToList(List<Mono<T>> monoList) {
        if (monoList.isEmpty()) {
            return Mono.just(List.of());
        }
        return Mono.zip(monoList, results -> Stream.of(results).map(result -> (T) result).toList());
    }

    /**
     * Combine resolutions that each already yield a list, flattening the result.
     *
     * @see #zipToList(List)
     */
    private static <T> Mono<List<T>> zipToFlatList(List<Mono<List<T>>> monoList) {
        if (monoList.isEmpty()) {
            return Mono.just(List.of());
        }
        return Mono.zip(monoList, results -> Stream.of(results)
                .map(result -> (List<T>) result)
                .flatMap(List::stream)
                .toList());
    }

    private Mono<PolicyConfig> getAuthorizationPolicyFromOffer(String offerId) {
        return productOfferingApiClient
                .retrieveProductOffering(offerId, null)
                .onErrorMap(HttpClientResponseException.class, e -> unresolvableReference(FailureReason.OFFERING_NOT_RESOLVABLE,
                        OFFERING_NOT_RESOLVABLE.formatted(offerId), e))
                .flatMap(response -> getAuthorizationPolicyFromSpecificationOf(response.body(), offerId))
                .switchIfEmpty(Mono.error(() -> unresolvableReference(FailureReason.OFFERING_NOT_RESOLVABLE,
                        OFFERING_NOT_RESOLVABLE.formatted(offerId), null)));
    }

    private Mono<PolicyConfig> getAuthorizationPolicyFromSpecificationOf(ProductOfferingVO productOffering,
            String offerId) {
        if (productOffering == null) {
            return Mono.error(unresolvableReference(FailureReason.OFFERING_NOT_RESOLVABLE, OFFERING_NOT_RESOLVABLE.formatted(offerId), null));
        }
        String specificationId = Optional.ofNullable(productOffering.getProductSpecification())
                .map(ProductSpecificationRefVO::getId)
                .orElse(null);
        if (specificationId == null) {
            // bundled offerings do not reference a specification of their own - nothing to configure here
            log.debug("The offering {} does not reference a product specification, no policy will be resolved.",
                    productOffering.getId());
            return Mono.just(emptyConfig());
        }
        return productSpecificationApiClient.retrieveProductSpecification(specificationId, null)
                .onErrorMap(HttpClientResponseException.class, e -> unresolvableReference(FailureReason.SPECIFICATION_NOT_RESOLVABLE,
                        SPECIFICATION_NOT_RESOLVABLE.formatted(specificationId, offerId), e))
                .flatMap(response -> toPolicyConfig(response.body(), specificationId, offerId))
                .switchIfEmpty(Mono.error(() -> unresolvableReference(FailureReason.SPECIFICATION_NOT_RESOLVABLE,
                        SPECIFICATION_NOT_RESOLVABLE.formatted(specificationId, offerId), null)));
    }

    private Mono<PolicyConfig> toPolicyConfig(ProductSpecificationVO productSpecification, String specificationId,
            String offerId) {
        if (productSpecification == null) {
            return Mono.error(unresolvableReference(FailureReason.SPECIFICATION_NOT_RESOLVABLE,
                    SPECIFICATION_NOT_RESOLVABLE.formatted(specificationId, offerId), null));
        }
        return specificationGraphResolver.resolve(productSpecification)
                .flatMap(graph -> toPolicyConfig(graph, productSpecification.getId()));
    }

    private Mono<PolicyConfig> toPolicyConfig(SpecificationGraphResolver.SpecificationGraph graph,
            String specificationId) {
        List<ServicePolicy> policies = aggregatePolicies(graph, specificationId);
        log.debug("Specification {} configures the policies {}.", specificationId,
                policies.stream().map(entry -> "%s@%s".formatted(
                        entry.policy().getOrDefault(ODRL_UID_KEY, "<no uid>"), placementOf(entry))).toList());
        Optional<SpecificationGraphResolver.Target> target = SpecificationGraphResolver.targetOf(graph);
        // resolved before the target is looked at: a composition with conflicting providers is refused either way
        Optional<String> provider = governingProvider(graph, specificationId);
        if (target.filter(SpecificationGraphResolver.Target.LOCAL::equals).isPresent()) {
            // The specification asks for this contract-management, whatever the provider declares
            return Mono.just(new PolicyConfig(new ContractManagement(true), policies));
        }
        Mono<PolicyConfig> configured = provider
                .map(id -> organizationResolver.getContractManagement(id)
                        .map(cm -> new PolicyConfig(cm, policies))
                        // a referenced provider that cannot be resolved is a broken reference, not an empty config
                        .switchIfEmpty(Mono.error(() -> unresolvableReference(FailureReason.PROVIDER_NOT_RESOLVABLE,
                                PROVIDER_NOT_RESOLVABLE.formatted(id, specificationId), null))))
                .orElseGet(() -> Mono.just(new PolicyConfig(new ContractManagement(true), policies)));
        if (target.isEmpty()) {
            return configured;
        }
        // The specification asks for the provider's contract-management: it has to have one
        return configured
                .filter(config -> !config.contractManagement().isLocal())
                .switchIfEmpty(Mono.error(() -> unresolvableReference(FailureReason.REMOTE_CONTRACT_MANAGEMENT_MISSING,
                        REMOTE_MISSING.formatted(specificationId), null)));
    }

    /**
     * Union the policies of every specification in the composition.
     * <p>
     * The first matching characteristic is read <i>per specification</i>, so a composed product
     * contributes one policy configuration per part rather than only the first one found. Identical
     * policies are de-duplicated silently - a service specification shared by several parts of the
     * same product is normal. Entries are only identical if policy and service match.
     *
     * @param graph           the resolved composition
     * @param specificationId the ordered specification, for the error message
     * @return the effective policies of the product
     * @throws TMForumException if two different policies, or one policy under two services, claim the same
     *                          {@code odrl:uid}
     */
    private List<ServicePolicy> aggregatePolicies(SpecificationGraphResolver.SpecificationGraph graph,
            String specificationId) {
        List<ServicePolicy> policies = graph.nodes()
                .stream()
                .map(SpecificationGraphResolver.SpecificationNode::characteristics)
                .map(this::getAuthorizationPolicyFrom)
                .flatMap(List::stream)
                .toList();

        Map<Object, ServicePolicy> byUid = new LinkedHashMap<>();
        policies.forEach(entry -> {
            // a policy without a uid cannot be keyed by one - it is then only de-duplicated against
            // an identical copy of itself, and the ODRL-PAP rejects it later on anyway
            Object uid = entry.policy().getOrDefault(ODRL_UID_KEY, entry);
            ServicePolicy known = byUid.putIfAbsent(uid, entry);
            if (known != null && !known.equals(entry)) {
                throw new TMForumException(FailureReason.CONFLICTING_POLICIES, CONFLICTING_POLICIES.formatted(specificationId, uid, placementOf(known), placementOf(entry)));
            }
        });
        return List.copyOf(byUid.values());
    }

    private static String placementOf(ServicePolicy entry) {
        return Optional.ofNullable(entry.serviceId()).orElse(MAIN_POLICY_LABEL);
    }

    /**
     * The single provider responsible for the whole composition.
     * <p>
     * One order activates at exactly one contract-management, so a composition that declares more
     * than one provider is refused: splitting an activation across two contract-managements has no
     * rollback story - one side would grant and the other would not. A part that declares no provider
     * inherits the one of the composition, which is the shape BAE produces (it replaces
     * {@code relatedParty} with commercial roles only).
     *
     * @param graph           the resolved composition
     * @param specificationId the ordered specification, for the error message
     * @return the responsible provider, or empty if the composition declares none
     * @throws TMForumException if the composition declares more than one provider
     */
    private Optional<String> governingProvider(SpecificationGraphResolver.SpecificationGraph graph,
            String specificationId) {
        List<String> providers = graph.nodes()
                .stream()
                .map(SpecificationGraphResolver.SpecificationNode::relatedParties)
                .flatMap(List::stream)
                .filter(party -> organizationResolver.hasProviderRole(party.role()))
                .map(SpecificationGraphResolver.PartyReference::id)
                .distinct()
                .toList();
        if (providers.size() > 1) {
            throw new TMForumException(FailureReason.CONFLICTING_PROVIDERS, CONFLICTING_PROVIDERS.formatted(specificationId, providers));
        }
        return providers.stream().findFirst();
    }

    private Mono<List<PolicyConfig>> getAuthorizationPolicyFromQuote(List<QuoteRefVO> quoteRefVOS) {
        return zipToFlatList(quoteRefVOS.stream()
                .filter(Objects::nonNull)
                .map(QuoteRefVO::getId)
                .filter(Objects::nonNull)
                .map(quoteId -> quoteApiClient.retrieveQuote(quoteId, null)
                        .onErrorMap(HttpClientResponseException.class, e -> unresolvableReference(FailureReason.QUOTE_NOT_RESOLVABLE,
                                QUOTE_NOT_RESOLVABLE.formatted(quoteId), e))
                        .flatMap(response -> getAuthorizationPolicyFrom(response.body(), quoteId))
                        .switchIfEmpty(Mono.error(() -> unresolvableReference(FailureReason.QUOTE_NOT_RESOLVABLE,
                                QUOTE_NOT_RESOLVABLE.formatted(quoteId), null))))
                .toList());
    }

    private Mono<List<PolicyConfig>> getAuthorizationPolicyFrom(QuoteVO quote, String quoteId) {
        if (quote == null) {
            return Mono.error(unresolvableReference(FailureReason.QUOTE_NOT_RESOLVABLE, QUOTE_NOT_RESOLVABLE.formatted(quoteId), null));
        }
        if (quote.getState() != QuoteStateTypeVO.ACCEPTED) {
            // a quote that is not accepted (anymore) configures nothing
            log.debug("The quote {} is in state {}, no policy will be resolved.", quoteId, quote.getState());
            return Mono.just(List.of());
        }
        return getAuthorizationPolicyFromQuoteItems(quote.getQuoteItem());
    }

    private Mono<List<PolicyConfig>> getAuthorizationPolicyFromQuoteItems(List<QuoteItemVO> quoteItems) {
        return zipToList(Optional.ofNullable(quoteItems)
                .orElseGet(List::of)
                .stream()
                .filter(Objects::nonNull)
                .filter(item -> QuoteStateTypeVO.ACCEPTED.getValue().equals(item.getState()))
                .filter(item -> !QUOTE_DELETE_ACTION.equals(item.getAction()))
                .map(QuoteItemVO::getProductOffering)
                .filter(Objects::nonNull)
                .map(org.fiware.iam.tmforum.quote.model.ProductOfferingRefVO::getId)
                .filter(Objects::nonNull)
                .map(this::getAuthorizationPolicyFromOffer)
                .toList());
    }

    private List<ServicePolicy> getAuthorizationPolicyFromPSC(List<ProductSpecificationCharacteristicVO> pscList) {
        return getAuthorizationPolicyFrom(CharacteristicValues.ofProductSpecification(pscList));
    }

    /**
     * Read the authorization policies from already normalized characteristics.
     * <p>
     * Only the first matching characteristic is read, which is the behaviour every writer in the data
     * space currently relies on.
     *
     * @param characteristics the characteristics of one or more specifications
     * @return the configured policies, empty if none is configured
     */
    private List<ServicePolicy> getAuthorizationPolicyFrom(
            List<CharacteristicValues.Characteristic> characteristics) {
        return CharacteristicValues.byValueType(characteristics, AUTHORIZATION_POLICY_KEY)
                .map(characteristic -> CharacteristicValues.flatten(objectMapper, characteristic, POLICY_TYPE))
                .orElseGet(List::of)
                .stream()
                .map(PolicyResolver::toServicePolicy)
                .toList();
    }

    /**
     * Map one characteristic element to a policy; an element carrying {@code serviceId} is a service entry.
     *
     * @throws TMForumException if a service entry lacks a non-blank string serviceId or an object policy,
     *                          or carries any other key
     */
    @SuppressWarnings("unchecked")
    private static ServicePolicy toServicePolicy(Map<String, Object> element) {
        if (!element.containsKey(SERVICE_ID_KEY)) {
            return new ServicePolicy(null, element);
        }
        if (element.get(SERVICE_ID_KEY) instanceof String serviceId && !serviceId.isBlank()
                && element.get(SERVICE_POLICY_KEY) instanceof Map<?, ?> policy
                && SERVICE_POLICY_KEYS.containsAll(element.keySet())) {
            return new ServicePolicy(serviceId, (Map<String, Object>) policy);
        }
        throw new TMForumException(FailureReason.INVALID_SERVICE_POLICY, INVALID_SERVICE_POLICY.formatted(
                AUTHORIZATION_POLICY_KEY, SERVICE_ID_KEY, SERVICE_POLICY_KEY, element.get(SERVICE_ID_KEY), element.keySet()));
    }

    private static PolicyConfig emptyConfig() {
        return new PolicyConfig(new ContractManagement(true), List.of());
    }

    /**
     * Build the exception for a configuration that is referenced but cannot be read. It is not logged
     * here: the order handler logs it once, together with the order it belongs to.
     *
     * @param reason  the failure reason
     * @param message what could not be resolved
     * @param cause   the failed call, if any
     * @return the exception to raise
     */
    private static TMForumException unresolvableReference(FailureReason reason, String message, @Nullable Throwable cause) {
        return new TMForumException(reason, message, cause);
    }

    /**
     * The authorization policies configured for one offering, together with the contract-management
     * responsible for enforcing them.
     *
     * @param contractManagement the responsible contract-management, local unless the provider declares one
     * @param policies           the configured ODRL policies with their PAP service, possibly empty
     */
    public record PolicyConfig(ContractManagement contractManagement, List<ServicePolicy> policies) {
    }
}
