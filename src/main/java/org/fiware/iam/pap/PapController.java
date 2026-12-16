package org.fiware.iam.pap;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Controller;
import lombok.RequiredArgsConstructor;
import org.fiware.iam.cm.api.PapApi;
import org.fiware.iam.cm.model.MappingsVO;
import org.fiware.iam.cm.model.TemplateDeleteRequestVO;
import org.fiware.iam.cm.model.TemplateRequestVO;
import org.fiware.iam.cm.model.TemplateVO;
import org.fiware.iam.cm.model.ValidationRequestVO;
import org.fiware.iam.cm.model.ValidationResponseVO;
import org.fiware.iam.configuration.GeneralProperties;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * Policy templates, policy validation and mappings of the local PAP and, if a remote contract management is given, of its PAP.
 * <p>
 * The parameters that are optional in the API are annotated again: Micronaut does not take over the nullability of the generated interface.
 */
@Requires(condition = GeneralProperties.PapManagementCondition.class)
@Controller("${general.basepath:/}")
@RequiredArgsConstructor
public class PapController implements PapApi {

	private final PapService papService;

	@Override
	public Mono<HttpResponse<TemplateVO>> createTemplate(TemplateRequestVO templateRequestVO) {
		return papService.createTemplate(null, templateRequestVO);
	}

	@Override
	public Mono<HttpResponse<List<TemplateVO>>> getTemplates(Integer page, Integer pageSize, @Nullable String cmAddress, @Nullable String cmClientId, @Nullable List<String> cmScope) {
		return papService.getTemplates(null, page, pageSize, cmAddress, cmClientId, cmScope);
	}

	@Override
	public Mono<HttpResponse<TemplateVO>> getTemplateById(String templateId, @Nullable String cmAddress, @Nullable String cmClientId, @Nullable List<String> cmScope) {
		return papService.getTemplate(null, templateId, cmAddress, cmClientId, cmScope);
	}

	@Override
	public Mono<HttpResponse<TemplateVO>> updateTemplate(String templateId, TemplateRequestVO templateRequestVO) {
		return papService.updateTemplate(null, templateId, templateRequestVO);
	}

	@Override
	public Mono<HttpResponse<Object>> deleteTemplateById(String templateId, @Nullable TemplateDeleteRequestVO templateDeleteRequestVO) {
		return papService.deleteTemplate(null, templateId, templateDeleteRequestVO);
	}

	@Override
	public Mono<HttpResponse<TemplateVO>> createServiceTemplate(String serviceId, TemplateRequestVO templateRequestVO) {
		return papService.createTemplate(serviceId, templateRequestVO);
	}

	@Override
	public Mono<HttpResponse<List<TemplateVO>>> getServiceTemplates(String serviceId, Integer page, Integer pageSize, @Nullable String cmAddress, @Nullable String cmClientId, @Nullable List<String> cmScope) {
		return papService.getTemplates(serviceId, page, pageSize, cmAddress, cmClientId, cmScope);
	}

	@Override
	public Mono<HttpResponse<TemplateVO>> getServiceTemplateById(String serviceId, String templateId, @Nullable String cmAddress, @Nullable String cmClientId, @Nullable List<String> cmScope) {
		return papService.getTemplate(serviceId, templateId, cmAddress, cmClientId, cmScope);
	}

	@Override
	public Mono<HttpResponse<TemplateVO>> updateServiceTemplate(String serviceId, String templateId, TemplateRequestVO templateRequestVO) {
		return papService.updateTemplate(serviceId, templateId, templateRequestVO);
	}

	@Override
	public Mono<HttpResponse<Object>> deleteServiceTemplateById(String serviceId, String templateId, @Nullable TemplateDeleteRequestVO templateDeleteRequestVO) {
		return papService.deleteTemplate(serviceId, templateId, templateDeleteRequestVO);
	}

	@Override
	public Mono<HttpResponse<ValidationResponseVO>> validatePolicy(ValidationRequestVO validationRequestVO) {
		return papService.validatePolicy(validationRequestVO);
	}

	@Override
	public Mono<HttpResponse<MappingsVO>> getMappings(@Nullable String cmAddress, @Nullable String cmClientId, @Nullable List<String> cmScope) {
		return papService.getMappings(cmAddress, cmClientId, cmScope);
	}
}
