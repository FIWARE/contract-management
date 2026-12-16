package org.fiware.iam.pap;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.PapOperationException;
import org.fiware.iam.logging.DownstreamError;
import org.fiware.iam.pap.PapOperationFailures.Target;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PapOperationFailuresTest {

	private static final String WHAT = "create a template";

	static Stream<Arguments> downstreamStatuses() {
		return Stream.of(
				Arguments.of(Target.PAP, 400, HttpStatus.BAD_REQUEST, FailureReason.PAP_REJECTED_REQUEST),
				Arguments.of(Target.PAP, 404, HttpStatus.NOT_FOUND, FailureReason.PAP_REJECTED_REQUEST),
				Arguments.of(Target.PAP, 409, HttpStatus.CONFLICT, FailureReason.PAP_REJECTED_REQUEST),
				Arguments.of(Target.PAP, 422, HttpStatus.UNPROCESSABLE_ENTITY, FailureReason.PAP_REJECTED_REQUEST),
				// not something the caller can fix, and not a credential of ours
				Arguments.of(Target.PAP, 401, HttpStatus.BAD_GATEWAY, FailureReason.PAP_REQUEST_FAILED),
				Arguments.of(Target.PAP, 500, HttpStatus.BAD_GATEWAY, FailureReason.PAP_REQUEST_FAILED),
				Arguments.of(Target.PAP, 503, HttpStatus.BAD_GATEWAY, FailureReason.PAP_REQUEST_FAILED),
				Arguments.of(Target.REMOTE, 400, HttpStatus.BAD_REQUEST, FailureReason.REMOTE_REJECTED_REQUEST),
				Arguments.of(Target.REMOTE, 404, HttpStatus.NOT_FOUND, FailureReason.REMOTE_REJECTED_REQUEST),
				Arguments.of(Target.REMOTE, 401, HttpStatus.BAD_GATEWAY, FailureReason.REMOTE_CREDENTIAL_REJECTED),
				Arguments.of(Target.REMOTE, 403, HttpStatus.BAD_GATEWAY, FailureReason.REMOTE_CREDENTIAL_REJECTED),
				Arguments.of(Target.REMOTE, 429, HttpStatus.BAD_GATEWAY, FailureReason.REMOTE_REQUEST_FAILED),
				Arguments.of(Target.REMOTE, 500, HttpStatus.BAD_GATEWAY, FailureReason.REMOTE_REQUEST_FAILED));
	}

	@ParameterizedTest
	@MethodSource("downstreamStatuses")
	void aThrownDownstreamErrorIsPassedOnOrAnsweredWith502(Target target, int downstreamStatus, HttpStatus expectedStatus, FailureReason expectedReason) {
		HttpClientResponseException cause = new HttpClientResponseException("failed",
				HttpResponse.status(HttpStatus.valueOf(downstreamStatus)).body("placeholder KEY is not used"));

		PapOperationException exception = assertThrows(PapOperationException.class,
				() -> PapOperationFailures.guard(target, WHAT, Mono.<HttpResponse<String>>error(cause), true).block());

		assertEquals(expectedStatus, exception.getStatus());
		assertEquals(expectedReason, exception.getReason());
		// what the downstream said is what tells the caller and the operator what is wrong
		String reason = DownstreamError.reason(exception);
		assertTrue(reason.contains("status=" + downstreamStatus), reason);
		assertTrue(reason.contains("placeholder KEY is not used"), reason);
		assertSame(cause, exception.getCause());
	}

	@ParameterizedTest
	@MethodSource("downstreamStatuses")
	void anErrorAnswerIsClassifiedLikeAThrownError(Target target, int downstreamStatus, HttpStatus expectedStatus, FailureReason expectedReason) {
		HttpResponse<String> answer = HttpResponse.<String>status(HttpStatus.valueOf(downstreamStatus)).body("some reason");

		PapOperationException exception = assertThrows(PapOperationException.class,
				() -> PapOperationFailures.guard(target, WHAT, Mono.just(answer), true).block());

		assertEquals(expectedStatus, exception.getStatus());
		assertEquals(expectedReason, exception.getReason());
		assertTrue(DownstreamError.reason(exception).contains("some reason"), DownstreamError.reason(exception));
	}

	@Test
	void anErrorInsideAWrappingExceptionIsFound() {
		HttpClientResponseException inner = new HttpClientResponseException("failed", HttpResponse.status(HttpStatus.NOT_FOUND).body("unknown"));

		PapOperationException exception = assertThrows(PapOperationException.class,
				() -> PapOperationFailures.guard(Target.PAP, WHAT, Mono.<HttpResponse<String>>error(new RuntimeException("wrapped", inner)), true).block());

		assertEquals(HttpStatus.NOT_FOUND, exception.getStatus());
	}

	@ParameterizedTest
	@MethodSource("targets")
	void anUnreachableDownstreamIsABadGateway(Target target) {
		ConnectException cause = new ConnectException("Connection refused");

		PapOperationException exception = assertThrows(PapOperationException.class,
				() -> PapOperationFailures.guard(target, WHAT, Mono.<HttpResponse<String>>error(cause), true).block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
		assertEquals(target.getFailed(), exception.getReason());
		assertSame(cause, exception.getCause());
	}

	@ParameterizedTest
	@MethodSource("targets")
	void noAnswerAtAllIsABadGateway(Target target) {
		PapOperationException exception = assertThrows(PapOperationException.class,
				() -> PapOperationFailures.guard(target, WHAT, Mono.<HttpResponse<String>>empty(), true).block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
		assertEquals(target.getFailed(), exception.getReason());
	}

	@Test
	void aSuccessWithoutTheExpectedBodyIsABadGateway() {
		PapOperationException exception = assertThrows(PapOperationException.class,
				() -> PapOperationFailures.guard(Target.REMOTE, WHAT, Mono.just(HttpResponse.<String>status(HttpStatus.CREATED)), true).block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
		assertEquals(FailureReason.REMOTE_REQUEST_FAILED, exception.getReason());
		assertTrue(exception.getMessage().contains("without the expected body"), exception.getMessage());
	}

	@Test
	void aRedirectIsNotASuccess() {
		PapOperationException exception = assertThrows(PapOperationException.class,
				() -> PapOperationFailures.guard(Target.PAP, WHAT, Mono.just(HttpResponse.<String>status(HttpStatus.FOUND)), false).block());

		assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatus());
		assertTrue(exception.getMessage().contains("unexpected status 302"), exception.getMessage());
	}

	@Test
	void aSuccessIsPassedOnUntouched() {
		HttpResponse<String> created = HttpResponse.<String>status(HttpStatus.CREATED).body("template");
		HttpResponse<String> deleted = HttpResponse.status(HttpStatus.NO_CONTENT);

		assertSame(created, PapOperationFailures.guard(Target.PAP, WHAT, Mono.just(created), true).block());
		// nothing is expected from a delete
		assertSame(deleted, PapOperationFailures.guard(Target.PAP, WHAT, Mono.just(deleted), false).block());
	}

	@Test
	void anAlreadyClassifiedFailureIsNotWrappedAgain() {
		PapOperationException original = new PapOperationException(FailureReason.PAP_OPERATION_UNAVAILABLE, HttpStatus.NOT_IMPLEMENTED, "disabled");

		PapOperationException exception = assertThrows(PapOperationException.class,
				() -> PapOperationFailures.guard(Target.PAP, WHAT, Mono.<HttpResponse<String>>error(original), true).block());

		assertSame(original, exception);
	}

	static Stream<Target> targets() {
		return Stream.of(Target.values());
	}
}
