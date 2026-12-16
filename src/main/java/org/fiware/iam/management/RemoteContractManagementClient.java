package org.fiware.iam.management;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import jakarta.inject.Singleton;
import org.fiware.iam.configuration.GeneralProperties;
import org.fiware.iam.domain.ContractManagement;
import org.fiware.iam.http.NoRedirectHttpClientConfiguration;
import org.fiware.iam.http.SinkAuthHandler;
import org.fiware.iam.pap.PapOperationFailures;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.Optional;
import java.util.function.Function;

import static org.fiware.iam.http.Oid4VpAuthHandler.CLIENT_ID_ATTRIBUTE;
import static org.fiware.iam.http.Oid4VpAuthHandler.SCOPE_ATTRIBUTE;

/**
 * Sends an operation to a contract management the caller of CM has chosen. Neither the request nor the OID4VP flow follows a
 * redirect, so that contract management cannot move the call or the token to another host.
 */
@Requires(condition = GeneralProperties.CentralMarketplaceCondition.class)
@Singleton
public class RemoteContractManagementClient {

	private final HttpClient httpClient;
	// only use authentication if a handler is provided
	private final Optional<SinkAuthHandler> authHandler;

	public RemoteContractManagementClient(@Client(configuration = NoRedirectHttpClientConfiguration.class) HttpClient httpClient,
			Optional<SinkAuthHandler> authHandler) {
		this.httpClient = httpClient;
		this.authHandler = authHandler;
	}

	/**
	 * Sends an operation to the given contract management, with the credential for its client id and scope.
	 * Every failure - a rejection, the credential not being accepted, an unreachable or unreadable answer - is signalled
	 * as a {@link org.fiware.iam.exception.PapOperationException}. The path has to be encoded already.
	 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	public <T> Mono<HttpResponse<T>> forward(ContractManagement contractManagement, HttpMethod method, String path,
			@Nullable Object body, Argument<T> responseType, String what) {
		return Mono.defer(() -> {
			MutableHttpRequest<Object> request = HttpRequest.create(method, getUri(contractManagement.getAddress(), path).toString())
					.accept(MediaType.APPLICATION_JSON_TYPE);
			if (body != null) {
				request.body(body);
			}
			request.setAttribute(SCOPE_ATTRIBUTE, contractManagement.getScope());
			request.setAttribute(CLIENT_ID_ATTRIBUTE, contractManagement.getClientId());
			// an error status is an answer to be classified, also when it is the answer to the retry with a new token
			Function<MutableHttpRequest<?>, Mono<HttpResponse>> executor = req -> Mono.from(httpClient.exchange(req, responseType))
					.map(response -> (HttpResponse) response)
					.onErrorResume(HttpClientResponseException.class, e -> Mono.just((HttpResponse) e.getResponse()));
			Mono<HttpResponse> answer = authHandler
					.map(handler -> handler.executeWithAuth(request, executor))
					.orElseGet(() -> executor.apply(request));
			return PapOperationFailures.guard(PapOperationFailures.Target.REMOTE, what + " at " + contractManagement.getAddress(),
					answer.map(response -> (HttpResponse<T>) response), !Argument.STRING.equals(responseType));
		});
	}

	private URI getUri(String address, String path) {
		return URI.create(address.endsWith("/") ? address.substring(0, address.length() - 1) + path : address + path);
	}
}
