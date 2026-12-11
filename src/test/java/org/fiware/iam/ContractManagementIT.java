package org.fiware.iam;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.micronaut.context.ApplicationContext;
import kong.unirest.*;
import kong.unirest.json.JSONArray;
import kong.unirest.json.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.Awaitility;
import org.fiware.iam.tmforum.agreement.model.AgreementItemTmfVO;
import org.fiware.iam.tmforum.agreement.model.AgreementTmfVO;
import org.fiware.iam.tmforum.agreement.model.ProductRefTmfVO;
import org.fiware.iam.tmforum.productorder.model.AgreementRefVO;
import org.fiware.iam.tmforum.productorder.model.ProductOrderVO;
import org.fiware.iam.tmforum.quote.model.QuoteStateTypeVO;
import org.fiware.iam.tmforum.quote.model.QuoteUpdateVO;
import org.fiware.iam.tmforum.quote.model.QuoteVO;
import org.fiware.rainbow.model.ContractAgreementVO;
import org.fiware.rainbow.model.NegotiationVO;
import org.junit.jupiter.api.*;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Slf4j
public abstract class ContractManagementIT {

    public static final String TEST_CONSUMER_DID = "did:web:bunnyinc.dsba.fiware.dev:did";
    public static final String TEST_MARKETPLACE_DID = "did:web:marketplace.io";
    public static final String TEST_PROVIDER_DID = "did:web:provider.io";
    public static final String TEST_SERVICE = "did:some:service";
    public static final String TEST_ENDPOINT = "https://the-service.org";
    public static final String TEST_POLICY_UID = "https://mp-operation.org/policy/common/type";
    public static final String TEST_POLICY = """
            {
              "@context": {
                "dc": "http://purl.org/dc/elements/1.1/",
                "dct": "http://purl.org/dc/terms/",
                "owl": "http://www.w3.org/2002/07/owl#",
                "odrl": "http://www.w3.org/ns/odrl/2/",
                "rdfs": "http://www.w3.org/2000/01/rdf-schema#",
                "skos": "http://www.w3.org/2004/02/skos/core#"
              },
              "@id": "%1$s",
              "odrl:uid": "%1$s",
              "@type": "odrl:Policy",
              "odrl:permission": {
                "odrl:assigner": {
                  "@id": "https://www.mp-operation.org/"
                },
                "odrl:target": {
                  "@type": "odrl:AssetCollection",
                  "odrl:source": "urn:asset",
                  "odrl:refinement": [
                    {
                      "@type": "odrl:Constraint",
                      "odrl:leftOperand": "ngsi-ld:entityType",
                      "odrl:operator": {
                        "@id": "odrl:eq"
                      },
                      "odrl:rightOperand": "K8SCluster"
                    }
                  ]
                },
                "odrl:assignee": {
                  "@type": "odrl:PartyCollection",
                  "odrl:source": "urn:user",
                  "odrl:refinement": {
                    "@type": "odrl:LogicalConstraint",
                    "odrl:and": [
                      {
                        "@type": "odrl:Constraint",
                        "odrl:leftOperand": {
                          "@id": "vc:role"
                        },
                        "odrl:operator": {
                          "@id": "odrl:hasPart"
                        },
                        "odrl:rightOperand": {
                          "@value": "OPERATOR",
                          "@type": "xsd:string"
                        }
                      },
                      {
                        "@type": "odrl:Constraint",
                        "odrl:leftOperand": {
                          "@id": "vc:type"
                        },
                        "odrl:operator": {
                          "@id": "odrl:hasPart"
                        },
                        "odrl:rightOperand": {
                          "@value": "OperatorCredential",
                          "@type": "xsd:string"
                        }
                      }
                    ]
                  }
                },
                "odrl:action": {
                  "@id": "odrl:use"
                }
              }
            }""".formatted(TEST_POLICY_UID);
    // a characteristic element that places the policy under a PAP service
    private static final String SERVICE_POLICY_ENTRY_TEMPLATE = "{\"serviceId\": \"%s\", \"policy\": %s}";
    // CM stores each order's copy of a policy under "<policy uid>-<order id>"
    private static final String ORDER_POLICY_UID_TEMPLATE = "%s-%s";
    private static final String SERVICE_ID_PREFIX = "it-service-";
    // the TM Forum API redelivers a failed event forever and each delivery re-grants at the TIL; giving such an order
    // its own consumer keeps those grants away from the issuers other tests assert on
    private static final String FAILING_ORDER_CONSUMER_DID_PREFIX = "did:web:failing-order-consumer-";
    private static final String PAP_SERVICE_PATH = "/service";
    private static final String PAP_SERVICE_BODY_TEMPLATE = "{\"id\": \"%s\"}";
    private static final String UID_PARAM = "uid";
    private static final String SERVICE_ID_PARAM = "serviceId";
    // the PAP looks policies up by uid across the main path and all services
    private static final String PAP_POLICY_LOOKUP_PATH = "/policy/odrl/{" + UID_PARAM + "}";
    private static final String PAP_SERVICE_POLICY_PATH = "/service/{" + SERVICE_ID_PARAM + "}/policy/odrl/{" + UID_PARAM + "}";
    private static final long POLICY_TIMEOUT_MINUTES = 1;
    // how long a policy that must survive a stop is watched after the stop was processed
    private static final long POLICY_RETAINED_SECONDS = 10;
    public final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    protected final TestConfiguration testConfiguration;

    // required to parse date time strings to instants
    @BeforeAll
    public static void configureUnirest() {
        ObjectMapper objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        Unirest.config().setObjectMapper(new kong.unirest.ObjectMapper() {
            private final ObjectMapper mapper = objectMapper;

            @Override
            public <T> T readValue(String value, Class<T> valueType) {
                try {
                    return mapper.readValue(value, valueType);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }

            @Override
            public String writeValue(Object value) {
                try {
                    return mapper.writeValueAsString(value);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        });
    }

    @BeforeEach
    public void cleanUpAndWait() {

        log.info("Cleanup til: {}", testConfiguration.getTilHost());
        Unirest.delete(testConfiguration.getTilHost() + "/issuer/" + TEST_CONSUMER_DID).asString();
        log.info("Cleanup policies: {}", testConfiguration.getOdrlPapHost());
        getPolicies()
                .stream()
                .map(p -> p.get("id"))
                .forEach(id -> {
                    HttpResponse<String> result = Unirest.delete(testConfiguration.getOdrlPapHost() + "/policy/" + id).asString();
                    log.info("Clean up result for {} is {}", id, result.getStatus());
                });

        contractManagementHealthy();
    }

    protected ContractManagementIT(com.fasterxml.jackson.databind.ObjectMapper objectMapper, TestConfiguration testConfiguration) {
        this.objectMapper = objectMapper;
        this.testConfiguration = testConfiguration;
    }

    /**
     * Checks if the contract management is running and healthy
     */
    public abstract void contractManagementHealthy();

    /**
     * Is rainbow enabled and should its results be checked?
     */
    public abstract boolean rainbowEnabled();

    @DisplayName("Test Happy Path")
    @Test
    public void testCreateProductOrder() {

        String providerOrganizationID = createProviderOrganization();
        String consumerOrganizationId = createConsumerOrganization();
        String offeringId = createTestOffer(Optional.empty(), providerOrganizationID);
        String productOrder = orderProduct(offeringId, consumerOrganizationId);
        completeProductOrder(productOrder);

        if (rainbowEnabled()) {
            assertAgreementCreated(TEST_CONSUMER_DID, TEST_MARKETPLACE_DID, TEST_ENDPOINT);
            assertAgreementReferenced(productOrder);
        }
        assertTilEntry(TEST_CONSUMER_DID, "MyCredential", TEST_SERVICE, Set.of("Consumer", "Admin"));
        Awaitility.await("The policy should have been created.")
                .atMost(1, TimeUnit.MINUTES)
                .until(() -> getPolicies().size() == 1);
    }

    @DisplayName("Test Happy Path no policy")
    @Test
    public void testCreateProductOrderNoPolicy() {

        String providerOrganizationID = createProviderOrganization();
        String consumerOrganizationId = createConsumerOrganization();
        String offeringId = createTestOfferWithoutPolicy(Optional.empty(), providerOrganizationID);
        String productOrder = orderProduct(offeringId, consumerOrganizationId);
        completeProductOrder(productOrder);

        if (rainbowEnabled()) {
            assertAgreementCreated(TEST_CONSUMER_DID, TEST_MARKETPLACE_DID, TEST_ENDPOINT);
            assertAgreementReferenced(productOrder);
        }
        assertTilEntry(TEST_CONSUMER_DID, "MyCredential", TEST_SERVICE, Set.of("Consumer", "Admin"));

        assertEquals(0, getPolicies().size(), "The policy should have been created.");
    }

    @DisplayName("A service-scoped policy is created under its service and deleted when the order stops.")
    @Test
    public void testServicePolicyCreatedAndDeleted() {
        String serviceId = createPapService();
        String providerOrganizationID = createProviderOrganization();
        String consumerOrganizationId = createConsumerOrganization();
        String productSpecId = createProductSpec(providerOrganizationID, servicePolicyEntry(serviceId));
        String productOrder = orderProduct(createTestOfferForSpec(Optional.empty(), productSpecId), consumerOrganizationId);
        completeProductOrder(productOrder);
        String orderPolicyUid = orderPolicyUid(productOrder);

        Awaitility.await("The policy should have been created under the service.")
                .atMost(POLICY_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                .until(() -> papServicePolicyStatus(serviceId, orderPolicyUid) == HttpStatus.OK);

        changeStateProductOrder(productOrder);
        Awaitility.await("The policy should have been deleted when the order stopped.")
                .atMost(POLICY_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                .until(() -> papPolicyStatus(orderPolicyUid) == HttpStatus.NOT_FOUND);
    }

    @DisplayName("No policy is created for a service that does not exist at the PAP.")
    @Test
    public void testServicePolicyForMissingServiceNotCreated() {
        // never created at the PAP
        String serviceId = SERVICE_ID_PREFIX + UUID.randomUUID();
        String consumerDid = FAILING_ORDER_CONSUMER_DID_PREFIX + UUID.randomUUID();
        String providerOrganizationID = createProviderOrganization();
        String consumerOrganizationId = createConsumerOrganization(consumerDid);
        String productSpecId = createProductSpec(providerOrganizationID, servicePolicyEntry(serviceId));
        String productOrder = orderProduct(createTestOfferForSpec(Optional.empty(), productSpecId), consumerOrganizationId);
        completeProductOrder(productOrder);

        // the TIL handler runs alongside the PAP handler, so its grant shows the order was handled
        assertTilEntry(consumerDid, "MyCredential", TEST_SERVICE, Set.of("Consumer", "Admin"));
        // the unscoped lookup also finds a policy stored under the missing service
        String orderPolicyUid = orderPolicyUid(productOrder);
        Awaitility.await("No policy should have been created for the missing service.")
                .during(POLICY_RETAINED_SECONDS, TimeUnit.SECONDS)
                .atMost(POLICY_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                .until(() -> papPolicyStatus(orderPolicyUid) == HttpStatus.NOT_FOUND);
    }

    @DisplayName("A policy moved to another service in the catalog stays under its original service when the order stops.")
    @Test
    public void testServicePolicyMovedToOtherServiceIsRetained() {
        String createdUnder = createPapService();
        String movedTo = createPapService();
        String consumerDid = FAILING_ORDER_CONSUMER_DID_PREFIX + UUID.randomUUID();
        String providerOrganizationID = createProviderOrganization();
        String consumerOrganizationId = createConsumerOrganization(consumerDid);
        String productSpecId = createProductSpec(providerOrganizationID, servicePolicyEntry(createdUnder));
        String productOrder = orderProduct(createTestOfferForSpec(Optional.empty(), productSpecId), consumerOrganizationId);
        completeProductOrder(productOrder);
        String orderPolicyUid = orderPolicyUid(productOrder);

        Awaitility.await("The policy should have been created under the first service.")
                .atMost(POLICY_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                .until(() -> papServicePolicyStatus(createdUnder, orderPolicyUid) == HttpStatus.OK);
        assertTilEntry(consumerDid, "MyCredential", TEST_SERVICE, Set.of("Consumer", "Admin"));

        updateProductSpec(productSpecId, providerOrganizationID, servicePolicyEntry(movedTo));
        changeStateProductOrder(productOrder);

        // the TIL handler runs alongside the PAP handler, so its revocation shows the stop was handled
        Awaitility.await("The stop should have been handled.")
                .atMost(POLICY_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                .until(() -> tilCredentialsRevoked(consumerDid));
        try {
            // the PAP ignores a delete under a service the policy does not belong to
            Awaitility.await("The policy should still exist under the first service.")
                    .during(POLICY_RETAINED_SECONDS, TimeUnit.SECONDS)
                    .atMost(POLICY_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                    .until(() -> papPolicyStatus(orderPolicyUid) == HttpStatus.OK
                            && papServicePolicyStatus(createdUnder, orderPolicyUid) == HttpStatus.OK);
        } finally {
            // the leftover would stay at the shared PAP and make every redelivery of the stop fail
            deletePapServicePolicy(createdUnder, orderPolicyUid);
        }
        Awaitility.await("The leftover policy should have been removed.")
                .atMost(POLICY_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                .until(() -> papPolicyStatus(orderPolicyUid) == HttpStatus.NOT_FOUND);
    }

    @DisplayName("Test Contract Negotiation with Rainbow.")
    @Test
    public void testContractNegotiation() {
        if (!rainbowEnabled()) {
            fail("DSP Contract negotiation requires rainbow to be enabled.");
        }

        String providerOrganizationID = createProviderOrganization();
        String consumerOrganizationId = createConsumerOrganization();
        String priceId = createPrice();
        String offeringId = createTestOffer(Optional.of(priceId), providerOrganizationID);

        // state requested
        String quoteId = createQuote(consumerOrganizationId, offeringId, priceId);

        Awaitility.await()
                .alias("Quote was not properly updated.")
                .atMost(2, TimeUnit.MINUTES)
                .until(() -> getQuote(quoteId).getExternalId() != null && !getQuote(quoteId).getExternalId().isEmpty());

        QuoteVO theCreatedQuote = getQuote(quoteId);

        assertNegotiationInState(theCreatedQuote.getExternalId(), "dspace:REQUESTED");

        // state offered
        changeQuoteState(quoteId, "approved");

        Awaitility.await()
                .alias("Negotiation state should be OFFERED.")
                .atMost(1, TimeUnit.MINUTES)
                .untilAsserted(() -> assertNegotiationInState(theCreatedQuote.getExternalId(), "dspace:OFFERED"));

        // state accepted
        changeQuoteAndItemState(quoteId, QuoteStateTypeVO.ACCEPTED, "accepted");
        // ACCEPTED only happens implicitly, since the provider takes the "ACCEPTED", validates it and sets it to "AGREED"
        Awaitility.await()
                .alias("Negotiation state should be AGREED.")
                .atMost(1, TimeUnit.MINUTES)
                .untilAsserted(() -> assertNegotiationInState(theCreatedQuote.getExternalId(), "dspace:AGREED"));
        // TODO: ->"create agreement"
        // state verified
        String orderId = orderProductWithQuote(consumerOrganizationId, quoteId);
        Awaitility.await()
                .alias("Negotiation state should be VERIFIED.")
                .atMost(1, TimeUnit.MINUTES)
                .untilAsserted(() -> assertNegotiationInState(theCreatedQuote.getExternalId(), "dspace:VERIFIED"));

        // state finalized
        completeProductOrder(orderId);
        Awaitility.await()
                .alias("Negotiation state should be FINALIZED.")
                .atMost(1, TimeUnit.MINUTES)
                .untilAsserted(() -> assertNegotiationInState(theCreatedQuote.getExternalId(), "dspace:FINALIZED"));

        assertAgreementCreated(TEST_CONSUMER_DID, TEST_MARKETPLACE_DID, TEST_ENDPOINT);
        assertAgreementReferenced(orderId);
        assertTilEntry(TEST_CONSUMER_DID, "MyCredential", TEST_SERVICE, Set.of("Consumer", "Admin"));

        assertEquals(1, getPolicies().size(), "The policy should have been created.");
    }


    private void assertTilEntry(String expectedDid, String expectedCredentialsType, String expectedService, Set<String> expectedValues) {
        JSONObject tilConfig = Awaitility.await()
                .atMost(1, TimeUnit.MINUTES)
                .until(() -> getTrustedIssuersListEntry(expectedDid), Optional::isPresent)
                .get();

        assertEquals(expectedDid, tilConfig.getString("did"), "Trusted Issuer should be properly properly configured");

        JSONArray credentials = tilConfig.getJSONArray("credentials");
        assertNotNull(credentials, "No credentials entry was included in the TIL Config.");
        assertEquals(1, credentials.length(), "Exactly one credential should be included in the config.");

        JSONObject credential = credentials.getJSONObject(0);
        assertEquals(expectedCredentialsType, credential.getString("credentialsType"), "Correct credentials type should have been configured.");

        JSONArray claims = credential.getJSONArray("claims");
        assertEquals(1, claims.length(), "Exactly one claim should be configured.");

        JSONObject claim = claims.getJSONObject(0);
        assertEquals(expectedService, claim.getString("name"), "The ordered service should have been included.");
        assertEquals(expectedValues, Set.of(claim.getJSONArray("allowedValues").toList().toArray()), "The requested roles should have been configured.");
    }

    @BeforeEach
    public void waitTilReady() throws Exception {
        Awaitility.await().atMost(5, TimeUnit.MINUTES).until(this::trustedIssuersListServiceReady);
    }

    private boolean trustedIssuersListServiceReady() {
        try {
            return Optional.ofNullable(Unirest.get(testConfiguration.getTilHost() + "/v4/issuers/")
                            .asJson())
                    .filter(HttpResponse::isSuccess)
                    .isPresent();
        } catch (UnirestException e) {
            return false;
        }
    }

    private Optional<JSONObject> getTrustedIssuersListEntry(String did) {
        try {
            return Optional.ofNullable(Unirest.get(testConfiguration.getTilHost() + "/issuer/" + did)
                            .asJson())
                    .filter(HttpResponse::isSuccess)
                    .map(HttpResponse::getBody)
                    .map(JsonNode::getObject);
        } catch (UnirestException e) {
            return Optional.empty();
        }
    }

    private void assertNegotiationInState(String providerId, String expectedState) {
        HttpResponse<NegotiationVO> response = Unirest.get(testConfiguration.getProviderRainbowHost() + "/negotiations/" + providerId)
                .asObject(NegotiationVO.class);
        assertTrue(response.isSuccess(), "The negotiation should have been successfully returned.");
        assertEquals(expectedState, response.getBody().getDspaceColonState(), String.format("The negotiation should be in state %s.", expectedState));
    }

    private void assertAgreementCreated(String consumerId, String providerId, String target) {

        Awaitility.await().alias("The agreement was not created.").atMost(30, TimeUnit.SECONDS).untilAsserted(() -> {
                    boolean match = getAgreements().stream()
                            .anyMatch(agreementVO ->
                                    agreementVO.getConsumerParticipantId().equals("urn:" + consumerId)
                                            && agreementVO.getProviderParticipantId().equals("urn:" + providerId)
                                            && agreementVO.getAgreementContent().getOdrlColonTarget().equals(target));
                    assertTrue(match, "No agreement found.");
                }
        );
    }


    /**
     * Asserts that the completed order is linked to an agreement which is about that very order.
     *
     * <p>The agreement is written by the TM Forum handler from the completed order, independent of a
     * DSP negotiation - so it is not asserted to carry a {@code Data-Space-Protocol-Agreement-Id}:
     * an order concluded without a negotiation has no such id.
     */
    private void assertAgreementReferenced(String orderId) {
        Awaitility.await()
                .alias("The agreement was not referenced.")
                .atMost(1, TimeUnit.MINUTES).untilAsserted(() -> {
                            ProductOrderVO productOrderVO = getProductOrder(orderId);
                            assertNotNull(productOrderVO.getAgreement(), "An agreement should be linked to the order.");
                            assertTrue(
                                    productOrderVO.getAgreement()
                                            .stream()
                                            .map(AgreementRefVO::getId)
                                            .map(this::getTmfAgreement)
                                            .map(AgreementTmfVO::getAgreementItem)
                                            .filter(Objects::nonNull)
                                            .flatMap(List::stream)
                                            .map(AgreementItemTmfVO::getProduct)
                                            .filter(Objects::nonNull)
                                            .flatMap(List::stream)
                                            .map(ProductRefTmfVO::getId)
                                            .anyMatch(orderId::equals),
                                    "The linked agreement should be about the ordered product.");
                        }
                );
    }

    private QuoteVO getQuote(String quoteId) {
        HttpResponse<QuoteVO> response = Unirest.get(testConfiguration.getQuoteHost() + "/tmf-api/quote/v4/quote/" + quoteId)
                .asObject(QuoteVO.class);
        assertTrue(response.isSuccess(), "The quote should have been returned successfully.");
        return response.getBody();
    }

    private AgreementTmfVO getTmfAgreement(String agreementId) {
        HttpResponse<AgreementTmfVO> response = Unirest.get(testConfiguration.getAgreementHost() + "/tmf-api/agreementManagement/v4/agreement/" + agreementId).asObject(AgreementTmfVO.class);
        assertTrue(response.isSuccess(), "The agreement should have been returned successfully.");
        return response.getBody();
    }

    private void changeQuoteState(String quoteId, String state) {
        assertTrue(Unirest.patch(testConfiguration.getQuoteHost() + "/tmf-api/quote/v4/quote/" + quoteId)
                .header("Content-Type", "application/json")
                .body(String.format("{ \n" +
                        "    \"state\": \"%s\"     \n" +
                        "}", state))
                .asString()
                .isSuccess());

    }

    private void changeQuoteAndItemState(String quoteId, QuoteStateTypeVO quoteState, String itemState) {
        QuoteVO quoteVO = getQuote(quoteId)
                .state(quoteState);
        quoteVO.setQuoteItem(quoteVO.getQuoteItem().stream().map(qi -> qi.state(itemState)).toList());

        QuoteUpdateVO quoteUpdateVO = objectMapper.convertValue(quoteVO, QuoteUpdateVO.class);
        quoteUpdateVO.unknownProperties(null);

        assertTrue(Unirest.patch(testConfiguration.getQuoteHost() + "/tmf-api/quote/v4/quote/" + quoteId)
                .header("Content-Type", "application/json")
                .body(quoteUpdateVO)
                .asString()
                .isSuccess());

    }

    private String orderProduct(String productOfferingId, String organizationId) {
        return getResponseId(Unirest.post(testConfiguration.getProductOrderingManagementHost() + "/tmf-api/productOrderingManagement/v4/productOrder")
                .header("Content-Type", "application/json")
                .body(String.format("{\n" +
                        "    \"productOrderItem\": [\n" +
                        "        {\n" +
                        "            \"id\":\"order-item\",\n" +
                        "            \"action\": \"add\",\n" +
                        "            \"productOffering\": {\n" +
                        "                \"id\":\"%s\",\n" +
                        "                \"name\": \"Packet Delivery Premium Service\"\n" +
                        "            }\n" +
                        "        }\n" +
                        "    ],\n" +
                        "    \"relatedParty\": [\n" +
                        "        {\n" +
                        "            \"id\": \"%s\",\n" +
                        "            \"name\": \"BunnyInc\"\n" +
                        "        }\n" +
                        "    ]\n" +
                        "}", productOfferingId, organizationId))).get();
    }


    private String orderProductWithQuote(String organizationId, String quoteId) {
        return getResponseId(Unirest.post(testConfiguration.getProductOrderingManagementHost() + "/tmf-api/productOrderingManagement/v4/productOrder")
                .header("Content-Type", "application/json")
                .body(String.format("{\n" +
                        "    \"quote\": [\n" +
                        "       {\n" +
                        "          \"id\":\"%s\"\n" +
                        "       }\n" +
                        "    ],\n" +
                        "    \"relatedParty\": [\n" +
                        "        {\n" +
                        "            \"id\": \"%s\",\n" +
                        "            \"name\": \"BunnyInc\"\n" +
                        "        }\n" +
                        "    ]\n" +
                        "}", quoteId, organizationId))).get();
    }

    private String createPrice() {
        return getResponseId(Unirest.post(testConfiguration.getProductCatalogHost() + "/tmf-api/productCatalogManagement/v4/productOfferingPrice")
                .header("Content-Type", "application/json")
                .body("{\n" +
                        "    \"priceType\": \"recurring\", " +
                        "    \"recurringChargePeriodType\": \"month\", " +
                        "    \"name\": \"Product Price\", " +
                        "    \"price\": {\n" +
                        "          \"unit\": \"EUR\",\n" +
                        "          \"value\": 10.0\n" +
                        "     }\n" +
                        "}")).get();
    }


    private String createQuote(String organizationId, String offeringId, String priceId) {
        return getResponseId(Unirest.post(testConfiguration.getQuoteHost() + "/tmf-api/quote/v4/quote")
                .header("Content-Type", "application/json")
                .body(String.format("{\n" +
                        "        \"description\": \"Request for Test Offering\",\n" +
                        "        \"version\": \"1\",\n" +
                        "		 \"relatedParty\":[{ " +
                        "          \"id\":\"" + organizationId + "\"," +
                        "          \"role\":\"Consumer\"" +
                        "        }], " +
                        "        \"quoteItem\": [\n" +
                        "            {\n" +
                        "                \"id\": \"item-id\",\n" +
                        "                \"@schemaLocation\": \"https://raw.githubusercontent.com/FIWARE/contract-management/refs/heads/tpp-integration/schemas/policies.json\",\n" +
                        "                \"policy\": [{\n" +
                        "                	\"odrl:permission\": [{\n" +
                        "                    	\"odrl:action\": \"odrl:use\",\n" +
                        "               		\"odrl:constraint\": [{\n" +
                        "                    		\"odrl:leftOperand\": \"A\",\n" +
                        "                    		\"odrl:operator\": \"odrl:eq\",\n" +
                        "                    		\"odrl:rightOperand\": \"B\"\n" +
                        "                		}]\n" +
                        "                	}]\n" +
                        "                }],\n" +
                        "                \"productOffering\": {\n" +
                        "                    \"id\": \"%s\"\n" +
                        "                },\n" +
                        "                \"action\": \"modify\",\n" +
                        "                \"state\": \"inProgress\",\n" +
                        "                \"note\": [{\n" +
                        "                    \"id\": \"uri:random:note\",\n" +
                        "                    \"text\": \"We would prefer weekly pricing and a discount\"\n" +
                        "                }],\n" +
                        "                \"quoteItemPrice\": [{\n" +
                        "                    \"priceType\": \"recurring\",\n" +
                        "                    \"name\": \"alternative price\",\n" +
                        "                    \"recurringChargePeriod\": \"weekly\",\n" +
                        "                    \"price\": {\n" +
                        "                        \"taxIncludedAmount\": {\n" +
                        "                            \"unit\": \"EUR\",\n" +
                        "                            \"value\": 2.0\n" +
                        "                        }\n" +
                        "                    }\n" +
                        "                }]\n" +
                        "            }\n" +
                        "        ]\n" +
                        "     }", offeringId, priceId))).get();
    }

    private ProductOrderVO getProductOrder(String productOrderId) throws JsonProcessingException {
        HttpResponse<String> response = Unirest.get(testConfiguration.getProductOrderingManagementHost() + "/tmf-api/productOrderingManagement/v4/productOrder/" + productOrderId)
                .header("Content-Type", "application/json").asString();
        assertTrue(response.isSuccess(), "The productOrder should exist.");

        return objectMapper.readValue(response.getBody(), ProductOrderVO.class);
    }


    private void completeProductOrder(String productOrderId) {
        getResponseId(
                Unirest.patch(testConfiguration.getProductOrderingManagementHost() + "/tmf-api/productOrderingManagement/v4/productOrder/%s".formatted(productOrderId))
                        .header("Content-Type", "application/json")
                        .body("{\n" +
                                "    \"state\": \"completed\" " +
                                "}"));
    }


    private Optional<String> changeStateProductOrder(String productOrderId) {
        return getResponseId(Unirest.patch(testConfiguration.getProductOrderingManagementHost() + "/tmf-api/productOrderingManagement/v4/productOrder/" + productOrderId)
                .header("Content-Type", "application/json")
                .body("{\"state\": \"cancelled\" }"));
    }

    private Optional<String> updateProductOrder(String productOrderId) {
        return getResponseId(Unirest.patch(testConfiguration.getProductOrderingManagementHost() + "/tmf-api/productOrderingManagement/v4/productOrder/" + productOrderId)
                .header("Content-Type", "application/json")
                .body("{\n" +
                        "    \"state\": \"completed\",\n" +
                        "    \"priority\": \"3\"" +
                        "}"));
    }

    private String createTestOffer(Optional<String> priceId, String providerId) {
        return createTestOfferForSpec(priceId, createProductSpec(providerId, TEST_POLICY));
    }

    private String createTestOfferForSpec(Optional<String> priceId, String productSpecId) {
        String categoryId = createCategory();
        createProductCatalog(categoryId);
        return createProductOffering(productSpecId, categoryId, priceId);
    }

    private String createTestOfferWithoutPolicy(Optional<String> priceId, String providerId) {
        String categoryId = createCategory();
        createProductCatalog(categoryId);
        String productSpecId = createProductSpecWithoutPolicy(providerId);
        return createProductOffering(productSpecId, categoryId, priceId);
    }

    public String createConsumerOrganization() {
        return createConsumerOrganization(TEST_CONSUMER_DID);
    }

    public String createConsumerOrganization(String did) {

        Optional<String> optionalId = getResponseId(Unirest.post(testConfiguration.getPartyCatalogHost() + "/tmf-api/party/v4/organization")
                .header("Content-Type", "application/json")
                .body(String.format("{\n" +
                        "    \"name\": \"BunnyInc\",\n" +
                        "    \"tradingName\": \"BunnyInc\",\n" +
                        "    \"partyCharacteristic\": [\n" +
                        "        {\n" +
                        "            \"name\": \"did\",\n" +
                        "            \"valueType\": \"string\",\n" +
                        "            \"value\": \"%s\"\n" +
                        "        }\n" +
                        "    ]\n" +
                        "}", did)));
        return optionalId.get();
    }

    public String createProviderOrganization() {

        Optional<String> optionalId = getResponseId(Unirest.post(testConfiguration.getPartyCatalogHost() + "/tmf-api/party/v4/organization")
                .header("Content-Type", "application/json")
                .body(String.format("{\n" +
                        "    \"name\": \"Provider\",\n" +
                        "    \"tradingName\": \"Provider\",\n" +
                        "    \"partyCharacteristic\": [\n" +
                        "        {\n" +
                        "            \"name\": \"did\",\n" +
                        "            \"valueType\": \"string\",\n" +
                        "            \"value\": \"%s\"\n" +
                        "        }\n" +
                        "    ]\n" +
                        "}", TEST_PROVIDER_DID)));
        return optionalId.get();
    }

    private void createProductCatalog(String category) {
        assertTrue(getResponseId(Unirest.post(testConfiguration.getProductCatalogHost() + "/tmf-api/productCatalogManagement/v4/catalog")
                .header("Content-Type", "application/json")
                .body(String.format("{\"description\": \"My catalog\",\"name\": \"my Catalog\",\n" +
                        "\"category\": [ {" +
                        "\"id\": \"%s\"" +
                        "} ]" +
                        "}", category))).isPresent(), "The product catalog was not created.");
    }

    private String createCategory() {
        Optional<String> categoryId = getResponseId(Unirest.post(testConfiguration.getProductCatalogHost() + "/tmf-api/productCatalogManagement/v4/category")
                .header("Content-Type", "application/json")
                .body("{\"description\": \"My category\",\"name\": \"my category\"\n}"));
        assertTrue(categoryId.isPresent(), "The category should have been created.");
        return categoryId.get();
    }

    private String createProductOffering(String productSpec, String categoryId, Optional<String> priceId) {

        String offeringBody = String.format("{\n" +
                "    \"description\": \"My Offering description\",\n" +
                "    \"isBundle\": false,\n" +
                "    \"isSellable\": true,\n" +
                "    \"lifecycleStatus\": \"Active\",\n" +
                "    \"name\": \"Packet Delivery Premium Service\",\n" +
                "    \"productSpecification\": {\n" +
                "        \"id\": \"%s\",\n" +
                "        \"name\": \"Packet Delivery Premium Service Spec\"\n" +
                "    },\n" +
                "    \"category\": [{\n" +
                "        \"id\": \"%s\"\n" +
                "    }]\n" +
                "}", productSpec, categoryId);
        if (priceId.isPresent()) {
            offeringBody = String.format("{\n" +
                    "    \"description\": \"My Offering description\",\n" +
                    "    \"isBundle\": false,\n" +
                    "    \"isSellable\": true,\n" +
                    "    \"lifecycleStatus\": \"Active\",\n" +
                    "    \"name\": \"Packet Delivery Premium Service\",\n" +
                    "    \"productSpecification\": {\n" +
                    "        \"id\": \"%s\",\n" +
                    "        \"name\": \"Packet Delivery Premium Service Spec\"\n" +
                    "    },\n" +
                    "    \"category\": [{\n" +
                    "        \"id\": \"%s\"\n" +
                    "    }],\n" +
                    "    \"productOfferingPrice\": [{\n" +
                    "        \"id\": \"%s\"\n" +
                    "    }]\n" +
                    "}", productSpec, categoryId, priceId.get());
        }

        Optional<String> productOfferingId = getResponseId(Unirest.post(testConfiguration.getProductCatalogHost() + "/tmf-api/productCatalogManagement/v4/productOffering")
                .header("Content-Type", "application/json")
                .body(offeringBody));
        assertTrue(productOfferingId.isPresent(), "The product offering was not properly created.");

        return productOfferingId.get();
    }

    private List<Map<String, Object>> getPolicies() {
        HttpResponse<List> response = Unirest.get(testConfiguration.getOdrlPapHost() + "/policy").asObject(List.class);
        assertTrue(response.isSuccess(), "The agreements should have been returned");
        return response.getBody()
                .stream()
                .map(a -> objectMapper.convertValue(a, new TypeReference<Map<String, Object>>() {
                }))
                .peek(p -> log.info("Got policy {}", ((Map<String, Object>) p).get("id")))
                .toList();
    }

    private String createPapService() {
        String serviceId = SERVICE_ID_PREFIX + UUID.randomUUID();
        HttpResponse<String> response = Unirest.post(testConfiguration.getOdrlPapHost() + PAP_SERVICE_PATH)
                .header("Content-Type", "application/json")
                .body(PAP_SERVICE_BODY_TEMPLATE.formatted(serviceId))
                .asString();
        assertTrue(response.isSuccess(), "The PAP service should have been created.");
        return serviceId;
    }

    private static String servicePolicyEntry(String serviceId) {
        return SERVICE_POLICY_ENTRY_TEMPLATE.formatted(serviceId, TEST_POLICY);
    }

    private static String orderPolicyUid(String orderId) {
        return ORDER_POLICY_UID_TEMPLATE.formatted(TEST_POLICY_UID, orderId);
    }

    private int papPolicyStatus(String uid) {
        return Unirest.get(testConfiguration.getOdrlPapHost() + PAP_POLICY_LOOKUP_PATH)
                .routeParam(UID_PARAM, uid)
                .asString()
                .getStatus();
    }

    private int papServicePolicyStatus(String serviceId, String uid) {
        return Unirest.get(testConfiguration.getOdrlPapHost() + PAP_SERVICE_POLICY_PATH)
                .routeParam(SERVICE_ID_PARAM, serviceId)
                .routeParam(UID_PARAM, uid)
                .asString()
                .getStatus();
    }

    private void deletePapServicePolicy(String serviceId, String uid) {
        HttpResponse<String> response = Unirest.delete(testConfiguration.getOdrlPapHost() + PAP_SERVICE_POLICY_PATH)
                .routeParam(SERVICE_ID_PARAM, serviceId)
                .routeParam(UID_PARAM, uid)
                .asString();
        log.info("Clean up result for {} under service {} is {}", uid, serviceId, response.getStatus());
    }

    private boolean tilCredentialsRevoked(String did) {
        return getTrustedIssuersListEntry(did)
                .map(entry -> entry.optJSONArray("credentials"))
                .map(credentials -> credentials.length() == 0)
                .orElse(true);
    }

    private List<ContractAgreementVO> getAgreements() {
        HttpResponse<List> response = Unirest.get(testConfiguration.getProviderRainbowHost() + "/api/v1/contract-negotiation/agreements").asObject(List.class);
        assertTrue(response.isSuccess(), "The agreements should have been returned");
        return response.getBody()
                .stream()
                .map(a -> objectMapper.convertValue(a, ContractAgreementVO.class)).toList();
    }

    private String createProductSpec(String providerId, String authorizationPolicy) {
        Optional<String> productSpecId = getResponseId(Unirest.post(testConfiguration.getProductCatalogHost() + "/tmf-api/productCatalogManagement/v4/productSpecification")
                .header("Content-Type", "application/json")
                .body(productSpecBody(providerId, authorizationPolicy)));
        assertTrue(productSpecId.isPresent(), "The product spec should have been created.");

        return productSpecId.get();
    }

    private void updateProductSpec(String productSpecId, String providerId, String authorizationPolicy) {
        assertTrue(getResponseId(Unirest.patch(testConfiguration.getProductCatalogHost() + "/tmf-api/productCatalogManagement/v4/productSpecification/" + productSpecId)
                .header("Content-Type", "application/json")
                .body(productSpecBody(providerId, authorizationPolicy))).isPresent(), "The product spec should have been updated.");
    }

    private static String productSpecBody(String providerId, String authorizationPolicy) {
        return "{\n" +
                        "    \"name\": \"Packet Delivery Premium Service Spec\",\n" +
                        "    \"relatedParty\": [\n" +
                        "        {\n" +
                        "            \"id\": \"" + providerId + "\",\n" +
                        "            \"role\": \"provider\"\n" +
                        "        }\n" +
                        "    ],\n" +
                        "    \"productSpecCharacteristic\": [\n" +
                        "        {\n" +
                        "            \"id\": \"credentialsConfig\",\n" +
                        "            \"name\": \"Credentials Config for the Target Service\",\n" +
                        "            \"@schemaLocation\": \"https://raw.githubusercontent.com/FIWARE/contract-management/refs/heads/policy-support/schemas/credentials/credentialConfigCharacteristic.json\",\n" +
                        "            \"valueType\": \"credentialsConfiguration\",\n" +
                        "            \"productSpecCharacteristicValue\": [\n" +
                        "                {\n" +
                        "                    \"value\":  " +
                        "						{\n" +
                        "						  \"credentialsType\":\"MyCredential\",\n" +
                        "						  \"claims\": [\n" +
                        "						  	{\n" +
                        "								\"name\": \"did:some:service\",\n" +
                        "								\"allowedValues\": [\"Consumer\",\"Admin\"]\n" +
                        " 							}\n" +
                        "						  ]\n" +
                        "        				},\n" +
                        "                    \"isDefault\": true\n" +
                        "                }" +
                        "			]\n" +
                        "        },\n" +
                        "        {\n" +
                        "            \"id\": \"policyConfig\",\n" +
                        "            \"name\": \"Policies for the Target Service\",\n" +
                        "            \"@schemaLocation\": \"https://raw.githubusercontent.com/FIWARE/contract-management/refs/heads/policy-support/schemas/odrl/policyCharacteristic.json\",\n" +
                        "            \"valueType\": \"authorizationPolicy\",\n" +
                        "            \"productSpecCharacteristicValue\": [\n" +
                        "                {\n" +
                        "                    \"value\":  " +
                        authorizationPolicy + ",\n" +
                        "                    \"isDefault\": true\n" +
                        "                }" +
                        "			]\n" +
                        "        },\n" +
                        "        {\n" +
                        "            \"id\": \"endpointUrl\",\n" +
                        "            \"name\": \"Service Endpoint URL\",\n" +
                        "            \"valueType\": \"endpointUrl\",\n" +
                        "            \"productSpecCharacteristicValue\": [\n" +
                        "                {\n" +
                        "                    \"value\": \"" + TEST_ENDPOINT + "\",\n" +
                        "                    \"isDefault\": true\n" +
                        "                }" +
                        "			]\n" +
                        "        },\n" +
                        "        {\n" +
                        "            \"id\": \"allowedAction\",\n" +
                        "            \"name\": \"Allowed Action\",\n" +
                        "            \"valueType\": \"allowedAction\",\n" +
                        "            \"productSpecCharacteristicValue\": [\n" +
                        "                {\n" +
                        "                    \"value\": \"odrl:use\",\n" +
                        "                    \"isDefault\": true\n" +
                        "                }" +
                        "			]\n" +
                        "        },\n" +
                        "        {\n" +
                        "            \"id\": \"endpointDescription\",\n" +
                        "            \"name\": \"Service Endpoint Description\",\n" +
                        "            \"valueType\": \"endpointDescription\",\n" +
                        "            \"productSpecCharacteristicValue\": [\n" +
                        "                {\n" +
                        "                    \"value\": \"The service\",\n" +
                        "                    \"isDefault\": true\n" +
                        "                }" +
                        "			]\n" +
                        "        }\n" +
                        "    ]\n" +
                        "}";
    }

    private String createProductSpecWithoutPolicy(String providerId) {
        Optional<String> productSpecId = getResponseId(Unirest.post(testConfiguration.getProductCatalogHost() + "/tmf-api/productCatalogManagement/v4/productSpecification")
                .header("Content-Type", "application/json")
                .body("{\n" +
                        "    \"name\": \"Packet Delivery Premium Service Spec\",\n" +
                        "    \"relatedParty\": [\n" +
                        "        {\n" +
                        "            \"id\": \"" + providerId + "\",\n" +
                        "            \"role\": \"provider\"\n" +
                        "        }\n" +
                        "    ],\n" +
                        "    \"productSpecCharacteristic\": [\n" +
                        "        {\n" +
                        "            \"id\": \"credentialsConfig\",\n" +
                        "            \"name\": \"Credentials Config for the Target Service\",\n" +
                        "            \"@schemaLocation\": \"https://raw.githubusercontent.com/FIWARE/contract-management/refs/heads/policy-support/schemas/credentials/credentialConfigCharacteristic.json\",\n" +
                        "            \"valueType\": \"credentialsConfiguration\",\n" +
                        "            \"productSpecCharacteristicValue\": [\n" +
                        "                {\n" +
                        "                    \"value\":  " +
                        "						{\n" +
                        "						  \"credentialsType\":\"MyCredential\",\n" +
                        "						  \"claims\": [\n" +
                        "						  	{\n" +
                        "								\"name\": \"did:some:service\",\n" +
                        "								\"allowedValues\": [\"Consumer\",\"Admin\"]\n" +
                        " 							}\n" +
                        "						  ]\n" +
                        "        				},\n" +
                        "                    \"isDefault\": true\n" +
                        "                }" +
                        "			]\n" +
                        "        },\n" +
                        "        {\n" +
                        "            \"id\": \"endpointUrl\",\n" +
                        "            \"name\": \"Service Endpoint URL\",\n" +
                        "            \"valueType\": \"endpointUrl\",\n" +
                        "            \"productSpecCharacteristicValue\": [\n" +
                        "                {\n" +
                        "                    \"value\": \"" + TEST_ENDPOINT + "\",\n" +
                        "                    \"isDefault\": true\n" +
                        "                }" +
                        "			]\n" +
                        "        },\n" +
                        "        {\n" +
                        "            \"id\": \"allowedAction\",\n" +
                        "            \"name\": \"Allowed Action\",\n" +
                        "            \"valueType\": \"allowedAction\",\n" +
                        "            \"productSpecCharacteristicValue\": [\n" +
                        "                {\n" +
                        "                    \"value\": \"odrl:use\",\n" +
                        "                    \"isDefault\": true\n" +
                        "                }" +
                        "			]\n" +
                        "        },\n" +
                        "        {\n" +
                        "            \"id\": \"endpointDescription\",\n" +
                        "            \"name\": \"Service Endpoint Description\",\n" +
                        "            \"valueType\": \"endpointDescription\",\n" +
                        "            \"productSpecCharacteristicValue\": [\n" +
                        "                {\n" +
                        "                    \"value\": \"The service\",\n" +
                        "                    \"isDefault\": true\n" +
                        "                }" +
                        "			]\n" +
                        "        }\n" +
                        "    ]\n" +
                        "}"));
        assertTrue(productSpecId.isPresent(), "The product spec should have been created.");

        return productSpecId.get();
    }

    public Optional<String> getResponseId(RequestBodyEntity request) {

        HttpResponse<JsonNode> response = request.asJson();
        assertTrue(response.isSuccess(),
                String.format("Req was %s Response %s: %s", request.getUrl(), response.getStatus(), response.getBody().toPrettyString()));

        return Optional.of(response)
                .filter(HttpResponse::isSuccess)
                .map(HttpResponse::getBody)
                .map(JsonNode::getObject)
                .map(obj -> obj.getString("id"));
    }
}
