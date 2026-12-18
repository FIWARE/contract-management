package org.fiware.iam.tmforum;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.http.HttpResponse;
import org.fiware.iam.configuration.GeneralProperties;
import org.fiware.iam.domain.ContractManagement;
import org.fiware.iam.domain.ServicePolicy;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.TMForumException;
import org.fiware.iam.tmforum.productcatalog.api.ProductOfferingApiClient;
import org.fiware.iam.tmforum.productcatalog.api.ProductSpecificationApiClient;
import org.fiware.iam.tmforum.productcatalog.model.CharacteristicValueSpecificationVO;
import org.fiware.iam.tmforum.productcatalog.model.ProductOfferingVO;
import org.fiware.iam.tmforum.productcatalog.model.ProductSpecificationCharacteristicVO;
import org.fiware.iam.tmforum.productcatalog.model.ProductSpecificationRefVO;
import org.fiware.iam.tmforum.productcatalog.model.ProductSpecificationVO;
import org.fiware.iam.tmforum.productcatalog.model.ServiceSpecificationRefVO;
import org.fiware.iam.tmforum.productorder.model.OrderItemActionTypeVO;
import org.fiware.iam.tmforum.productorder.model.ProductOfferingRefVO;
import org.fiware.iam.tmforum.productorder.model.ProductOrderItemVO;
import org.fiware.iam.tmforum.productorder.model.ProductOrderVO;
import org.fiware.iam.tmforum.productorder.model.QuoteRefVO;
import org.fiware.iam.tmforum.quote.api.QuoteApiClient;
import org.fiware.iam.tmforum.servicecatalog.api.ServiceSpecificationApiClient;
import org.fiware.iam.tmforum.servicecatalog.model.CharacteristicSpecificationVO;
import org.fiware.iam.tmforum.servicecatalog.model.ServiceSpecificationVO;
import org.fiware.iam.tmforum.quote.model.QuoteItemVO;
import org.fiware.iam.tmforum.quote.model.QuoteStateTypeVO;
import org.fiware.iam.tmforum.quote.model.QuoteVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests the policy resolution's two distinct outcomes.
 * <p>
 * Every case in {@link #incompleteSpecifications()} is a specification shape that occurs in deployed
 * catalogs and used to either raise a {@link NullPointerException} or make the resolution complete
 * empty - both of which abort the activation of the <i>whole</i> order. They must resolve to "nothing
 * configured".
 * <p>
 * A reference that cannot be read, in contrast, must fail loudly - one test per reference kind
 * (offering, specification, quote, provider).
 */
class PolicyResolverTest {

	private static final String OFFER_ID = "urn:ngsi-ld:product-offering:offer";
	private static final String SPEC_ID = "urn:ngsi-ld:product-specification:spec";
	private static final String QUOTE_ID = "urn:ngsi-ld:quote:quote";
	private static final String POLICY_ID = "https://mp-operation.org/policy/test";
	private static final String AUTHORIZATION_POLICY = "authorizationPolicy";
	private static final String QUOTE_DELETE_ACTION = "delete";
	private static final String PROVIDER_ORG_ID = "urn:ngsi-ld:organization:provider";
	private static final String SERVICE_PROVIDER_ORG_ID = "urn:ngsi-ld:organization:service-provider";
	private static final String SERVICE_ID = "urn:ngsi-ld:service-specification:service";
	private static final String SERVICE_POLICY_ID = "https://mp-operation.org/policy/service";
	private static final String PROVIDER_ROLE = "provider";
	private static final String PAP_SERVICE_ID = "pap-service";
	private static final String OTHER_PAP_SERVICE_ID = "other-pap-service";
	private static final String SERVICE_ID_KEY = "serviceId";
	private static final String SERVICE_POLICY_KEY = "policy";
	private static final Map<String, Object> PLAIN_POLICY = Map.of("odrl:uid", POLICY_ID);
	private static final Map<String, Object> SERVICE_POLICY = Map.of("odrl:uid", SERVICE_POLICY_ID);

	private ProductOfferingApiClient productOfferingApiClient;
	private ProductSpecificationApiClient productSpecificationApiClient;
	private ServiceSpecificationApiClient serviceSpecificationApiClient;
	private QuoteApiClient quoteApiClient;
	private OrganizationResolver organizationResolver;
	private GeneralProperties generalProperties;

	private PolicyResolver policyResolver;

	@BeforeEach
	void prepare() {
		productOfferingApiClient = mock(ProductOfferingApiClient.class);
		productSpecificationApiClient = mock(ProductSpecificationApiClient.class);
		serviceSpecificationApiClient = mock(ServiceSpecificationApiClient.class);
		quoteApiClient = mock(QuoteApiClient.class);
		organizationResolver = mock(OrganizationResolver.class);
		when(organizationResolver.hasProviderRole(any(String.class))).thenReturn(false);
		// composition is off by default, so the tests above resolve exactly as they did before it existed
		generalProperties = new GeneralProperties();
		policyResolver = new PolicyResolver(new ObjectMapper(), productOfferingApiClient,
				productSpecificationApiClient, quoteApiClient, organizationResolver,
				new SpecificationGraphResolver(generalProperties, productSpecificationApiClient,
						serviceSpecificationApiClient));
	}

	private static Stream<Arguments> incompleteSpecifications() {
		return Stream.of(
				Arguments.of("no characteristics at all - the shape of a composed specification",
						new ProductSpecificationVO().id(SPEC_ID)),
				Arguments.of("empty characteristics list",
						new ProductSpecificationVO().id(SPEC_ID).productSpecCharacteristic(List.of())),
				Arguments.of("a characteristic without a valueType",
						new ProductSpecificationVO().id(SPEC_ID)
								.productSpecCharacteristic(List.of(new ProductSpecificationCharacteristicVO()
										.id("someCharacteristic")))),
				Arguments.of("a policy characteristic without values",
						new ProductSpecificationVO().id(SPEC_ID)
								.productSpecCharacteristic(List.of(new ProductSpecificationCharacteristicVO()
										.valueType(AUTHORIZATION_POLICY)))),
				Arguments.of("a policy characteristic with an empty value list",
						new ProductSpecificationVO().id(SPEC_ID)
								.productSpecCharacteristic(List.of(new ProductSpecificationCharacteristicVO()
										.valueType(AUTHORIZATION_POLICY)
										.productSpecCharacteristicValue(List.of())))),
				Arguments.of("a policy characteristic with a null value",
						new ProductSpecificationVO().id(SPEC_ID)
								.productSpecCharacteristic(List.of(new ProductSpecificationCharacteristicVO()
										.valueType(AUTHORIZATION_POLICY)
										.productSpecCharacteristicValue(
												List.of(new CharacteristicValueSpecificationVO()))))));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("incompleteSpecifications")
	void getAuthorizationPolicy_toleratesIncompleteSpecification(String description,
			ProductSpecificationVO specification) {
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specification);

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();

		assertNotNull(configs, "The resolution should not complete empty.");
		assertEquals(1, configs.size(), "The offering should have been resolved.");
		assertEquals(List.of(), configs.get(0).policies(), "No policy should have been resolved.");
	}

	@Test
	void getAuthorizationPolicy_readsPolicyFromSingleValue() {
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID)));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();

		assertNotNull(configs);
		assertEquals(1, configs.get(0).policies().size(), "The single policy object should have been read.");
		assertEquals(POLICY_ID, configs.get(0).policies().get(0).policy().get("odrl:uid"));
	}

	@Test
	void getAuthorizationPolicy_readsPolicyFromValueArray() {
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specificationWithPolicyValue(List.of(Map.of("odrl:uid", POLICY_ID),
				Map.of("odrl:uid", POLICY_ID + "-2"))));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();

		assertNotNull(configs);
		assertEquals(2, configs.get(0).policies().size(), "Both policies of the array should have been read.");
	}

	@Test
	void getAuthorizationPolicy_bundleOfferingDoesNotAbortTheOrder() {
		// a bundled offering carries no productSpecification of its own
		mockOffer(new ProductOfferingVO().id(OFFER_ID).isBundle(true));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();

		assertNotNull(configs, "A bundle offering must not abort the resolution.");
		assertEquals(1, configs.size());
		assertEquals(List.of(), configs.get(0).policies());
	}

	@Test
	void getAuthorizationPolicy_orderWithoutItemsResolvesToEmptyList() {
		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(new ProductOrderVO().id("urn:ngsi-ld:product-order:order"))
				.block();

		assertNotNull(configs, "An order without items must not complete empty.");
		assertEquals(List.of(), configs);
	}

	@Test
	void getAuthorizationPolicy_itemWithoutOfferingIsSkipped() {
		ProductOrderVO order = new ProductOrderVO()
				.id("urn:ngsi-ld:product-order:order")
				.productOrderItem(List.of(new ProductOrderItemVO().action(OrderItemActionTypeVO.ADD)));

		List<PolicyResolver.PolicyConfig> configs = policyResolver.getAuthorizationPolicy(order).block();

		assertNotNull(configs);
		assertEquals(List.of(), configs);
	}

	@Test
	void getAuthorizationPolicy_notAcceptedQuoteResolvesToEmptyList() {
		mockQuote(new QuoteVO().id(QUOTE_ID).state(QuoteStateTypeVO.IN_PROGRESS));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithQuote())
				.block();

		assertNotNull(configs, "A quote that is not accepted must not abort the resolution.");
		assertEquals(List.of(), configs);
	}

	@Test
	void getAuthorizationPolicy_acceptedQuoteWithoutItemsResolvesToEmptyList() {
		mockQuote(new QuoteVO().id(QUOTE_ID).state(QuoteStateTypeVO.ACCEPTED));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithQuote())
				.block();

		assertNotNull(configs, "An accepted quote without items must not abort the resolution.");
		assertEquals(List.of(), configs);
	}

	@Test
	void getAuthorizationPolicy_quoteItemWithoutStateIsSkipped() {
		mockQuote(new QuoteVO()
				.id(QUOTE_ID)
				.state(QuoteStateTypeVO.ACCEPTED)
				.quoteItem(List.of(new QuoteItemVO().action(QUOTE_DELETE_ACTION))));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithQuote())
				.block();

		assertNotNull(configs);
		assertEquals(List.of(), configs);
	}

	@Test
	void getAuthorizationPolicy_readsPolicyFromAcceptedQuoteItem() {
		mockQuote(new QuoteVO()
				.id(QUOTE_ID)
				.state(QuoteStateTypeVO.ACCEPTED)
				.quoteItem(List.of(new QuoteItemVO()
						.state(QuoteStateTypeVO.ACCEPTED.getValue())
						.action("add")
						.productOffering(new org.fiware.iam.tmforum.quote.model.ProductOfferingRefVO().id(OFFER_ID)))));
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID)));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithQuote())
				.block();

		assertNotNull(configs);
		assertEquals(1, configs.size());
		assertEquals(POLICY_ID, configs.get(0).policies().get(0).policy().get("odrl:uid"));
	}

	@Test
	void getAuthorizationPolicy_unresolvableProviderFailsTheResolution() {
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		ProductSpecificationVO specification = specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID))
				.relatedParty(List.of(new org.fiware.iam.tmforum.productcatalog.model.RelatedPartyVO()
						.id(PROVIDER_ORG_ID)
						.role("provider")));
		mockSpecification(specification);
		when(organizationResolver.hasProviderRole("provider")).thenReturn(true);
		// the provider's contract-management cannot be resolved
		when(organizationResolver.getContractManagement(any(String.class))).thenReturn(Mono.empty());

		TMForumException exception = assertThrows(TMForumException.class,
				() -> policyResolver.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD)).block(),
				"A referenced provider that cannot be resolved must fail the resolution.");
		assertEquals(true, exception.getMessage().contains(PROVIDER_ORG_ID),
				"The message should name the provider that could not be resolved.");
		assertEquals(true, exception.getMessage().contains(SPEC_ID),
				"The message should name the specification holding the reference.");
	}

	@Test
	void getAuthorizationPolicy_unreadableOfferingFailsTheResolution() {
		when(productOfferingApiClient.retrieveProductOffering(eq(OFFER_ID), any())).thenReturn(Mono.empty());

		TMForumException exception = assertThrows(TMForumException.class,
				() -> policyResolver.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD)).block(),
				"A referenced offering that cannot be read must fail the resolution.");
		assertEquals(true, exception.getMessage().contains(OFFER_ID),
				"The message should name the offering that could not be resolved.");
	}

	@Test
	void getAuthorizationPolicy_offeringWithoutBodyFailsTheResolution() {
		when(productOfferingApiClient.retrieveProductOffering(eq(OFFER_ID), any()))
				.thenReturn(Mono.just(HttpResponse.ok()));

		assertThrows(TMForumException.class,
				() -> policyResolver.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD)).block(),
				"An offering response without a body must fail the resolution.");
	}

	@Test
	void getAuthorizationPolicy_unreadableSpecificationFailsTheResolution() {
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		when(productSpecificationApiClient.retrieveProductSpecification(eq(SPEC_ID), any())).thenReturn(Mono.empty());

		TMForumException exception = assertThrows(TMForumException.class,
				() -> policyResolver.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD)).block(),
				"A referenced specification that cannot be read must fail the resolution.");
		assertEquals(true, exception.getMessage().contains(SPEC_ID),
				"The message should name the specification that could not be resolved.");
	}

	@Test
	void getAuthorizationPolicy_unreadableQuoteFailsTheResolution() {
		when(quoteApiClient.retrieveQuote(eq(QUOTE_ID), any())).thenReturn(Mono.empty());

		TMForumException exception = assertThrows(TMForumException.class,
				() -> policyResolver.getAuthorizationPolicy(orderWithQuote()).block(),
				"A referenced quote that cannot be read must fail the resolution.");
		assertEquals(true, exception.getMessage().contains(QUOTE_ID),
				"The message should name the quote that could not be resolved.");
	}

	@Test
	void getAuthorizationPolicy_resolvesTheProvidersContractManagement() {
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		ProductSpecificationVO specification = specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID))
				.relatedParty(List.of(new org.fiware.iam.tmforum.productcatalog.model.RelatedPartyVO()
						.id(PROVIDER_ORG_ID)
						.role("provider")));
		mockSpecification(specification);
		when(organizationResolver.hasProviderRole("provider")).thenReturn(true);
		when(organizationResolver.getContractManagement(any(String.class)))
				.thenReturn(Mono.just(new ContractManagement(true)));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();

		assertNotNull(configs);
		assertEquals(1, configs.get(0).policies().size());
		assertEquals(true, configs.get(0).contractManagement().isLocal());
	}

	private static final String REMOTE_CM_ADDRESS = "https://cm.provider.org";

	/** A specification of the provider, with the policy and, when given, the characteristic that says where it is installed. */
	private void mockProviderSpecification(String target) {
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		ProductSpecificationVO specification = specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID))
				.relatedParty(List.of(new org.fiware.iam.tmforum.productcatalog.model.RelatedPartyVO()
						.id(PROVIDER_ORG_ID)
						.role("provider")));
		if (target != null) {
			List<ProductSpecificationCharacteristicVO> characteristics = new java.util.ArrayList<>(specification.getProductSpecCharacteristic());
			characteristics.add(new ProductSpecificationCharacteristicVO()
					.valueType(SpecificationGraphResolver.CONTRACT_MANAGEMENT_TARGET)
					.productSpecCharacteristicValue(List.of(new CharacteristicValueSpecificationVO().value(target))));
			specification.productSpecCharacteristic(characteristics);
		}
		mockSpecification(specification);
		when(organizationResolver.hasProviderRole("provider")).thenReturn(true);
	}

	private void providerHasRemoteContractManagement(boolean remote) {
		ContractManagement management = remote
				? new ContractManagement(false, REMOTE_CM_ADDRESS, "client", java.util.Set.of("scope"))
				: new ContractManagement(true);
		when(organizationResolver.getContractManagement(any(String.class))).thenReturn(Mono.just(management));
	}

	private PolicyResolver.PolicyConfig resolvedConfig() {
		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();
		assertNotNull(configs);
		assertEquals(1, configs.size());
		return configs.get(0);
	}

	@Test
	void getAuthorizationPolicy_withoutTheTargetCharacteristicTheProviderDecides() {
		mockProviderSpecification(null);
		providerHasRemoteContractManagement(true);

		assertEquals(false, resolvedConfig().contractManagement().isLocal());
	}

	@Test
	void getAuthorizationPolicy_localTargetStaysWithThisContractManagementWhateverTheProviderDeclares() {
		mockProviderSpecification("local");
		providerHasRemoteContractManagement(true);

		assertEquals(true, resolvedConfig().contractManagement().isLocal());
	}

	@Test
	void getAuthorizationPolicy_remoteTargetGoesToTheContractManagementOfTheProvider() {
		mockProviderSpecification("Remote");
		providerHasRemoteContractManagement(true);

		PolicyResolver.PolicyConfig config = resolvedConfig();

		assertEquals(false, config.contractManagement().isLocal());
		assertEquals(REMOTE_CM_ADDRESS, config.contractManagement().getAddress());
	}

	@Test
	void getAuthorizationPolicy_remoteTargetWithoutRemoteContractManagementFailsTheResolution() {
		mockProviderSpecification("remote");
		providerHasRemoteContractManagement(false);

		TMForumException exception = assertThrows(TMForumException.class,
				() -> policyResolver.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD)).block());

		assertEquals(FailureReason.REMOTE_CONTRACT_MANAGEMENT_MISSING, exception.getReason());
		assertEquals(true, exception.getMessage().contains(SPEC_ID));
	}

	@Test
	void getAuthorizationPolicy_localTargetStillRefusesConflictingProviders() {
		generalProperties.setEnableSpecificationComposition(true);
		when(organizationResolver.hasProviderRole(PROVIDER_ROLE)).thenReturn(true);
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		ProductSpecificationVO specification = specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID))
				.serviceSpecification(List.of(new ServiceSpecificationRefVO().id(SERVICE_ID)))
				.relatedParty(List.of(new org.fiware.iam.tmforum.productcatalog.model.RelatedPartyVO()
						.id(PROVIDER_ORG_ID)
						.role(PROVIDER_ROLE)));
		List<ProductSpecificationCharacteristicVO> characteristics = new java.util.ArrayList<>(specification.getProductSpecCharacteristic());
		characteristics.add(new ProductSpecificationCharacteristicVO()
				.valueType(SpecificationGraphResolver.CONTRACT_MANAGEMENT_TARGET)
				.productSpecCharacteristicValue(List.of(new CharacteristicValueSpecificationVO().value("local"))));
		mockSpecification(specification.productSpecCharacteristic(characteristics));
		mockService(serviceWithPolicy(SERVICE_POLICY_ID)
				.relatedParty(List.of(new org.fiware.iam.tmforum.servicecatalog.model.RelatedPartyVO()
						.id(SERVICE_PROVIDER_ORG_ID)
						.role(PROVIDER_ROLE))));

		TMForumException exception = assertThrows(TMForumException.class,
				() -> policyResolver.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD)).block());

		assertEquals(FailureReason.CONFLICTING_PROVIDERS, exception.getReason());
	}

	@Test
	void getAuthorizationPolicy_aTargetThatIsNotKnownLeavesItToTheProvider() {
		mockProviderSpecification("elsewhere");
		providerHasRemoteContractManagement(true);

		assertEquals(false, resolvedConfig().contractManagement().isLocal());
	}

	@Test
	void getAuthorizationPolicy_compositionDisabled_ignoresTheServicePolicy() {
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID))
				.serviceSpecification(List.of(new ServiceSpecificationRefVO().id(SERVICE_ID))));
		mockService(serviceWithPolicy(SERVICE_POLICY_ID));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();

		assertNotNull(configs);
		assertEquals(1, configs.get(0).policies().size(), "Only the product policy should be resolved.");
		assertEquals(POLICY_ID, configs.get(0).policies().get(0).policy().get("odrl:uid"));
	}

	@Test
	void getAuthorizationPolicy_unionsTheProductAndServicePolicies() {
		generalProperties.setEnableSpecificationComposition(true);
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID))
				.serviceSpecification(List.of(new ServiceSpecificationRefVO().id(SERVICE_ID))));
		mockService(serviceWithPolicy(SERVICE_POLICY_ID));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();

		assertNotNull(configs);
		List<String> uids = configs.get(0).policies().stream().map(entry -> (String) entry.policy().get("odrl:uid")).toList();
		assertEquals(List.of(POLICY_ID, SERVICE_POLICY_ID), uids,
				"The product policy and the service policy should both be applied.");
	}

	@Test
	void getAuthorizationPolicy_readsThePolicyOfAServiceOnlyComposition() {
		generalProperties.setEnableSpecificationComposition(true);
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		// the product delegates its whole configuration to the service - it has no characteristics at all
		mockSpecification(new ProductSpecificationVO()
				.id(SPEC_ID)
				.serviceSpecification(List.of(new ServiceSpecificationRefVO().id(SERVICE_ID))));
		mockService(serviceWithPolicy(SERVICE_POLICY_ID));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();

		assertNotNull(configs);
		assertEquals(1, configs.get(0).policies().size());
		assertEquals(SERVICE_POLICY_ID, configs.get(0).policies().get(0).policy().get("odrl:uid"));
	}

	@Test
	void getAuthorizationPolicy_deduplicatesAnIdenticalPolicy() {
		generalProperties.setEnableSpecificationComposition(true);
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID))
				.serviceSpecification(List.of(new ServiceSpecificationRefVO().id(SERVICE_ID))));
		// the service carries the very same policy - a shared service specification is normal
		mockService(serviceWithPolicy(POLICY_ID));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();

		assertNotNull(configs);
		assertEquals(1, configs.get(0).policies().size(), "The identical policy should be applied once.");
	}

	@Test
	void getAuthorizationPolicy_conflictingUidFailsTheResolution() {
		generalProperties.setEnableSpecificationComposition(true);
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID, "odrl:permission", "product"))
				.serviceSpecification(List.of(new ServiceSpecificationRefVO().id(SERVICE_ID))));
		// same uid, different content - the pap keys an installed policy by uid and could only keep one
		mockService(serviceWithPolicyValue(Map.of("odrl:uid", POLICY_ID, "odrl:permission", "service")));

		TMForumException exception = assertThrows(TMForumException.class,
				() -> policyResolver.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD)).block(),
				"Two different policies claiming one uid must not be installed.");
		assertEquals(true, exception.getMessage().contains(POLICY_ID),
				"The message should name the conflicting uid.");
		assertTrue(exception.getMessage().contains(
						placements(PolicyResolver.MAIN_POLICY_LABEL, PolicyResolver.MAIN_POLICY_LABEL)),
				"The message should name both placements of the uid: " + exception.getMessage());
	}

	private static String placements(String known, String conflicting) {
		return "(%s vs. %s)".formatted(known, conflicting);
	}

	@Test
	void getAuthorizationPolicy_conflictingProvidersFailTheResolution() {
		generalProperties.setEnableSpecificationComposition(true);
		when(organizationResolver.hasProviderRole(PROVIDER_ROLE)).thenReturn(true);
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID))
				.serviceSpecification(List.of(new ServiceSpecificationRefVO().id(SERVICE_ID)))
				.relatedParty(List.of(new org.fiware.iam.tmforum.productcatalog.model.RelatedPartyVO()
						.id(PROVIDER_ORG_ID)
						.role(PROVIDER_ROLE))));
		mockService(serviceWithPolicy(SERVICE_POLICY_ID)
				.relatedParty(List.of(new org.fiware.iam.tmforum.servicecatalog.model.RelatedPartyVO()
						.id(SERVICE_PROVIDER_ORG_ID)
						.role(PROVIDER_ROLE))));

		TMForumException exception = assertThrows(TMForumException.class,
				() -> policyResolver.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD)).block(),
				"A composition across two providers must not be activated.");
		assertEquals(true, exception.getMessage().contains(PROVIDER_ORG_ID)
						&& exception.getMessage().contains(SERVICE_PROVIDER_ORG_ID),
				"The message should name both providers.");
	}

	@Test
	void getAuthorizationPolicy_takesTheProviderDeclaredOnlyOnTheService() {
		generalProperties.setEnableSpecificationComposition(true);
		when(organizationResolver.hasProviderRole(PROVIDER_ROLE)).thenReturn(true);
		when(organizationResolver.getContractManagement(SERVICE_PROVIDER_ORG_ID))
				.thenReturn(Mono.just(new ContractManagement(true)));
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		// the product declares no provider, the service does
		mockSpecification(specificationWithPolicyValue(Map.of("odrl:uid", POLICY_ID))
				.serviceSpecification(List.of(new ServiceSpecificationRefVO().id(SERVICE_ID))));
		mockService(serviceWithPolicy(SERVICE_POLICY_ID)
				.relatedParty(List.of(new org.fiware.iam.tmforum.servicecatalog.model.RelatedPartyVO()
						.id(SERVICE_PROVIDER_ORG_ID)
						.role(PROVIDER_ROLE))));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();

		assertNotNull(configs);
		assertEquals(2, configs.get(0).policies().size());
		verify(organizationResolver).getContractManagement(SERVICE_PROVIDER_ORG_ID);
	}

	private static Map<String, Object> serviceEntry(Object serviceId, Object policy) {
		// HashMap, because Map.of rejects the null values some invalid entries carry
		Map<String, Object> entry = new HashMap<>();
		entry.put(SERVICE_ID_KEY, serviceId);
		entry.put(SERVICE_POLICY_KEY, policy);
		return entry;
	}

	private static Stream<Arguments> validPolicyValues() {
		return Stream.of(
				Arguments.of("a plain policy belongs to the main policy set",
						PLAIN_POLICY,
						List.of(new ServicePolicy(null, PLAIN_POLICY))),
				Arguments.of("a service entry is unwrapped and keeps its service",
						serviceEntry(PAP_SERVICE_ID, SERVICE_POLICY),
						List.of(new ServicePolicy(PAP_SERVICE_ID, SERVICE_POLICY))),
				Arguments.of("plain policies and service entries mix in one characteristic",
						List.of(PLAIN_POLICY, serviceEntry(PAP_SERVICE_ID, SERVICE_POLICY)),
						List.of(new ServicePolicy(null, PLAIN_POLICY), new ServicePolicy(PAP_SERVICE_ID, SERVICE_POLICY))));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("validPolicyValues")
	void getAuthorizationPolicy_readsServiceEntries(String description, Object value, List<ServicePolicy> expected) {
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specificationWithPolicyValue(value));

		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();

		assertNotNull(configs);
		assertEquals(expected, configs.get(0).policies());
	}

	private static Stream<Arguments> invalidServiceEntries() {
		return Stream.of(
				Arguments.of("without policy", Map.of(SERVICE_ID_KEY, PAP_SERVICE_ID)),
				Arguments.of("with a policy that is no object", serviceEntry(PAP_SERVICE_ID, POLICY_ID)),
				Arguments.of("with a null serviceId", serviceEntry(null, SERVICE_POLICY)),
				Arguments.of("with a blank serviceId", serviceEntry(" ", SERVICE_POLICY)),
				Arguments.of("with a non-string serviceId", serviceEntry(42, SERVICE_POLICY)),
				// servicePolicy.json sets additionalProperties: false, the resolver rejects the same entries
				Arguments.of("with an unknown key", entryWith(SERVICE_ID_KEY, PAP_SERVICE_ID,
						SERVICE_POLICY_KEY, SERVICE_POLICY, "serviceid", OTHER_PAP_SERVICE_ID)));
	}

	private static Map<String, Object> entryWith(Object... keysAndValues) {
		Map<String, Object> entry = new HashMap<>();
		for (int i = 0; i < keysAndValues.length; i += 2) {
			entry.put((String) keysAndValues[i], keysAndValues[i + 1]);
		}
		return entry;
	}

	@ParameterizedTest(name = "a service entry {0} fails the resolution")
	@MethodSource("invalidServiceEntries")
	void getAuthorizationPolicy_invalidServiceEntryFailsTheResolution(String description, Map<String, Object> entry) {
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specificationWithPolicyValue(List.of(PLAIN_POLICY, entry)));

		TMForumException exception = assertThrows(TMForumException.class,
				() -> policyResolver.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD)).block());
		assertEquals(FailureReason.INVALID_SERVICE_POLICY, exception.getReason());
	}

	private static Stream<Arguments> composedServiceEntries() {
		return Stream.of(
				Arguments.of("the same entry in two parts is applied once",
						serviceEntry(PAP_SERVICE_ID, SERVICE_POLICY),
						serviceEntry(PAP_SERVICE_ID, SERVICE_POLICY),
						List.of(new ServicePolicy(PAP_SERVICE_ID, SERVICE_POLICY)), null, null),
				Arguments.of("the same uid under two services conflicts",
						serviceEntry(PAP_SERVICE_ID, SERVICE_POLICY),
						serviceEntry(OTHER_PAP_SERVICE_ID, SERVICE_POLICY),
						null, FailureReason.CONFLICTING_POLICIES, placements(PAP_SERVICE_ID, OTHER_PAP_SERVICE_ID)),
				Arguments.of("the same uid under a service and the main policy set conflicts",
						serviceEntry(PAP_SERVICE_ID, SERVICE_POLICY),
						SERVICE_POLICY,
						null, FailureReason.CONFLICTING_POLICIES,
						placements(PAP_SERVICE_ID, PolicyResolver.MAIN_POLICY_LABEL)));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("composedServiceEntries")
	void getAuthorizationPolicy_aggregatesServiceEntriesOfTheComposition(String description, Object productValue,
			Object serviceValue, List<ServicePolicy> expected, FailureReason expectedFailure, String expectedPlacements) {
		generalProperties.setEnableSpecificationComposition(true);
		mockOffer(new ProductOfferingVO().id(OFFER_ID).productSpecification(new ProductSpecificationRefVO().id(SPEC_ID)));
		mockSpecification(specificationWithPolicyValue(productValue)
				.serviceSpecification(List.of(new ServiceSpecificationRefVO().id(SERVICE_ID))));
		mockService(serviceWithPolicyValue(serviceValue));

		if (expectedFailure != null) {
			TMForumException exception = assertThrows(TMForumException.class,
					() -> policyResolver.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD)).block());
			assertEquals(expectedFailure, exception.getReason());
			assertTrue(exception.getMessage().contains(expectedPlacements),
					"The message should name both placements of the uid: " + exception.getMessage());
			return;
		}
		List<PolicyResolver.PolicyConfig> configs = policyResolver
				.getAuthorizationPolicy(orderWithItem(OrderItemActionTypeVO.ADD))
				.block();
		assertNotNull(configs);
		assertEquals(expected, configs.get(0).policies());
	}

	private ServiceSpecificationVO serviceWithPolicy(String policyId) {
		return serviceWithPolicyValue(Map.of("odrl:uid", policyId));
	}

	private ServiceSpecificationVO serviceWithPolicyValue(Object value) {
		return new ServiceSpecificationVO()
				.id(SERVICE_ID)
				.specCharacteristic(List.of(new CharacteristicSpecificationVO()
						.id(AUTHORIZATION_POLICY)
						.valueType(AUTHORIZATION_POLICY)
						.characteristicValueSpecification(List.of(
								new org.fiware.iam.tmforum.servicecatalog.model.CharacteristicValueSpecificationVO()
										.isDefault(true)
										.value(value)))));
	}

	private void mockService(ServiceSpecificationVO serviceSpecification) {
		when(serviceSpecificationApiClient.retrieveServiceSpecification(eq(SERVICE_ID), any()))
				.thenReturn(Mono.just(HttpResponse.ok(serviceSpecification)));
	}

	private ProductSpecificationVO specificationWithPolicyValue(Object value) {
		return new ProductSpecificationVO()
				.id(SPEC_ID)
				.productSpecCharacteristic(List.of(new ProductSpecificationCharacteristicVO()
						.id(AUTHORIZATION_POLICY)
						.valueType(AUTHORIZATION_POLICY)
						.productSpecCharacteristicValue(List.of(new CharacteristicValueSpecificationVO()
								.isDefault(true)
								.value(value)))));
	}

	private ProductOrderVO orderWithItem(OrderItemActionTypeVO action) {
		return new ProductOrderVO()
				.id("urn:ngsi-ld:product-order:order")
				.productOrderItem(List.of(new ProductOrderItemVO()
						.action(action)
						.productOffering(new ProductOfferingRefVO().id(OFFER_ID))));
	}

	private ProductOrderVO orderWithQuote() {
		return new ProductOrderVO()
				.id("urn:ngsi-ld:product-order:order")
				.quote(List.of(new QuoteRefVO().id(QUOTE_ID)));
	}

	private void mockOffer(ProductOfferingVO offering) {
		when(productOfferingApiClient.retrieveProductOffering(eq(OFFER_ID), any()))
				.thenReturn(Mono.just(HttpResponse.ok(offering)));
	}

	private void mockQuote(QuoteVO quote) {
		when(quoteApiClient.retrieveQuote(eq(QUOTE_ID), any()))
				.thenReturn(Mono.just(HttpResponse.ok(quote)));
	}

	private void mockSpecification(ProductSpecificationVO specification) {
		when(productSpecificationApiClient.retrieveProductSpecification(eq(SPEC_ID), any()))
				.thenReturn(Mono.just(HttpResponse.ok(specification)));
	}
}
