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
import org.fiware.iam.odrl.pap.model.MappingsVO;
import org.fiware.iam.odrl.pap.model.TemplateCreateVO;
import org.fiware.iam.odrl.pap.model.TemplateVO;
import org.fiware.iam.odrl.pap.model.ValidationRequestVO;
import org.fiware.iam.odrl.pap.model.ValidationResponseVO;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Matchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

/**
 * Template, validation and mappings API over HTTP with the real controllers, services and mappers, only the calls to the
 * PAP are mocked. Catches what the tests of the parts cannot: how a real JSON body arrives, above all what is absent from it.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
@MicronautTest(packages = {"org.fiware.iam"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PapOperationsEndToEndHttpTest implements TestPropertyProvider {

	@Inject
	@Client("/")
	private HttpClient client;

	@Inject
	private PapTemplateAdapter templates;

	@Inject
	private PapValidationAdapter validation;

	@Override
	public Map<String, String> getProperties() {
		// the central marketplace is disabled in the test configuration: a remote contract management cannot be reached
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

	@MockBean(PapTemplateAdapter.class)
	PapTemplateAdapter templates() {
		return mock(PapTemplateAdapter.class);
	}

	@MockBean(PapValidationAdapter.class)
	PapValidationAdapter validation() {
		return mock(PapValidationAdapter.class);
	}

	@BeforeEach
	void resetMocks() {
		reset(templates, validation);
	}

	private static Map<String, Object> template() {
		return Map.of("name", "template", "odrl", Map.of("odrl:uid", "{{ID}}"),
				"placeholders", List.of(Map.of("key", "ID", "name", "Id", "type", "string")));
	}

	private static TemplateVO stored(String id) {
		TemplateVO template = new TemplateVO();
		template.setId(id);
		template.setName("template");
		return template;
	}

	private HttpResponse<Map> call(HttpRequest<?> request) {
		try {
			return client.toBlocking().exchange(request, Map.class);
		} catch (HttpClientResponseException e) {
			return (HttpResponse<Map>) e.getResponse();
		}
	}

	@Test
	void aTemplateWithoutRemoteIsCreatedAtTheLocalPap() {
		when(templates.createTemplate(isNull(String.class), any(TemplateCreateVO.class)))
				.thenReturn(Mono.just(HttpResponse.<TemplateVO>status(HttpStatus.CREATED).body(stored("pap-id"))));

		HttpResponse<Map> response = call(HttpRequest.POST("/pap/template", Map.of("template", template())));

		assertEquals(HttpStatus.CREATED, response.getStatus());
		assertEquals("pap-id", response.body().get("id"));
		ArgumentCaptor<TemplateCreateVO> sent = ArgumentCaptor.forClass(TemplateCreateVO.class);
		verify(templates).createTemplate(isNull(String.class), sent.capture());
		assertEquals("template", sent.getValue().getName());
	}

	@Test
	void aServiceTemplateWithoutRemoteIsCreatedAtTheServiceOfTheLocalPap() {
		when(templates.createTemplate(eq("service-1"), any(TemplateCreateVO.class)))
				.thenReturn(Mono.just(HttpResponse.<TemplateVO>status(HttpStatus.CREATED).body(stored("pap-id"))));

		assertEquals(HttpStatus.CREATED, call(HttpRequest.POST("/pap/service/service-1/template", Map.of("template", template()))).getStatus());
	}

	@Test
	void updateGetListAndDeleteWithoutRemoteGoToTheLocalPap() {
		when(templates.updateTemplate(isNull(String.class), eq("t1"), any(TemplateCreateVO.class))).thenReturn(Mono.just(HttpResponse.ok(stored("t1"))));
		when(templates.getTemplate(isNull(String.class), eq("t1"))).thenReturn(Mono.just(HttpResponse.ok(stored("t1"))));
		when(templates.getTemplates(isNull(String.class), eq(0), eq(25))).thenReturn(Mono.just(HttpResponse.ok(List.of(stored("t1")))));
		when(templates.deleteTemplate(isNull(String.class), eq("t1"))).thenReturn(Mono.just(HttpResponse.<Object>noContent()));

		assertEquals(HttpStatus.OK, call(HttpRequest.PUT("/pap/template/t1", Map.of("template", template()))).getStatus());
		assertEquals("t1", call(HttpRequest.GET("/pap/template/t1")).body().get("id"));
		assertEquals(HttpStatus.OK, call(HttpRequest.GET("/pap/template")).getStatus());
		assertEquals(HttpStatus.NO_CONTENT, call(HttpRequest.DELETE("/pap/template/t1")).getStatus());
	}

	@Test
	void aRemoteInTheBodyIsNotImplementedWithoutTheCentralMarketplaceAndNothingGoesToThePap() {
		Map<String, Object> remote = Map.of("address", "https://cm.other.org", "clientId", "did:web:me.org", "scope", List.of("templates"));

		HttpResponse<Map> response = call(HttpRequest.POST("/pap/template", Map.of("template", template(), "contractManagement", remote)));

		assertEquals(HttpStatus.NOT_IMPLEMENTED, response.getStatus());
		assertTrue(response.body().get("message").toString().contains("[pap_operation_unavailable]"), response.body().toString());
		verifyZeroInteractions(templates);
	}

	@Test
	void aRemoteInTheQueryIsRecognizedAsWell() {
		HttpResponse<Map> response = call(HttpRequest.GET("/pap/template/t1?cmAddress=https%3A%2F%2Fcm.other.org&cmClientId=c&cmScope=a"));

		assertEquals(HttpStatus.NOT_IMPLEMENTED, response.getStatus());
		verifyZeroInteractions(templates);
	}

	@Test
	void aRequestWithoutTemplateIsABadRequest() {
		HttpResponse<Map> response = call(HttpRequest.POST("/pap/template", Map.of()));

		assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
		assertTrue(response.body().get("message").toString().contains("does not contain a template"), response.body().toString());
		verifyZeroInteractions(templates);
	}

	@Test
	void aPolicyWithATestRequestIsValidatedAsAnHttpRequestWithoutJsonInput() {
		when(validation.validatePolicy(any(ValidationRequestVO.class))).thenReturn(Mono.just(HttpResponse.ok(new ValidationResponseVO().allow(true))));

		HttpResponse<Map> response = call(HttpRequest.POST("/pap/validate", Map.of("validation", Map.of(
				"policy", Map.of("odrl:uid", "p-1"),
				"testRequest", Map.of("method", "GET", "host", "example.org", "path", "/x", "protocol", "https")))));

		assertEquals(HttpStatus.OK, response.getStatus());
		assertEquals(true, response.body().get("allow"));
		ArgumentCaptor<ValidationRequestVO> sent = ArgumentCaptor.forClass(ValidationRequestVO.class);
		verify(validation).validatePolicy(sent.capture());
		assertEquals("/x", sent.getValue().getTestRequest().getPath());
		// the PAP evaluates in the JSON context as soon as there is a jsonInput, so an absent one must not turn up as an empty one
		assertNull(sent.getValue().getJsonInput());
		assertNull(sent.getValue().getTestRequest().getHeaders());
	}

	@Test
	void aPolicyWithAJsonInputIsValidatedWithoutTestRequest() {
		when(validation.validatePolicy(any(ValidationRequestVO.class))).thenReturn(Mono.just(HttpResponse.ok(new ValidationResponseVO().allow(false))));

		HttpResponse<Map> response = call(HttpRequest.POST("/pap/validate", Map.of("validation", Map.of(
				"policy", Map.of("odrl:uid", "p-1"),
				"jsonInput", Map.of("payload", Map.of("a", 1), "subject", Map.of("role", "admin"))))));

		assertEquals(HttpStatus.OK, response.getStatus());
		ArgumentCaptor<ValidationRequestVO> sent = ArgumentCaptor.forClass(ValidationRequestVO.class);
		verify(validation).validatePolicy(sent.capture());
		assertEquals(Map.of("a", 1), sent.getValue().getJsonInput().getPayload());
		assertNull(sent.getValue().getTestRequest());
	}

	@Test
	void aValidationWithoutPolicyIsABadRequest() {
		HttpResponse<Map> response = call(HttpRequest.POST("/pap/validate", Map.of("validation", Map.of("testRequest", Map.of("path", "/x")))));

		assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
		verifyZeroInteractions(validation);
	}

	@Test
	void theMappingsComeFromTheLocalPapWithoutRemote() {
		when(validation.getMappings()).thenReturn(Mono.just(HttpResponse.ok(new MappingsVO())));

		assertEquals(HttpStatus.OK, call(HttpRequest.GET("/pap/mappings")).getStatus());
	}
}
