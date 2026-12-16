package org.fiware.iam.pap;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.PapOperationException;
import org.fiware.iam.logging.DownstreamError;
import org.fiware.iam.odrl.pap.api.UiApiClient;
import org.fiware.iam.odrl.pap.model.MappingsVO;
import org.fiware.iam.odrl.pap.model.ValidationRequestVO;
import org.fiware.iam.odrl.pap.model.ValidationResponseVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.net.ConnectException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PapValidationAdapterTest {

	private UiApiClient uiClient;
	private PapValidationAdapter adapter;
	private final ValidationRequestVO request = new ValidationRequestVO();

	@BeforeEach
	void setUp() {
		uiClient = mock(UiApiClient.class);
		adapter = new PapValidationAdapter(uiClient);
	}

	@Test
	void theAnswerOfThePapIsPassedOn() {
		ValidationResponseVO allowed = new ValidationResponseVO();
		allowed.setAllow(true);
		when(uiClient.validatePolicy(request)).thenReturn(Mono.just(HttpResponse.ok(allowed)));
		when(uiClient.getMappings()).thenReturn(Mono.just(HttpResponse.ok(new MappingsVO())));

		assertEquals(true, adapter.validatePolicy(request).block().body().getAllow());
		assertEquals(HttpStatus.OK, adapter.getMappings().block().getStatus());
	}

	@Test
	void aPolicyThePapRejectsIsAnsweredWithItsStatusAndReason() {
		String reason = "Was not able to map the policy. Reason: unknown operator";
		when(uiClient.validatePolicy(request)).thenReturn(Mono.error(new HttpClientResponseException("Bad Request",
				HttpResponse.status(HttpStatus.BAD_REQUEST).body(reason))));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> adapter.validatePolicy(request).block());

		assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
		assertEquals(FailureReason.PAP_REJECTED_REQUEST, exception.getReason());
		assertTrue(DownstreamError.reason(exception).contains(reason), DownstreamError.reason(exception));
	}

	@Test
	void aPapThatAnswersWith500ForAPolicyItCannotMapIsABadGatewayWithItsBody() {
		// the PAP wraps the failure to map a policy into a RuntimeException, so what it answers is a 500 - the body is what tells
		when(uiClient.validatePolicy(request)).thenReturn(Mono.error(new HttpClientResponseException("Internal Server Error",
				HttpResponse.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Was not able to map the policy"))));

		PapOperationException exception = assertThrows(PapOperationException.class, () -> adapter.validatePolicy(request).block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
		assertEquals(FailureReason.PAP_REQUEST_FAILED, exception.getReason());
		assertTrue(DownstreamError.reason(exception).contains("Was not able to map the policy"), DownstreamError.reason(exception));
	}

	@Test
	void anUnreachablePapOrAnEmptyAnswerIsABadGateway() {
		when(uiClient.getMappings()).thenReturn(Mono.error(new ConnectException("Connection refused")));
		when(uiClient.validatePolicy(request)).thenReturn(Mono.empty());

		assertEquals(HttpStatus.BAD_GATEWAY, assertThrows(PapOperationException.class, () -> adapter.getMappings().block()).getStatus());
		assertEquals(HttpStatus.BAD_GATEWAY, assertThrows(PapOperationException.class, () -> adapter.validatePolicy(request).block()).getStatus());
	}
}
