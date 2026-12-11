package org.fiware.iam.pap;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpResponse;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import org.fiware.iam.configuration.GeneralProperties;
import org.fiware.iam.odrl.pap.api.ServiceApiClient;
import org.fiware.iam.odrl.pap.api.TemplateApiClient;
import org.fiware.iam.odrl.pap.model.TemplateCreateVO;
import org.fiware.iam.odrl.pap.model.TemplateVO;
import org.fiware.iam.pap.PapOperationFailures.Target;

import reactor.core.publisher.Mono;

import java.util.List;
import java.util.function.Supplier;

/**
 * Template operations at the PAP, general ones and the ones scoped to a service (serviceId given).
 */
@Requires(condition = GeneralProperties.PapCondition.class)
@Singleton
@RequiredArgsConstructor
public class PapTemplateAdapter {

	private final TemplateApiClient templateClient;
	private final ServiceApiClient serviceClient;

	public Mono<HttpResponse<TemplateVO>> createTemplate(@Nullable String serviceId, TemplateCreateVO template) {
		return guard("create a template" + inService(serviceId), true,
				() -> serviceId == null ? templateClient.createTemplate(template) : serviceClient.createServiceTemplate(serviceId, template));
	}

	public Mono<HttpResponse<List<TemplateVO>>> getTemplates(@Nullable String serviceId, @Nullable Integer page, @Nullable Integer pageSize) {
		return guard("list the templates" + inService(serviceId), true,
				() -> serviceId == null ? templateClient.getTemplates(page, pageSize) : serviceClient.getServiceTemplates(serviceId, page, pageSize));
	}

	public Mono<HttpResponse<TemplateVO>> getTemplate(@Nullable String serviceId, String templateId) {
		return guard("get template " + templateId + inService(serviceId), true,
				() -> serviceId == null ? templateClient.getTemplateById(templateId) : serviceClient.getServiceTemplateById(serviceId, templateId));
	}

	public Mono<HttpResponse<TemplateVO>> updateTemplate(@Nullable String serviceId, String templateId, TemplateCreateVO template) {
		return guard("update template " + templateId + inService(serviceId), true,
				() -> serviceId == null ? templateClient.updateTemplate(templateId, template) : serviceClient.updateServiceTemplate(serviceId, templateId, template));
	}

	public Mono<HttpResponse<Object>> deleteTemplate(@Nullable String serviceId, String templateId) {
		return guard("delete template " + templateId + inService(serviceId), false,
				() -> serviceId == null ? templateClient.deleteTemplateById(templateId) : serviceClient.deleteServiceTemplateById(serviceId, templateId));
	}

	private static <T> Mono<HttpResponse<T>> guard(String what, boolean bodyExpected, Supplier<Mono<HttpResponse<T>>> call) {
		// deferred, so that a failure while preparing the call is signalled through the returned Mono like any other
		return PapOperationFailures.guard(Target.PAP, what, Mono.defer(call), bodyExpected);
	}

	private static String inService(@Nullable String serviceId) {
		return PapOperationFailures.inService(serviceId);
	}
}
