package org.fiware.iam.exception;

import io.micronaut.http.HttpStatus;
import lombok.Getter;

/**
 * Failure of a template operation, carrying the status it is answered with: the one of the odrl-pap or remote contract
 * management if they rejected the request, 502 if they failed, 501 if the instance is not configured for the operation.
 */
@Getter
public class PapOperationException extends ContractManagementException {

	private final HttpStatus status;

	public PapOperationException(FailureReason reason, HttpStatus status, String message) {
		this(reason, status, message, null);
	}

	public PapOperationException(FailureReason reason, HttpStatus status, String message, Throwable cause) {
		super(reason, message, cause);
		this.status = status;
	}
}
