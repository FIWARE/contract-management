package org.fiware.iam.exception;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import org.fiware.iam.tmforum.productorder.model.ErrorVO;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import reactor.core.Exceptions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class CatchAllExceptionHandlerTest {

	private final CatchAllExceptionHandler handler = new CatchAllExceptionHandler();

	@Test
	public void aFailedDownstreamCallIsABadGatewayWithItsReason() {
		HttpResponse<ErrorVO> response = handler.handle(HttpRequest.POST("/listener/event", "{}"),
				new HttpClientResponseException("Not Found", HttpResponse.notFound("offering x does not exist")));

		assertEquals(HttpStatus.BAD_GATEWAY, response.getStatus(), "A failing downstream service is not an internal error.");
		assertTrue(response.body().getMessage().contains("status=404 body=offering x does not exist"),
				"The reason of the downstream service has to be part of the answer.");
	}

	@Test
	public void theReasonCodeIsPartOfTheAnswer() {
		HttpResponse<ErrorVO> response = handler.handle(HttpRequest.POST("/listener/event", "{}"),
				new TMForumException(FailureReason.ORGANIZATION_DID_MISSING, "Organization o-1 has no DID."));

		assertEquals(HttpStatus.BAD_GATEWAY, response.getStatus());
		assertTrue(response.body().getMessage().contains("[organization_did_missing] Organization o-1 has no DID."));
	}

	@Test
	public void aTemplateFailureIsAnsweredWithItsOwnStatusAndTheDownstreamReason() {
		HttpResponse<ErrorVO> response = handler.handle(HttpRequest.POST("/template", "{}"),
				new PapOperationException(FailureReason.PAP_REJECTED_REQUEST, HttpStatus.BAD_REQUEST, "The PAP rejected the request to create a template.",
						new HttpClientResponseException("Bad Request", HttpResponse.status(HttpStatus.BAD_REQUEST).body("placeholder KEY is not used"))));

		assertEquals(HttpStatus.BAD_REQUEST, response.getStatus(), "A rejection of the PAP is passed on, not turned into a bad gateway.");
		assertTrue(response.body().getMessage().contains("[pap_rejected_request]"), response.body().getMessage());
		assertTrue(response.body().getMessage().contains("status=400 body=placeholder KEY is not used"), response.body().getMessage());
	}

	@Test
	public void severalDownstreamFailuresAreABadGatewayWithAllReasons() {
		HttpResponse<ErrorVO> response = handler.handle(HttpRequest.POST("/order/start", "{}"),
				(Exception) Exceptions.multiple(
						new PapException(FailureReason.PAP_REJECTED_POLICY, "The PAP rejected policy p-1."),
						new TrustedIssuersException(FailureReason.TIL_REJECTED_ISSUER, "The trusted-issuers-list did not allow issuer did:web:x.")));

		assertEquals(HttpStatus.BAD_GATEWAY, response.getStatus(), "Several failures of downstream services are no internal error.");
		assertTrue(response.body().getMessage().contains("[pap_rejected_policy]"), response.body().getMessage());
		assertTrue(response.body().getMessage().contains("[til_rejected_issuer]"), response.body().getMessage());
	}

	@Test
	public void severalFailuresAreAnsweredLikeTheFirst() {
		HttpResponse<ErrorVO> response = handler.handle(HttpRequest.POST("/order/start", "{}"),
				(Exception) Exceptions.multiple(
						new IllegalArgumentException("[policy_missing_uid] The policy has no string odrl:uid."),
						new PapException(FailureReason.PAP_REJECTED_POLICY, "The PAP rejected policy p-2.")));

		assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
	}

	@Test
	public void aMessageWithPercentSignsDoesNotBreakTheAnswer() {
		HttpResponse<ErrorVO> response = handler.handle(HttpRequest.POST("/listener/event", "{}"),
				new IllegalArgumentException("100% invalid"));

		assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
		assertEquals("100% invalid", response.body().getMessage());
	}

	@Test
	public void theBodyOfARemoteIsInTheAnswerButNotInTheWarning() {
		Logger logger = (Logger) LoggerFactory.getLogger(CatchAllExceptionHandler.class);
		Level before = logger.getLevel();
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		logger.setLevel(Level.INFO);
		try {
			HttpResponse<ErrorVO> response = handler.handle(HttpRequest.POST("/pap/validate", "{}"),
					new PapOperationException(FailureReason.REMOTE_REJECTED_REQUEST, HttpStatus.BAD_REQUEST, "The remote rejected the request.",
							new HttpClientResponseException("Bad Request", HttpResponse.status(HttpStatus.BAD_REQUEST).body("invalid, got authorization: Bearer secret-token"))));

			assertTrue(response.body().getMessage().contains("Bearer secret-token"), "The caller needs the reason of the remote: " + response.body().getMessage());
			assertEquals(1, appender.list.size());
			String logged = appender.list.get(0).getFormattedMessage();
			assertTrue(logged.contains("status=400"), logged);
			assertTrue(!logged.contains("secret-token"), logged);
		} finally {
			logger.detachAppender(appender);
			logger.setLevel(before);
		}
	}

	@Test
	public void theBodyOfTheLocalPapIsStillInTheWarning() {
		Logger logger = (Logger) LoggerFactory.getLogger(CatchAllExceptionHandler.class);
		Level before = logger.getLevel();
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		logger.setLevel(Level.INFO);
		try {
			handler.handle(HttpRequest.POST("/pap/validate", "{}"),
					new PapOperationException(FailureReason.PAP_REJECTED_REQUEST, HttpStatus.BAD_REQUEST, "The PAP rejected the request.",
							new HttpClientResponseException("Bad Request", HttpResponse.status(HttpStatus.BAD_REQUEST).body("placeholder KEY is not used"))));

			assertTrue(appender.list.get(0).getFormattedMessage().contains("body=placeholder KEY is not used"));
		} finally {
			logger.detachAppender(appender);
			logger.setLevel(before);
		}
	}
}
