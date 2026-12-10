# Implementation Plan: Support policy creation under services in the Contract-Managment

## Overview
Contract Management (CM) currently creates every order policy at the ODRL-PAP's main `POST /policy` and deletes
it through `DELETE /policy/odrl/{id}`. This plan lets each entry of the `authorizationPolicy` characteristic name a
PAP service. Those policies are then created at `/service/{service-id}/policy` and deleted at
`/service/{service-id}/policy/odrl/{id}`. CM forwards the service id to a remote CM. Entries without a service id
behave exactly as they do today.

### Design decisions (apply to all steps)
- **Characteristic format.** An element of the characteristic value is either:
  - a plain ODRL policy, which goes to the main `/policy` as today, or
  - a *service entry* `{"serviceId": "<id>", "policy": { <ODRL policy> }}`.

  An element counts as a service entry when it has the key `serviceId`. It must then carry a non-blank string
  `serviceId` and an object `policy`; otherwise resolution fails with the new `FailureReason.INVALID_SERVICE_POLICY`
  (a `TMForumException`). The wrapper is used instead of an extra key inside the policy because the policy map is
  sent to the PAP as-is, and an unknown key would end up in the ODRL document.
- **Model.** Add `org.fiware.iam.domain.ServicePolicy(@Nullable String serviceId, Map<String, Object> policy)`.
  A `null` `serviceId` means the main policy. `PolicyResolver.PolicyConfig.policies` becomes `List<ServicePolicy>`.
- **De-duplication / conflicts.** `aggregatePolicies` keys entries by `odrl:uid`, as it does today. Two entries are
  identical only if both the policy and the `serviceId` match. The same uid with a different policy *or* a
  different service is `CONFLICTING_POLICIES`.
- **Missing service.** CM never creates services. If the PAP answers 404 to a service-scoped *create*, CM raises a
  `PapException` with the new `FailureReason.PAP_SERVICE_NOT_FOUND`. It is logged once, by the order handler or by
  `CatchAllExceptionHandler`, as the AGENTS.md logging conventions require. On *delete*, a 404 cannot tell a
  missing service from a missing policy, so it is handled exactly like a main-path delete failure
  (`PAP_REJECTED_POLICY`), with the service id added to the message.
- **Deletion.** `handleProductOrderStop` already re-resolves the policies from the catalog, so it gets the same
  `serviceId` the policy was created under.
- **Remote CM wire format.** `OrderEvent.policies` (main policies) stays unchanged. A new optional
  `servicePolicies: [ServicePolicy{serviceId, policy}]` carries the service-scoped ones. A receiver that has not
  been upgraded ignores the unknown field and creates nothing for those entries, so access stays closed. Putting
  `serviceId` into `OdrlPolicyJson` would instead make an old receiver install the policy under the *main* path.
- **PAP client.** The PAP spec is already generated (`odrl.pap.api.url` in `pom.xml`, package
  `org.fiware.iam.odrl.pap.api`). The `Service` tag produces a `ServiceApiClient` with `createServicePolicy` and
  `deleteServicePolicyByUid`. Run `mvn generate-sources` and check the exact class and method signatures in
  `target/generated-sources` before using them. No new dependency is needed.

## Steps

### Step 1: Service-scoped create/delete in PAPAdapter
Add service support to the PAP adapter, without changing any caller.
- `src/main/java/org/fiware/iam/domain/ServicePolicy.java`: the new record. Give it a one-line Javadoc that states
  `null` = main policy.
- `src/main/java/org/fiware/iam/exception/FailureReason.java`: add `PAP_SERVICE_NOT_FOUND("pap_service_not_found")`.
- `src/main/java/org/fiware/iam/pap/PAPAdapter.java`:
  - Inject the generated `ServiceApiClient` next to `PolicyApiClient`.
  - Add `createPolicy(String customer, String orderId, ServicePolicy policy)` and
    `deletePolicy(String orderId, ServicePolicy policy)`. They dispatch to `papClient.createPolicy` /
    `deletePolicyByUid` when `serviceId == null`, and to `serviceClient.createServicePolicy(serviceId, ...)` /
    `deleteServicePolicyByUid(serviceId, fullId)` otherwise.
  - Keep the existing `Map` overloads as thin delegates (`new ServicePolicy(null, policy)`), so that
    `PapProductOrderHandler` and `ContractManagementController` still compile unchanged.
  - Uid rewriting (`<uid>-<orderId>`), assignee injection and the deferred error signalling stay identical for
    both paths.
  - For a service-scoped create, map a 404 `HttpClientResponseException` to
    `PapException(PAP_SERVICE_NOT_FOUND, "The PAP has no service %s for policy %s.")`. Map every other error to
    `PAP_REJECTED_POLICY`, with the service id in the message.
  - Use named constants for message templates. Add no new Javadoc beyond the one-liners on the new public methods.
- `src/test/java/org/fiware/iam/pap/PAPAdapterTest.java`: write parameterized tests (`@MethodSource`) over
  main vs. service. Cover these cases:
  - the right client and method are called with the rewritten uid and the assignee;
  - the main client is never called for a service policy, and the service client never for a main one;
  - a 404 on a service create gives `PAP_SERVICE_NOT_FOUND`;
  - other errors give `PAP_REJECTED_POLICY`;
  - delete uses `deleteServicePolicyByUid(serviceId, "<uid>-<orderId>")`.

**Acceptance:** `mvn test` passes, and existing behaviour for main policies is unchanged.

### Step 2: Parse service entries in PolicyResolver and use them for local orders
- `src/main/java/org/fiware/iam/exception/FailureReason.java`: add `INVALID_SERVICE_POLICY("invalid_service_policy")`.
- `src/main/java/org/fiware/iam/tmforum/PolicyResolver.java`:
  - Change `PolicyConfig(ContractManagement, List<ServicePolicy>)`.
  - `getAuthorizationPolicyFrom` keeps flattening to `Map<String,Object>` (`CharacteristicValues.flatten`), then
    maps each element to a `ServicePolicy`. An element without `serviceId` becomes `new ServicePolicy(null, element)`.
    For a service entry, validate it and unwrap `policy`; an invalid entry throws
    `TMForumException(INVALID_SERVICE_POLICY, ...)`. Use named constants `SERVICE_ID_KEY = "serviceId"` and
    `SERVICE_POLICY_KEY = "policy"`.
  - `aggregatePolicies`: key by the policy's `odrl:uid` (falling back to the entry itself, as today). A known entry
    that is not `equals` the new one raises `CONFLICTING_POLICIES`, so a different service with the same uid also
    conflicts.
  - Update the debug log so it also prints the service per uid.
  - Extend the class Javadoc by one sentence on service entries.
- `src/main/java/org/fiware/iam/pap/PapProductOrderHandler.java`: `filterLocalPolicies` returns
  `List<ServicePolicy>`. Create and stop call the new `ServicePolicy` overloads of `PAPAdapter`.
- `src/main/java/org/fiware/iam/management/ContractManagementProductOrderHandler.java`: for now, adapt it to
  compile by forwarding `ServicePolicy::policy` of main entries only. Step 3 replaces this. Leave a short `why`
  comment if anything is skipped.
- `src/main/java/org/fiware/iam/pap/PAPAdapter.java`: remove the `Map` overloads if `ContractManagementController`
  is the only remaining user; otherwise leave them for Step 3.
- Tests:
  - `src/test/java/org/fiware/iam/tmforum/PolicyResolverTest.java`: write parameterized cases for these:
    - plain policy gives serviceId `null`;
    - wrapper gives the serviceId and the unwrapped policy;
    - a mix in one characteristic;
    - wrapper without `policy` / with blank or non-string `serviceId` gives `INVALID_SERVICE_POLICY`;
    - the same entry in two composed parts is de-duplicated;
    - the same uid under two services gives `CONFLICTING_POLICIES`.

    Update the existing assertions (`policies().get(0).get("odrl:uid")` becomes `.policy().get(...)`).
  - `src/test/java/org/fiware/iam/pap/PapProductOrderHandlerTest.java`: create and stop pass the
    `ServicePolicy` (including its `serviceId`) to the adapter.

**Acceptance:** `mvn test` passes. Existing catalogs (plain policies) resolve to `serviceId == null` and are created
and deleted exactly as before.

### Step 3: Carry the service id to a remote contract management
- `api/contract-management.yaml`:
  - Add a schema `ServicePolicy` with `serviceId` (string, required) and `policy` (`$ref OdrlPolicyJson`,
    required).
  - Add an optional `servicePolicies` array of it to `OrderEvent`.
  - Describe `policies` as "policies for the main policy path", and add a description to `servicePolicies`.
- `src/main/java/org/fiware/iam/management/CMMapper.java`: add a default mapping
  `ServicePolicy` (domain) → `ServicePolicyVO`, reusing the existing `Map` → `OdrlPolicyJsonVO` mapping.
- `src/main/java/org/fiware/iam/management/ContractManagementProductOrderHandler.java`: in `toOrderMap`, split each
  `PolicyConfig` into main entries (→ `policies`) and service entries (→ `servicePolicies`). Merge both lists per
  `ContractManagement` the way `policies` is merged today. Never send `null` lists on the
  `servicePolicies` side.
- `src/main/java/org/fiware/iam/management/ContractManagementController.java`: `handleOrderStart` /
  `handleOrderStop` build `ServicePolicy(null, p.getAdditionalProperties())` for `policies` and
  `ServicePolicy(sp.getServiceId(), sp.getPolicy().getAdditionalProperties())` for `servicePolicies`.
  Feed all of them into the same `successList`.
  - A `null` `servicePolicies` (or `policies`) list means empty.
  - `useBeanValidation=false`, so the spec's `required` is not enforced. Validate every `servicePolicies` entry
    up front, before the TIL grant/revoke and any PAP call: a `null` entry, a `null` `policy` or a blank
    `serviceId` throws `IllegalArgumentException(FailureReason.INVALID_SERVICE_POLICY.format(...))` (the same way
    `PAPAdapter.invalidPolicy` builds it), which `CatchAllExceptionHandler` answers with 400. Never skip such an
    entry silently: the receiver would grant at the TIL, answer 200 and install no policy.
- `src/main/java/org/fiware/iam/pap/PAPAdapter.java`: remove the now unused `Map` overloads.
- Tests (new or extended unit tests with Mockito, parameterized where possible):
  - `ContractManagementControllerTest`: the start and stop events with only `policies`, only `servicePolicies`,
    and both call the adapter with the right `ServicePolicy` values. A `PAP_SERVICE_NOT_FOUND` error propagates.
    A `null` `servicePolicies` list behaves like an empty one. Parameterized over start and stop: an entry with a
    `null` `policy`, a `null` or blank `serviceId`, or a `null` entry fails with `IllegalArgumentException`
    (`invalid_service_policy`), and neither the TIL adapter nor the PAP adapter is called.
  - `ContractManagementProductOrderHandlerTest` (or the existing test of `toOrderMap`, if any): service entries end
    up in `servicePolicies` with their id; main entries end up in `policies`.

**Acceptance:** `mvn test` passes. An `OrderEvent` without `servicePolicies` behaves as before.

### Step 4: JSON schemas, README and AGENTS.md
- `schemas/odrl/policyValue.json`: `value` becomes `oneOf` a policy, a service entry (`./servicePolicy.json`), or
  an array of them, matching what `CharacteristicValues.flatten` accepts. `policy.json` has no `required` keys and
  no `additionalProperties: false`, so a service entry also validates as a plain policy and would match two
  `oneOf` branches. The policy branch must therefore exclude the wrapper, mirroring the resolver's rule that an
  element with `serviceId` is a service entry:
  `{"allOf": [{"$ref": "./policy.json"}, {"not": {"required": ["serviceId"]}}]}`. Define the element as one
  `$defs` entry (policy-or-service `oneOf`) and use it both directly and as the array `items`.
- Add `schemas/odrl/servicePolicy.json`: `serviceId` (non-empty string) and `policy` (`./policy.json`), both
  required, with `additionalProperties: false`.
- `README.md`, section `## Supported Events` → `### Product Order` → `#### Create / StateChange`: add a short
  paragraph and an example `authorizationPolicy` characteristic that holds one plain and one service-scoped policy.
  It must state:
  - policies without a service id go to the main `/policy`;
  - the service must already exist at the ODRL-PAP, otherwise the order fails with `pap_service_not_found`;
  - deletion uses the same service;
  - both the local and the remote CM must run this version for `servicePolicies` to be applied.
- `AGENTS.md`: extend the `pap/` line by one phrase (main vs. `/service/{id}/policy`, via `domain/ServicePolicy`).

**Acceptance:** the schemas are valid JSON Schema (2020-12), the example in the README validates against
`policyCharacteristic.json` (check it with a 2020-12 validator, e.g. `check-jsonschema` or Python `jsonschema`),
a plain policy and a service entry each match exactly one `oneOf` branch, a service entry with a missing `policy`
is rejected, and the docs match the implemented behaviour.

### Step 5: Integration test against a PAP with services
- `src/test/resources/k3s/odrl-pap.yaml` / `odrl-pap-provider.yaml`: the PAP image is `quay.io/fiware/odrl-pap:1.0.0`.
  Check whether that version serves `/service/{service-id}/policy`, for example with a `curl` against the running
  pod or by checking the odrl-pap release notes or tags. If it does not, bump it to the first release that
  does.
- `src/test/java/org/fiware/iam/ContractManagementIT.java` (or `LocalContractManagementIT` / `InContainer*IT`,
  wherever the existing PAP assertions live): add a test that:
  1. creates a service at the PAP (`POST :8088/service`);
  2. creates a product specification whose `authorizationPolicy` holds a service entry, plus an offering and a
     completed order;
  3. asserts with Awaitility that `GET /service/{id}/policy/odrl/<uid>-<orderId>` exists, and that
     `GET /policy/odrl/<uid>-<orderId>` does not;
  4. stops the order and asserts the service policy is gone.

  Add a second case: an order whose service does not exist at the PAP does not create the policy.
  The ITs have no GET-based PAP assertions yet (`ContractManagementIT` only embeds policy JSON), so add a small
  PAP lookup helper (status of `GET` on a policy path, via Unirest like the other IT calls). Otherwise follow the
  existing constant style of the IT. Use no magic strings, only named constants.
- Run `mvn verify`, or at least the new IT, and fix any failures.

**Acceptance:** `mvn verify` passes, including the new IT. Existing ITs for main policies stay green.
