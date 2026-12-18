# Contract Management

## Overview
A Micronaut-based service that manages contracts in a FIWARE IAM ecosystem. It integrates with TM Forum APIs (product ordering, catalog, agreements, quotes), supports OID4VP (OpenID for Verifiable Presentations) authentication, and connects to a DSP (Dataspace Protocol) Rainbow adapter.

## Tech Stack
- Language: Java 21
- Build: Maven (parent: Micronaut Platform 4.7.1)
- Framework: Micronaut 4.7.1
- Crypto: BouncyCastle 1.81 (`bcprov-jdk18on`, `bcpkix-jdk18on`), Nimbus JOSE JWT 10.5
- OID4VP: `io.github.wistefan:oid4vp-client-lib:0.0.5`
- Code Generation: Lombok 1.18.36, MapStruct 1.5.3, OpenAPI Generator
- Test: JUnit 5, Mockito, Awaitility, Unirest

## Project Structure
```
src/main/java/org/fiware/iam/
  Application.java                  # Micronaut entry point
  bean/
    Oid4VpBeanFactory.java          # OID4VP bean creation (OID4VPClient, credentials, signing)
    NotificationBeanFactory.java    # Notification subscription beans
  cert/
    CertReader.java                 # PEM private key and X.509 certificate loading
  configuration/
    Oid4VpConfiguration.java        # OID4VP config: Holder record, ProxyConfig, trust anchors
    GeneralProperties.java          # General app properties (DID, org roles)
    NotificationConfig.java         # Notification entity subscriptions
    NotificationProperties.java     # Notification host/timing config
    EventType.java                  # Notification event type enum
    DataSpaceEventsProperties.java  # dataspace.events.* (refreshable; read via the bean on every use), startup Conditions
  domain/
    ContractManagement.java         # Core domain interface
  dataspace/                        # Data space eventing. Receiving: EventListener (POST/OPTIONS /events), ParticipantResolver
                                    # (gateway identity header -> participant id), EventAuthorizer, EventDeduplicator, refresh/watch.
                                    # Publishing (CM-2): SubscriptionController (/subscriptions), SubscriptionRegistry,
                                    # WebhookHandshake, EventDelivery/SubscriptionChannel, PublishEndpoint (POST :9090/events)
  dsp/                              # DSP / Rainbow adapter integration
  http/
    Oid4VpAuthHandler.java          # OID4VP authentication filter
    AuthHandler.java                # General auth filter
  management/                       # Contract management adapter/controller
  pap/                              # Policy administration point (PAPAdapter: policies, PapTemplateAdapter: templates, PapValidationAdapter: validation)
                                    # and its API below /pap (templates, /service/{id}/template, /validate, /mappings): PapController -> PapService
                                    # -> local adapter or ContractManagementAdapter.forward; PapOperationFailures classifies every downstream failure
                                    # PapProductOrderHandler policies go to /policy or, with a serviceId (domain/ServicePolicy), to /service/{id}/policy
  til/                              # TrustedIssuersListAdapter: scope-attributed grants at the trusted-issuers-list (TIL)
  tmforum/                          # TM Forum API integration (orders, catalog, agreements, quotes)
  exception/                        # Custom exception types (ContractManagementException base, FailureReason codes)
  logging/DownstreamError.java      # One-line description of a failure incl. downstream status/body
  handlers/                         # Event/notification handlers

src/main/resources/
  application.yaml                  # Main config (OID4VP disabled by default)

src/test/java/org/fiware/iam/
  ContractManagementIT.java         # Integration test base (failsafe, *IT)
  CentralMarketIT.java              # Central marketplace IT
  InContainer*IT.java               # ITs against CM deployed in k3s (profile in-container)
  LocalContractManagementIT.java    # IT against a locally started CM (profile integration-test)
  TestConfiguration.java            # Test config overrides, InContainer/Local conditions
  **/*Test.java                     # Unit tests (surefire), e.g. tmforum/handlers/ProductOrderEventHandlerTest

src/test/resources/
  application*.yaml                 # Test config (OID4VP enabled, proxy configured), envs ga/central
  k3s/*.yaml                        # Manifests for the k3s ITs; CM config is a ConfigMap mounted via subPath
  oid4vp/credentials/               # Test JWT/SD-JWT credentials

api/
  contract-management.yaml          # OpenAPI of CM's own API (orders, templates) -> generated org.fiware.iam.cm.api/.model (*VO)
  dataspace-events.yaml             # Data space events API -> org.fiware.iam.events.api/.model (DataSpaceEventVO)
  rainbow.yaml                      # Rainbow client spec -> org.fiware.rainbow.*
  (pom only) til.api.url            # TIL management spec -> org.fiware.iam.til.* (TrustedIssuersListAdapter)
```

## Build & Test
```bash
# Build (skip tests)
mvn clean package -DskipTests

# Run unit tests only
mvn test

# Run all tests including integration
mvn verify

# Run a specific test class
mvn test -Dtest=TMForumAdapterTest
```

## Key Conventions
- Configuration classes use Micronaut `@ConfigurationProperties` with nested records
- Records use `@Introspected` for Micronaut bean introspection
- Nullable fields annotated with `@Nullable` from `io.micronaut.core.annotation`
- Factory pattern (`@Factory` + `@Bean`/`@Singleton`) for complex bean creation
- Conditional beans via `@Requires(bean = ...)` and custom `Condition` implementations
- Lombok `@Data` for mutable configuration classes, Java records for immutable config
- OpenAPI-first: specs in `api/` are generated by `openapi-generator-maven-plugin` executions in `pom.xml`
  (`generatorName` micronaut, `modelNameSuffix` VO, `supportAsync` -> `Mono` returns); controllers implement the generated `*Api`
- Controllers: `@Controller("${general.basepath:/}")`, guarded by `@Requires(condition = ...)`; Lombok `@RequiredArgsConstructor` + `@Slf4j`
- Handler registries: `List<XxxHandler>` injected, dispatch via `isEventTypeSupported` (see `NotificationListener` / `TMForumEventHandler`)
- Unit tests use Mockito mocks and JUnit 5 `@ParameterizedTest` + `@MethodSource`; integration tests use k3s (k3s-maven-plugin)
- Management endpoints (micronaut-management) listen on port 9090 (cluster-internal, unauthenticated; `/refresh` lives there)
- Outbound authenticated calls: set `Oid4VpAuthHandler.CLIENT_ID_ATTRIBUTE`/`SCOPE_ATTRIBUTE` (a `Set`) on the request and
  call `Optional<AuthHandler>.executeWithAuth` (see `ContractManagementAdapter`); a 401 triggers one OID4VP token fetch + retry
- Refresh reactions: a `RefreshEvent` listener may run before Micronaut has rebound the properties; do the work async
  inside `ConfigurationRefreshLock.exclusively` (released only after the rebind). `dataspace.EventListener` clashes with
  Micronaut's `@EventListener` annotation in that package; implement `ApplicationEventListener<...>` there instead
- Scheduled work: own `micronaut.executors.<name>` (type scheduled) + `@Named` `TaskScheduler` bean (see
  `NotificationBeanFactory`); refreshable intervals via a self-rescheduling one-shot chain (`DataSpaceEventSubscriber`);
  tests drive it with `dataspace/RecordingTaskScheduler`
- Time in tests: inject `java.time.Clock` (`bean/ClockFactory`), drive it with `dataspace/MutableClock` in tests
- Metrics: inject `Optional<MeterRegistry>`, fall back to `CompositeMeterRegistry` (see `EventListener`); bounded tag values
- TIL attribution: order grants = untyped `scope=<order id>`; data-space membership = `scope=<publisher id>`,
  `scopeType=dataspace-membership`; credentials without scope are unattributed (operator-managed). Spec: `til.api.url` in pom
- Doc-comment density is low: one-line Javadoc on classes/interfaces and interface methods, Javadoc on configuration
  fields; most implementation methods have none. Match that — do not add `@param`/`@return` blocks
- Logging: failures are raised as `ContractManagementException` subclasses with a `FailureReason` code and the ids involved,
  keeping the cause; they are logged once (per failing order handler in `ProductOrderEventHandler`, or in `CatchAllExceptionHandler`),
  never log-and-rethrow. At that single point log `DownstreamError.reason(e)` (adds the downstream status/body, which the
  stacktrace lacks) and attach the exception. Lines about an order start with
  `Order <id>:`. Whole policies/orders only at DEBUG. Output format via `LOG_FORMAT=TEXT|JSON` (see README)

- PAP operation errors (templates, validation, mappings): `PapOperationException` carries the status to answer with (passed on for 400/404/409/422 of the PAP or remote, 502 otherwise,
  501 if disabled); `PapOperationFailures.guard` maps every downstream failure to it. Optional parameters of a generated `*Api` have to be
  annotated `@Nullable` again in the controller, Micronaut does not inherit it (otherwise a missing one is answered with 400)
- OpenAPI models: a property that is a plain `$ref` is initialized to an empty object (`new XVO()`) by the generator, so an absent one is no longer
  `null` (an absent `contractManagement` looked like an incomplete remote, an absent `jsonInput` switched the PAP to the JSON context). Wrap it
  in `allOf: [$ref]` in `api/contract-management.yaml`; test the real controller + service with `PapOperationsEndToEndHttpTest`
- Remote CM calls (templates, validation, mappings): `RemoteContractManagementClient.forward` sends the same request the remote CM's own endpoint takes,
  i.e. with the envelope (`{"template": ...}`) and without the remote. The remote is chosen by the caller of CM, so the client never follows a redirect
  (`NoRedirectHttpClientConfiguration`) and authenticates through `SinkAuthHandler`, like the data space sinks; `/pap/**` must not face other participants
- JDK: the build needs Java 21; a newer default JDK fails with `TypeTag :: UNKNOWN` (Lombok), set `JAVA_HOME` to a 21

## Important Files
- `pom.xml` — Maven build config, all dependencies
- `src/main/java/org/fiware/iam/configuration/Oid4VpConfiguration.java` — OID4VP config with Holder record
- `src/main/java/org/fiware/iam/bean/Oid4VpBeanFactory.java` — Creates OID4VPClient, HolderConfiguration, SigningService
- `src/main/java/org/fiware/iam/cert/CertReader.java` — Loads PEM private keys and X.509 certs
- `src/main/java/org/fiware/iam/http/Oid4VpAuthHandler.java` — OID4VP authentication handler
- `src/main/resources/application.yaml` — Main application configuration
- `src/test/resources/application.yaml` — Test configuration (OID4VP enabled)
