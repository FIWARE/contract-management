package org.fiware.iam.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * Machine-readable reasons for a failure while handling an order. The code is part of the exception message
 * (and therefore of the log line and the error response), so a failure can be searched for and matched exactly.
 */
@Getter
@RequiredArgsConstructor
public enum FailureReason {

	ORGANIZATION_NOT_FOUND("organization_not_found"),
	ORGANIZATION_DID_MISSING("organization_did_missing"),
	OFFERING_NOT_RESOLVABLE("offering_not_resolvable"),
	SPECIFICATION_NOT_RESOLVABLE("specification_not_resolvable"),
	QUOTE_NOT_RESOLVABLE("quote_not_resolvable"),
	PROVIDER_NOT_RESOLVABLE("provider_not_resolvable"),
	REMOTE_CONTRACT_MANAGEMENT_MISSING("remote_contract_management_missing"),
	CONFLICTING_POLICIES("conflicting_policies"),
	INVALID_POLICY("invalid_policy"),
	INVALID_SERVICE_POLICY("invalid_service_policy"),
	CONFLICTING_PROVIDERS("conflicting_providers"),
	POLICY_MISSING_UID("policy_missing_uid"),
	POLICY_MISSING_PERMISSION("policy_missing_permission"),
	POLICY_INVALID_ASSIGNEE("policy_invalid_assignee"),
	PAP_REJECTED_POLICY("pap_rejected_policy"),
	PAP_SERVICE_NOT_FOUND("pap_service_not_found"),
	PAP_REQUEST_INVALID("pap_request_invalid"),
	PAP_OPERATION_UNAVAILABLE("pap_operation_unavailable"),
	PAP_REJECTED_REQUEST("pap_rejected_request"),
	PAP_REQUEST_FAILED("pap_request_failed"),
	REMOTE_REJECTED_REQUEST("remote_rejected_request"),
	REMOTE_REQUEST_FAILED("remote_request_failed"),
	REMOTE_CREDENTIAL_REJECTED("remote_credential_rejected"),
	TIL_REJECTED_ISSUER("til_rejected_issuer"),
	TIL_READ_FAILED("til_read_failed"),
	TIL_REVOKE_FAILED("til_revoke_failed"),
	TIL_CAPABILITY_UNVERIFIED("til_capability_unverified"),
	TIL_TOO_OLD("til_too_old"),
	AGREEMENT_FAILED("agreement_failed"),
	RAINBOW_ERROR("rainbow_error"),
	TMFORUM_ERROR("tmforum_error"),
	SUBSCRIPTION_LIMIT_REACHED("subscription_limit_reached"),
	WEBHOOK_HANDSHAKE_FAILED("webhook_handshake_failed"),
	EVENT_DELIVERY_FAILED("event_delivery_failed"),
	EVENT_SUBSCRIPTION_FAILED("event_subscription_failed"),
	TIR_ENUMERATION_FAILED("tir_enumeration_failed"),
	TIR_EMPTY("tir_empty"),
	TIR_MASS_REMOVAL("tir_mass_removal"),
	TIR_LOOKUP_FAILED("tir_lookup_failed"),
	INVALID_EVENT("invalid_event"),
	PARTICIPANT_REMOVAL_FAILED("participant_removal_failed"),
	ADOPTION_INCOMPLETE("adoption_incomplete");

	private final String code;

	/**
	 * Whether the failure is of a contract management the caller of CM has chosen, whose answer is not to be written to the log.
	 */
	public boolean isRemote() {
		return this == REMOTE_REJECTED_REQUEST || this == REMOTE_REQUEST_FAILED || this == REMOTE_CREDENTIAL_REJECTED;
	}

	/**
	 * Prefix the message with the code, the way it is written to logs and responses.
	 */
	public String format(String message) {
		return "[%s] %s".formatted(code, message);
	}
}
