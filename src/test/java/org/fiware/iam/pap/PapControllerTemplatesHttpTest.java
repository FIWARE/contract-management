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
import org.fiware.iam.cm.model.TemplateDeleteRequestVO;
import org.fiware.iam.cm.model.TemplateRequestVO;
import org.fiware.iam.cm.model.TemplateVO;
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
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Matchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Checks the template API over HTTP: the routes, how body and query parameters arrive at the service and the status and
 * shape of the errors. What the service does with them is covered by its own test.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
@MicronautTest(packages = {"org.fiware.iam"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PapControllerTemplatesHttpTest implements TestPropertyProvider {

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

	private static Map<String, Object> template() {
		return Map.of("name", "template", "odrl", Map.of("odrl:uid", "{{ID}}"),
				"placeholders", List.of(Map.of("key", "ID", "name", "Id", "type", "string")));
	}

	private static Map<String, Object> remote() {
		return Map.of("address", "https://cm.other.org", "clientId", "did:web:me.org", "scope", List.of("templates", "more"));
	}

	private HttpResponse<Map> call(HttpRequest<?> request) {
		try {
			return client.toBlocking().exchange(request, Map.class);
		} catch (HttpClientResponseException e) {
			return (HttpResponse<Map>) e.getResponse();
		}
	}

	@Test
	void postCreatesAGeneralTemplateAndPassesTheRemoteOn() {
		when(service.createTemplate(isNull(String.class), any(TemplateRequestVO.class)))
				.thenReturn(Mono.just(HttpResponse.<TemplateVO>status(HttpStatus.CREATED).body(new TemplateVO().id("new-id"))));

		HttpResponse<Map> response = call(HttpRequest.POST("/pap/template", Map.of("template", template(), "contractManagement", remote())));

		assertEquals(HttpStatus.CREATED, response.getStatus());
		assertEquals("new-id", response.body().get("id"));
		ArgumentCaptor<TemplateRequestVO> request = ArgumentCaptor.forClass(TemplateRequestVO.class);
		verify(service).createTemplate(isNull(String.class), request.capture());
		assertEquals("template", request.getValue().getTemplate().getName());
		assertEquals("https://cm.other.org", request.getValue().getContractManagement().getAddress());
		assertEquals(java.util.Set.of("templates", "more"), request.getValue().getContractManagement().getScope());
	}

	@Test
	void theServiceRoutesCarryTheServiceId() {
		when(service.createTemplate(eq("service-1"), any(TemplateRequestVO.class)))
				.thenReturn(Mono.just(HttpResponse.<TemplateVO>status(HttpStatus.CREATED).body(new TemplateVO().id("new-id"))));
		when(service.updateTemplate(eq("service-1"), eq("t1"), any(TemplateRequestVO.class)))
				.thenReturn(Mono.just(HttpResponse.ok(new TemplateVO().id("t1"))));
		when(service.getTemplate(eq("service-1"), eq("t1"), isNull(String.class), isNull(String.class), isNull(List.class)))
				.thenReturn(Mono.just(HttpResponse.ok(new TemplateVO().id("t1"))));

		assertEquals(HttpStatus.CREATED, call(HttpRequest.POST("/pap/service/service-1/template", Map.of("template", template()))).getStatus());
		assertEquals(HttpStatus.OK, call(HttpRequest.PUT("/pap/service/service-1/template/t1", Map.of("template", template()))).getStatus());
		assertEquals("t1", call(HttpRequest.GET("/pap/service/service-1/template/t1")).body().get("id"));
	}

	@Test
	void deleteAcceptsABodyWithTheRemote() {
		when(service.deleteTemplate(eq("service-1"), eq("t1"), any(TemplateDeleteRequestVO.class)))
				.thenReturn(Mono.just(HttpResponse.<Object>noContent()));

		HttpResponse<Map> response = call(HttpRequest.DELETE("/pap/service/service-1/template/t1", Map.of("contractManagement", remote())));

		assertEquals(HttpStatus.NO_CONTENT, response.getStatus());
		ArgumentCaptor<TemplateDeleteRequestVO> request = ArgumentCaptor.forClass(TemplateDeleteRequestVO.class);
		verify(service).deleteTemplate(eq("service-1"), eq("t1"), request.capture());
		assertEquals("did:web:me.org", request.getValue().getContractManagement().getClientId());
	}

	@Test
	void deleteWithoutBodyHasNoRemote() {
		when(service.deleteTemplate(isNull(String.class), eq("t1"), isNull(TemplateDeleteRequestVO.class)))
				.thenReturn(Mono.just(HttpResponse.<Object>noContent()));

		assertEquals(HttpStatus.NO_CONTENT, call(HttpRequest.DELETE("/pap/template/t1")).getStatus());
	}

	@Test
	void theRemoteOfAListComesFromTheQueryWithARepeatedScope() {
		when(service.getTemplates(isNull(String.class), anyInt(), anyInt(), anyString(), anyString(), any(List.class)))
				.thenReturn(Mono.just(HttpResponse.ok(List.of(new TemplateVO().id("a"), new TemplateVO().id("b")))));

		HttpResponse<List> response = (HttpResponse<List>) (HttpResponse) client.toBlocking().exchange(HttpRequest.GET(
				"/pap/template?page=1&pageSize=2&cmAddress=https%3A%2F%2Fcm.other.org&cmClientId=did%3Aweb%3Ame.org&cmScope=a&cmScope=b"), List.class);

		assertEquals(2, response.body().size());
		verify(service).getTemplates(isNull(String.class), eq(1), eq(2), eq("https://cm.other.org"), eq("did:web:me.org"), eq(List.of("a", "b")));
	}

	@Test
	void aListWithoutPageParametersAsksForTheDefaultsOfThePap() {
		when(service.getTemplates(anyString(), anyInt(), anyInt(), isNull(String.class), isNull(String.class), isNull(List.class)))
				.thenReturn(Mono.just(HttpResponse.ok(List.of())));

		assertEquals(HttpStatus.OK, call(HttpRequest.GET("/pap/service/service-1/template")).getStatus());
		verify(service).getTemplates(eq("service-1"), eq(0), eq(25), isNull(String.class), isNull(String.class), isNull(List.class));
	}

	@Test
	void aRejectionOfADownstreamIsAnsweredWithItsStatusAndTheReasonInTheBody() {
		when(service.getTemplate(isNull(String.class), eq("unknown"), isNull(String.class), isNull(String.class), isNull(List.class)))
				.thenReturn(Mono.error(new PapOperationException(FailureReason.PAP_REJECTED_REQUEST, HttpStatus.NOT_FOUND,
						"The PAP rejected the request to get template unknown.")));

		HttpResponse<Map> response = call(HttpRequest.GET("/pap/template/unknown"));

		assertEquals(HttpStatus.NOT_FOUND, response.getStatus());
		assertEquals("Not Found", response.body().get("reason"));
		assertTrue(response.body().get("message").toString().contains("[pap_rejected_request]"), response.body().toString());
	}

	@Test
	void aFailingDownstreamIsABadGateway() {
		when(service.updateTemplate(isNull(String.class), eq("t1"), any(TemplateRequestVO.class)))
				.thenReturn(Mono.error(new PapOperationException(FailureReason.REMOTE_REQUEST_FAILED, HttpStatus.BAD_GATEWAY,
						"The remote contract management could not be reached.")));

		HttpResponse<Map> response = call(HttpRequest.PUT("/pap/template/t1", Map.of("template", template())));

		assertEquals(HttpStatus.BAD_GATEWAY, response.getStatus());
		assertTrue(response.body().get("message").toString().contains("[remote_request_failed]"), response.body().toString());
	}

	@Test
	void aDisabledIntegrationIsNotImplemented() {
		when(service.getTemplate(isNull(String.class), eq("t1"), isNull(String.class), isNull(String.class), isNull(List.class)))
				.thenReturn(Mono.error(new PapOperationException(FailureReason.PAP_OPERATION_UNAVAILABLE, HttpStatus.NOT_IMPLEMENTED, "disabled")));

		assertEquals(HttpStatus.NOT_IMPLEMENTED, call(HttpRequest.GET("/pap/template/t1")).getStatus());
	}

	@Test
	void anInvalidRequestIsABadRequestWithTheMessage() {
		when(service.createTemplate(isNull(String.class), any(TemplateRequestVO.class)))
				.thenReturn(Mono.error(new IllegalArgumentException(FailureReason.PAP_REQUEST_INVALID.format("The remote is incomplete."))));

		HttpResponse<Map> response = call(HttpRequest.POST("/pap/template", Map.of("template", template())));

		assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
		assertTrue(response.body().get("message").toString().startsWith("[pap_request_invalid]"), response.body().toString());
	}

	private static int anyInt() {
		return org.mockito.Matchers.anyInt();
	}
}
