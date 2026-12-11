package org.fiware.iam.management;

import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import org.fiware.iam.cm.model.TemplateCreateVO;
import org.fiware.iam.cm.model.TemplateVO;
import org.fiware.iam.domain.ContractManagement;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.PapOperationException;
import org.fiware.iam.http.SinkAuthHandler;
import org.fiware.iam.http.Oid4VpAuthHandler;
import org.fiware.iam.logging.DownstreamError;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Matchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"unchecked", "rawtypes"})
class RemoteContractManagementClientTest {

	private static final Argument<TemplateVO> TEMPLATE = Argument.of(TemplateVO.class);
	private static final ContractManagement REMOTE = new ContractManagement(false, "https://cm.other.org", "did:web:me.org", Set.of("templates"));

	private HttpClient httpClient;
	private SinkAuthHandler authHandler;

	@BeforeEach
	void setUp() {
		httpClient = mock(HttpClient.class);
		authHandler = mock(SinkAuthHandler.class);
		// the handler runs the request, like it does when no token is needed
		when(authHandler.executeWithAuth(any(MutableHttpRequest.class), any(Function.class)))
				.thenAnswer(invocation -> ((Function) invocation.getArguments()[1]).apply(invocation.getArguments()[0]));
	}

	@Test
	void theRequestGoesToTheSamePathOfTheRemoteWithBodyAndCredentialAttributes() {
		TemplateCreateVO body = new TemplateCreateVO().name("template");
		TemplateVO created = new TemplateVO().id("remote-id");
		when(httpClient.exchange(any(HttpRequest.class), any(Argument.class)))
				.thenReturn(Mono.just(HttpResponse.<TemplateVO>status(HttpStatus.CREATED).body(created)));

		HttpResponse<TemplateVO> response = withoutAuth()
				.forward(REMOTE, HttpMethod.POST, "/template", body, TEMPLATE, "create a template").block();

		assertEquals(HttpStatus.CREATED, response.getStatus());
		assertEquals("remote-id", response.body().getId());
		ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
		verify(httpClient).exchange(request.capture(), any(Argument.class));
		assertEquals(HttpMethod.POST, request.getValue().getMethod());
		assertEquals("https://cm.other.org/template", request.getValue().getUri().toString());
		assertEquals(Optional.of(body), request.getValue().getBody());
		assertEquals(Optional.of(Set.of("templates")), request.getValue().getAttribute(Oid4VpAuthHandler.SCOPE_ATTRIBUTE, Set.class));
		assertEquals(Optional.of("did:web:me.org"), request.getValue().getAttribute(Oid4VpAuthHandler.CLIENT_ID_ATTRIBUTE, String.class));
	}

	@Test
	void aTrailingSlashOfTheAddressDoesNotDoubleTheSlash() {
		when(httpClient.exchange(any(HttpRequest.class), any(Argument.class)))
				.thenReturn(Mono.just(HttpResponse.ok(new TemplateVO().id("t"))));
		ContractManagement remote = new ContractManagement(false, "https://cm.other.org/cm/", "did:web:me.org", Set.of("templates"));

		withoutAuth().forward(remote, HttpMethod.GET, "/template/t", null, TEMPLATE, "get template t").block();

		ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
		verify(httpClient).exchange(request.capture(), any(Argument.class));
		assertEquals("https://cm.other.org/cm/template/t", request.getValue().getUri().toString());
	}

	@Test
	void theRequestIsExecutedThroughTheAuthHandlerIfThereIsOne() {
		when(httpClient.exchange(any(HttpRequest.class), any(Argument.class)))
				.thenReturn(Mono.just(HttpResponse.ok(new TemplateVO().id("t"))));

		new RemoteContractManagementClient(httpClient, Optional.of(authHandler))
				.forward(REMOTE, HttpMethod.GET, "/template/t", null, TEMPLATE, "get template t").block();

		verify(authHandler).executeWithAuth(any(MutableHttpRequest.class), any(Function.class));
	}

	@Test
	void aDeleteWithoutBodyAnsweredWith204IsASuccess() {
		when(httpClient.exchange(any(HttpRequest.class), any(Argument.class)))
				.thenReturn(Mono.just(HttpResponse.status(HttpStatus.NO_CONTENT)));

		HttpResponse<String> response = withoutAuth()
				.forward(REMOTE, HttpMethod.DELETE, "/template/t", null, Argument.STRING, "delete template t").block();

		assertEquals(HttpStatus.NO_CONTENT, response.getStatus());
	}

	@Test
	void aRejectionOfTheRemoteIsPassedOnWithItsReason() {
		when(httpClient.exchange(any(HttpRequest.class), any(Argument.class))).thenReturn(Mono.error(new HttpClientResponseException(
				"Bad Request", HttpResponse.status(HttpStatus.BAD_REQUEST).body("placeholder KEY is not used"))));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> withoutAuth()
				.forward(REMOTE, HttpMethod.POST, "/template", new TemplateCreateVO(), TEMPLATE, "create a template").block());

		assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
		assertEquals(FailureReason.REMOTE_REJECTED_REQUEST, exception.getReason());
		assertTrue(DownstreamError.reason(exception).contains("placeholder KEY is not used"), DownstreamError.reason(exception));
		// the operator has to see which remote it was
		assertTrue(exception.getMessage().contains("https://cm.other.org"), exception.getMessage());
	}

	@Test
	void anErrorAnswerToTheRetryWithATokenIsClassifiedAsWell() {
		// the auth handler only takes care of errors of the first request, the retry's error has to be handled by the executor
		when(httpClient.exchange(any(HttpRequest.class), any(Argument.class))).thenReturn(Mono.error(new HttpClientResponseException(
				"Not Found", HttpResponse.status(HttpStatus.NOT_FOUND))));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> new RemoteContractManagementClient(httpClient, Optional.of(authHandler))
				.forward(REMOTE, HttpMethod.GET, "/template/t", null, TEMPLATE, "get template t").block());

		assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
	}

	@Test
	void aCredentialTheRemoteDoesNotAcceptIsABadGatewayAndNotAnUnauthorizedOfTheCaller() {
		when(httpClient.exchange(any(HttpRequest.class), any(Argument.class))).thenReturn(Mono.error(new HttpClientResponseException(
				"Unauthorized", HttpResponse.status(HttpStatus.UNAUTHORIZED))));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> new RemoteContractManagementClient(httpClient, Optional.of(authHandler))
				.forward(REMOTE, HttpMethod.GET, "/template/t", null, TEMPLATE, "get template t").block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
		assertEquals(FailureReason.REMOTE_CREDENTIAL_REJECTED, exception.getReason());
	}

	@Test
	void anUnreachableRemoteIsABadGateway() {
		when(httpClient.exchange(any(HttpRequest.class), any(Argument.class))).thenReturn(Mono.error(new ConnectException("Connection refused")));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> withoutAuth()
				.forward(REMOTE, HttpMethod.GET, "/template/t", null, TEMPLATE, "get template t").block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
		assertEquals(FailureReason.REMOTE_REQUEST_FAILED, exception.getReason());
	}

	@Test
	void aFailureOfTheAuthHandlerIsABadGateway() {
		SinkAuthHandler failingHandler = mock(SinkAuthHandler.class);
		when(failingHandler.executeWithAuth(any(MutableHttpRequest.class), any(Function.class)))
				.thenReturn(Mono.error(new IllegalStateException("Could not get an OID4VP access token")));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> new RemoteContractManagementClient(httpClient, Optional.of(failingHandler))
				.forward(REMOTE, HttpMethod.GET, "/template/t", null, TEMPLATE, "get template t").block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
	}

	private RemoteContractManagementClient withoutAuth() {
		return new RemoteContractManagementClient(httpClient, Optional.empty());
	}

	@Test
	void aRedirectIsNotFollowedAndIsABadGateway() {
		when(httpClient.exchange(any(HttpRequest.class), any(Argument.class)))
				.thenReturn(Mono.just(HttpResponse.status(HttpStatus.TEMPORARY_REDIRECT).header("Location", "http://localhost:9090/refresh")));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> withoutAuth()
				.forward(REMOTE, HttpMethod.GET, "/template/t", null, TEMPLATE, "get template t").block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
	}
}
