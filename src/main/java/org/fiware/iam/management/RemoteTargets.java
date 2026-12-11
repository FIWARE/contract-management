package org.fiware.iam.management;

import io.micronaut.core.annotation.Nullable;
import org.fiware.iam.cm.model.RemoteContractManagementVO;
import org.fiware.iam.domain.ContractManagement;
import org.fiware.iam.exception.FailureReason;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Reads the remote contract management of a PAP operation from the body or the query of a request, and checks it before
 * anything is sent: a mistake in it is the caller's, answered with 400.
 */
public final class RemoteTargets {

	private static final String QUERY_SOURCE = "the query parameters cmAddress, cmClientId and cmScope";
	private static final String BODY_SOURCE = "contractManagement";

	private RemoteTargets() {
	}

	public static IllegalArgumentException invalid(String message) {
		// invalid input of the caller - answered with 400
		return new IllegalArgumentException(FailureReason.PAP_REQUEST_INVALID.format(message));
	}

	/**
	 * The remote of a body, empty if there is none. An object that is there has to be complete.
	 */
	public static Optional<ContractManagement> fromBody(@Nullable RemoteContractManagementVO remote) {
		return remote == null ? Optional.empty()
				: Optional.of(validated(remote.getAddress(), remote.getClientId(), remote.getScope(), BODY_SOURCE));
	}

	/**
	 * The remote of the query parameters: none given at all means local, partly given is a mistake of the caller.
	 */
	public static Optional<ContractManagement> fromQuery(@Nullable String address, @Nullable String clientId, @Nullable Collection<String> scope) {
		if (isBlank(address) && isBlank(clientId) && (scope == null || scope.isEmpty())) {
			return Optional.empty();
		}
		return Optional.of(validated(address, clientId, scope, QUERY_SOURCE));
	}

	private static ContractManagement validated(@Nullable String address, @Nullable String clientId, @Nullable Collection<String> scope, String source) {
		List<String> missing = new ArrayList<>();
		if (isBlank(address)) {
			missing.add("address");
		}
		if (isBlank(clientId)) {
			missing.add("clientId");
		}
		if (scope == null || scope.isEmpty()) {
			missing.add("scope");
		}
		if (!missing.isEmpty()) {
			throw invalid("The remote contract management in %s is incomplete, missing: %s.".formatted(source, String.join(", ", missing)));
		}
		if (scope.stream().anyMatch(RemoteTargets::isBlank)) {
			throw invalid("The scope of the remote contract management in %s contains a blank entry.".formatted(source));
		}
		Set<String> stripped = new LinkedHashSet<>();
		scope.forEach(entry -> stripped.add(entry.strip()));
		return new ContractManagement(false, requireHttpUrl(address.strip(), source), clientId.strip(), stripped);
	}

	private static String requireHttpUrl(String address, String source) {
		URI uri;
		try {
			uri = URI.create(address);
		} catch (IllegalArgumentException e) {
			throw invalid("The address of the remote contract management in %s is not a valid URL.".formatted(source));
		}
		if (uri.getHost() == null || uri.getScheme() == null || !Set.of("http", "https").contains(uri.getScheme().toLowerCase())) {
			throw invalid("The address of the remote contract management in %s has to be an http(s) URL with a host.".formatted(source));
		}
		if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
			throw invalid("The address of the remote contract management in %s must not contain credentials, a query or a fragment.".formatted(source));
		}
		return address;
	}

	private static boolean isBlank(@Nullable String value) {
		return value == null || value.isBlank();
	}
}
