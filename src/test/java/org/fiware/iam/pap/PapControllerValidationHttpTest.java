package org.fiware.iam.pap;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.test.annotation.MockBean;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import org.fiware.iam.cm.model.MappingVO;
import org.fiware.iam.cm.model.MappingsVO;
import org.fiware.iam.cm.model.ValidationRequestVO;
import org.fiware.iam.cm.model.ValidationResponseVO;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.PapOperationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Matchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Checks the validation API over HTTP: the routes, how body and query arrive at the service and the status and shape of
 * the errors. What the service does with them is covered by its own test.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
@MicronautTest(packages = {"org.fiware.iam"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PapControllerValidationHttpTest implements TestPropertyProvider {

	@Inject
	@Client("/")
	private HttpClient client;

	@Inject
	private PapService service;

	@Override
	public Map<String, String> getProperties() {
		return Map.of("micronaut.server.port", String.valueOf(freePort()), "endpoints.all.port", String.valueOf(freePort()),
				"notification.enabled", "false", "general.enable-rainbow", "false");
	}

	private static int freePort() {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@MockBean(PapService.class)
	PapService service() {
		return mock(PapService.class);
	}

	@BeforeEach
	void resetMocks() {
		reset(service);
	}

	private static Map<String, Object> validation() {
		return Map.of("policy", Map.of("odrl:uid", "p-1"),
				"testRequest", Map.of("method", "GET", "host", "example.org", "path", "/x", "protocol", "https",
						"headers", Map.of("authorization", "Bearer t", "content-type", "application/json")));
	}

	private HttpResponse<Map> call(HttpRequest<?> request) {
		try {
			return client.toBlocking().exchange(request, Map.class);
		} catch (HttpClientResponseException e) {
			return (HttpResponse<Map>) e.getResponse();
		}
	}

	@Test
	void postValidateBindsTheValidationAndTheRemoteAndAnswersTheResult() {
		when(service.validatePolicy(any(ValidationRequestVO.class)))
				.thenReturn(Mono.just(HttpResponse.ok(new ValidationResponseVO().allow(false).explanation(List.of("no permission matched")))));

		HttpResponse<Map> response = call(HttpRequest.POST("/pap/validate", Map.of("validation", validation(),
				"contractManagement", Map.of("address", "https://cm.other.org", "clientId", "did:web:me.org", "scope", List.of("templates")))));

		assertEquals(HttpStatus.OK, response.getStatus());
		assertEquals(false, response.body().get("allow"));
		assertEquals(List.of("no permission matched"), response.body().get("explanation"));
		ArgumentCaptor<ValidationRequestVO> request = ArgumentCaptor.forClass(ValidationRequestVO.class);
		verify(service).validatePolicy(request.capture());
		assertEquals(Map.of("odrl:uid", "p-1"), request.getValue().getValidation().getPolicy());
		assertEquals("Bearer t", request.getValue().getValidation().getTestRequest().getHeaders().getAuthorization());
		// the header is named content-type in the API
		assertEquals("application/json", request.getValue().getValidation().getTestRequest().getHeaders().getContentType());
		assertEquals("https://cm.other.org", request.getValue().getContractManagement().getAddress());
	}

	@Test
	void getMappingsWithoutQueryAsksForTheLocalOnes() {
		when(service.getMappings(isNull(String.class), isNull(String.class), isNull(List.class)))
				.thenReturn(Mono.just(HttpResponse.ok(new MappingsVO().actions(List.of(new MappingVO().name("odrl:read").parameterCount(0))))));

		HttpResponse<Map> response = call(HttpRequest.GET("/pap/mappings"));

		assertEquals(HttpStatus.OK, response.getStatus());
		assertEquals("odrl:read", ((Map) ((List) response.body().get("actions")).get(0)).get("name"));
	}

	@Test
	void getMappingsTakesTheRemoteFromTheQuery() {
		when(service.getMappings(eq("https://cm.other.org"), eq("did:web:me.org"), eq(List.of("a", "b"))))
				.thenReturn(Mono.just(HttpResponse.ok(new MappingsVO())));

		HttpResponse<Map> response = call(HttpRequest.GET("/pap/mappings?cmAddress=https%3A%2F%2Fcm.other.org&cmClientId=did%3Aweb%3Ame.org&cmScope=a&cmScope=b"));

		assertEquals(HttpStatus.OK, response.getStatus());
	}

	@Test
	void aPolicyThePapRejectsIsABadRequestWithTheReason() {
		when(service.validatePolicy(any(ValidationRequestVO.class))).thenReturn(Mono.error(new PapOperationException(
				FailureReason.PAP_REJECTED_REQUEST, HttpStatus.BAD_REQUEST, "The PAP rejected the request to validate a policy.")));

		HttpResponse<Map> response = call(HttpRequest.POST("/pap/validate", Map.of("validation", validation())));

		assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
		assertTrue(response.body().get("message").toString().contains("[pap_rejected_request]"), response.body().toString());
	}

	@Test
	void anUnreachableRemoteIsABadGateway() {
		when(service.getMappings(any(String.class), any(String.class), any(List.class))).thenReturn(Mono.error(new PapOperationException(
				FailureReason.REMOTE_REQUEST_FAILED, HttpStatus.BAD_GATEWAY, "The remote contract management could not be reached.")));

		HttpResponse<Map> response = call(HttpRequest.GET("/pap/mappings?cmAddress=https%3A%2F%2Fcm.other.org&cmClientId=c&cmScope=a"));

		assertEquals(HttpStatus.BAD_GATEWAY, response.getStatus());
		assertTrue(response.body().get("message").toString().contains("[remote_request_failed]"), response.body().toString());
	}
}
