package org.fiware.iam.pap;

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpResponse;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import org.fiware.iam.configuration.GeneralProperties;
import org.fiware.iam.odrl.pap.api.UiApiClient;
import org.fiware.iam.odrl.pap.model.MappingsVO;
import org.fiware.iam.odrl.pap.model.ValidationRequestVO;
import org.fiware.iam.odrl.pap.model.ValidationResponseVO;
import org.fiware.iam.pap.PapOperationFailures.Target;
import reactor.core.publisher.Mono;

/**
 * Policy validation and the supported mappings of the PAP.
 */
@Requires(condition = GeneralProperties.PapCondition.class)
@Singleton
@RequiredArgsConstructor
public class PapValidationAdapter {

	private final UiApiClient uiClient;

	public Mono<HttpResponse<ValidationResponseVO>> validatePolicy(ValidationRequestVO request) {
		// deferred, so that a failure while preparing the call is signalled through the returned Mono like any other
		return PapOperationFailures.guard(Target.PAP, "validate a policy", Mono.defer(() -> uiClient.validatePolicy(request)), true);
	}

	public Mono<HttpResponse<MappingsVO>> getMappings() {
		return PapOperationFailures.guard(Target.PAP, "get the mappings", Mono.defer(uiClient::getMappings), true);
	}
}
