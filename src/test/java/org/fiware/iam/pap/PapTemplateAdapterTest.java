package org.fiware.iam.pap;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.PapOperationException;
import org.fiware.iam.logging.DownstreamError;
import org.fiware.iam.odrl.pap.api.ServiceApiClient;
import org.fiware.iam.odrl.pap.api.TemplateApiClient;
import org.fiware.iam.odrl.pap.model.TemplateCreateVO;
import org.fiware.iam.odrl.pap.model.TemplateVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

class PapTemplateAdapterTest {

	private static final String SERVICE_ID = "service-1";
	private static final String TEMPLATE_ID = "template-1";

	private TemplateApiClient templateClient;
	private ServiceApiClient serviceClient;
	private PapTemplateAdapter adapter;
	private final TemplateCreateVO template = new TemplateCreateVO();
	private final TemplateVO stored = new TemplateVO();

	@BeforeEach
	void setUp() {
		templateClient = mock(TemplateApiClient.class);
		serviceClient = mock(ServiceApiClient.class);
		adapter = new PapTemplateAdapter(templateClient, serviceClient);
		stored.setId(TEMPLATE_ID);
	}

	@Test
	void generalOperationsGoToTheTemplateApi() {
		when(templateClient.createTemplate(template)).thenReturn(Mono.just(HttpResponse.<TemplateVO>status(HttpStatus.CREATED).body(stored)));
		when(templateClient.getTemplates(1, 10)).thenReturn(Mono.just(HttpResponse.ok(List.of(stored))));
		when(templateClient.getTemplateById(TEMPLATE_ID)).thenReturn(Mono.just(HttpResponse.ok(stored)));
		when(templateClient.updateTemplate(TEMPLATE_ID, template)).thenReturn(Mono.just(HttpResponse.ok(stored)));
		when(templateClient.deleteTemplateById(TEMPLATE_ID)).thenReturn(Mono.just(HttpResponse.<Object>noContent()));

		assertEquals(HttpStatus.CREATED, adapter.createTemplate(null, template).block().getStatus());
		assertEquals(List.of(stored), adapter.getTemplates(null, 1, 10).block().body());
		assertEquals(stored, adapter.getTemplate(null, TEMPLATE_ID).block().body());
		assertEquals(stored, adapter.updateTemplate(null, TEMPLATE_ID, template).block().body());
		assertEquals(HttpStatus.NO_CONTENT, adapter.deleteTemplate(null, TEMPLATE_ID).block().getStatus());
		verifyZeroInteractions(serviceClient);
	}

	@Test
	void serviceOperationsGoToTheServiceApi() {
		when(serviceClient.createServiceTemplate(SERVICE_ID, template)).thenReturn(Mono.just(HttpResponse.<TemplateVO>status(HttpStatus.CREATED).body(stored)));
		when(serviceClient.getServiceTemplates(SERVICE_ID, 0, 25)).thenReturn(Mono.just(HttpResponse.ok(List.of(stored))));
		when(serviceClient.getServiceTemplateById(SERVICE_ID, TEMPLATE_ID)).thenReturn(Mono.just(HttpResponse.ok(stored)));
		when(serviceClient.updateServiceTemplate(SERVICE_ID, TEMPLATE_ID, template)).thenReturn(Mono.just(HttpResponse.ok(stored)));
		when(serviceClient.deleteServiceTemplateById(SERVICE_ID, TEMPLATE_ID)).thenReturn(Mono.just(HttpResponse.<Object>noContent()));

		assertEquals(HttpStatus.CREATED, adapter.createTemplate(SERVICE_ID, template).block().getStatus());
		assertEquals(List.of(stored), adapter.getTemplates(SERVICE_ID, 0, 25).block().body());
		assertEquals(stored, adapter.getTemplate(SERVICE_ID, TEMPLATE_ID).block().body());
		assertEquals(stored, adapter.updateTemplate(SERVICE_ID, TEMPLATE_ID, template).block().body());
		assertEquals(HttpStatus.NO_CONTENT, adapter.deleteTemplate(SERVICE_ID, TEMPLATE_ID).block().getStatus());
		verifyZeroInteractions(templateClient);
	}

	@Test
	void aTemplateThePapRejectsIsAnsweredWithItsStatusAndReason() {
		String validation = "placeholder KEY has no token in the odrl";
		when(templateClient.createTemplate(template)).thenReturn(Mono.error(new HttpClientResponseException("Bad Request",
				HttpResponse.status(HttpStatus.BAD_REQUEST).body(validation))));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> adapter.createTemplate(null, template).block());

		assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
		assertEquals(FailureReason.PAP_REJECTED_REQUEST, exception.getReason());
		assertTrue(DownstreamError.reason(exception).contains(validation), DownstreamError.reason(exception));
		assertTrue(exception.getMessage().contains("create a template"), exception.getMessage());
	}

	@Test
	void anUnknownTemplateIsANotFoundNamingTemplateAndService() {
		when(serviceClient.getServiceTemplateById(SERVICE_ID, TEMPLATE_ID)).thenReturn(Mono.error(new HttpClientResponseException("Not Found",
				HttpResponse.status(HttpStatus.NOT_FOUND))));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> adapter.getTemplate(SERVICE_ID, TEMPLATE_ID).block());

		assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
		assertTrue(exception.getMessage().contains("get template template-1 of service service-1"), exception.getMessage());
	}

	@Test
	void aFailingPapIsABadGateway() {
		when(templateClient.deleteTemplateById(TEMPLATE_ID)).thenReturn(Mono.error(new HttpClientResponseException("Internal Server Error",
				HttpResponse.status(HttpStatus.INTERNAL_SERVER_ERROR).body("boom"))));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> adapter.deleteTemplate(null, TEMPLATE_ID).block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
		assertEquals(FailureReason.PAP_REQUEST_FAILED, exception.getReason());
	}

	@Test
	void anUnreachablePapIsABadGateway() {
		when(templateClient.getTemplates(null, null)).thenReturn(Mono.error(new ConnectException("Connection refused")));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> adapter.getTemplates(null, null, null).block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
		assertEquals(FailureReason.PAP_REQUEST_FAILED, exception.getReason());
	}

	@Test
	void aClientThatThrowsWhilePreparingTheCallIsSignalledThroughTheMono() {
		when(templateClient.createTemplate(template)).thenThrow(new IllegalStateException("no client"));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> adapter.createTemplate(null, template).block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
		verify(templateClient).createTemplate(template);
	}

	@Test
	void anEmptyAnswerIsABadGateway() {
		when(templateClient.getTemplateById(TEMPLATE_ID)).thenReturn(Mono.empty());

		PapOperationException exception = assertThrows(PapOperationException.class, () -> adapter.getTemplate(null, TEMPLATE_ID).block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
	}
}
