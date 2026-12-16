package org.fiware.iam.pap;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.PapOperationException;
import org.fiware.iam.http.HttpResponses;
import reactor.core.publisher.Mono;

import java.util.Optional;
import java.util.Set;

/**
 * Turns whatever goes wrong while a template operation is executed downstream into a {@link PapOperationException} that
 * carries the status to answer with: the downstream's own if it rejected the request (the caller can fix it), 502 if
 * it failed, could not be reached, did not accept the credential or answered something unusable.
 */
public final class PapOperationFailures {

	/**
	 * Statuses of a downstream that tell the caller what is wrong with the request, they are answered as they are.
	 */
	private static final Set<Integer> PASSED_ON = Set.of(400, 404, 409, 422);
	private static final Set<Integer> CREDENTIAL_REJECTED = Set.of(401, 403);
	private static final int MAX_CAUSE_DEPTH = 10;

	private PapOperationFailures() {
	}

	/**
	 * Suffix of a description of an operation, naming the service it is scoped to (if any).
	 */
	public static String inService(@Nullable String serviceId) {
		return serviceId == null ? "" : " of service " + serviceId;
	}

	/**
	 * The downstream a template operation is executed at.
	 */
	@Getter
	@RequiredArgsConstructor
	public enum Target {
		PAP("The PAP", FailureReason.PAP_REJECTED_REQUEST, FailureReason.PAP_REQUEST_FAILED),
		REMOTE("The remote contract management", FailureReason.REMOTE_REJECTED_REQUEST, FailureReason.REMOTE_REQUEST_FAILED);

		private final String label;
		private final FailureReason rejected;
		private final FailureReason failed;
	}

	/**
	 * Checks the answer of the downstream and maps every failure, including the ones that never became an answer
	 * (connection refused, timeout, unreadable body, an empty answer), to a {@link PapOperationException}.
	 */
	public static <T> Mono<HttpResponse<T>> guard(Target target, String what, Mono<HttpResponse<T>> call, boolean bodyExpected) {
		return call
				.map(response -> requireSuccess(target, what, response, bodyExpected))
				.switchIfEmpty(Mono.error(() -> new PapOperationException(target.getFailed(), HttpStatus.BAD_GATEWAY,
						"%s did not answer the request to %s.".formatted(target.getLabel(), what))))
				.onErrorMap(t -> classify(target, what, t));
	}

	static <T> HttpResponse<T> requireSuccess(Target target, String what, HttpResponse<T> response, boolean bodyExpected) {
		if (response.getStatus().getCode() >= 400) {
			// carried as the cause, so the status and body of the answer are part of the log line and the error message
			throw classify(target, what, new HttpClientResponseException(
					"%s answered with %s.".formatted(target.getLabel(), response.getStatus()), response));
		}
		if (!HttpResponses.isSuccess(response)) {
			throw new PapOperationException(target.getFailed(), HttpStatus.BAD_GATEWAY,
					"%s answered the request to %s with the unexpected status %s.".formatted(target.getLabel(), what, response.getStatus().getCode()));
		}
		if (bodyExpected && response.getBody().isEmpty()) {
			throw new PapOperationException(target.getFailed(), HttpStatus.BAD_GATEWAY,
					"%s answered the request to %s with %s, but without the expected body.".formatted(target.getLabel(), what, response.getStatus().getCode()));
		}
		return response;
	}

	static PapOperationException classify(Target target, String what, Throwable throwable) {
		if (throwable instanceof PapOperationException templateException) {
			return templateException;
		}
		return findResponseException(throwable)
				.map(hcre -> classify(target, what, hcre.getStatus(), throwable))
				.orElseGet(() -> new PapOperationException(target.getFailed(), HttpStatus.BAD_GATEWAY,
						"%s could not be reached or answered unreadably to the request to %s.".formatted(target.getLabel(), what), throwable));
	}

	private static PapOperationException classify(Target target, String what, HttpStatus status, Throwable cause) {
		if (PASSED_ON.contains(status.getCode())) {
			return new PapOperationException(target.getRejected(), status,
					"%s rejected the request to %s.".formatted(target.getLabel(), what), cause);
		}
		if (target == Target.REMOTE && CREDENTIAL_REJECTED.contains(status.getCode())) {
			// not a fault of the caller: it is our credential that was not accepted
			return new PapOperationException(FailureReason.REMOTE_CREDENTIAL_REJECTED, HttpStatus.BAD_GATEWAY,
					"%s did not accept the credential for the request to %s.".formatted(target.getLabel(), what), cause);
		}
		return new PapOperationException(target.getFailed(), HttpStatus.BAD_GATEWAY,
				"%s failed to %s.".formatted(target.getLabel(), what), cause);
	}

	private static Optional<HttpClientResponseException> findResponseException(Throwable throwable) {
		Throwable current = throwable;
		for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
			if (current instanceof HttpClientResponseException hcre) {
				return Optional.of(hcre);
			}
			current = current.getCause();
		}
		return Optional.empty();
	}
}
