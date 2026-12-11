package org.fiware.iam.pap;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.fiware.iam.cm.model.MappingsVO;
import org.fiware.iam.cm.model.PolicyValidationVO;
import org.fiware.iam.cm.model.TemplateCreateVO;
import org.fiware.iam.cm.model.TemplateDeleteRequestVO;
import org.fiware.iam.cm.model.TemplateRequestVO;
import org.fiware.iam.cm.model.TemplateVO;
import org.fiware.iam.cm.model.ValidationRequestVO;
import org.fiware.iam.cm.model.ValidationResponseVO;
import org.fiware.iam.domain.ContractManagement;
import org.fiware.iam.exception.FailureReason;
import org.fiware.iam.exception.PapOperationException;
import org.fiware.iam.management.RemoteContractManagementClient;
import org.fiware.iam.management.RemoteTargets;
import reactor.core.publisher.Mono;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Executes the operations on policy templates, policy validation and mappings at the local PAP or, if a remote contract
 * management is given, sends the same operation to that contract management, which executes it at its own PAP.
 */
@Singleton
@RequiredArgsConstructor
@Slf4j
public class PapService {

	/**
	 * Prefix of all paths of the API, also of the remote contract management the operations are sent to.
	 */
	static final String PAP_PATH = "/pap";

	private static final Argument<TemplateVO> TEMPLATE = Argument.of(TemplateVO.class);
	private static final Argument<List<TemplateVO>> TEMPLATES = Argument.listOf(TemplateVO.class);
	private static final Argument<ValidationResponseVO> VALIDATION_RESPONSE = Argument.of(ValidationResponseVO.class);
	private static final Argument<MappingsVO> MAPPINGS = Argument.of(MappingsVO.class);

	private final Optional<PapTemplateAdapter> templateAdapter;
	private final Optional<PapValidationAdapter> validationAdapter;
	private final Optional<RemoteContractManagementClient> remoteClient;
	private final PapMapper mapper;

	// templates

	public Mono<HttpResponse<TemplateVO>> createTemplate(@Nullable String serviceId, @Nullable TemplateRequestVO request) {
		return Mono.defer(() -> {
			requireServiceId(serviceId);
			TemplateCreateVO template = requireTemplate(request);
			Optional<ContractManagement> remote = RemoteTargets.fromBody(request.getContractManagement());
			String what = "create a template" + PapOperationFailures.inService(serviceId);
			return execute(remote, HttpMethod.POST, templatePath(serviceId, null), remoteBody(template), TEMPLATE, what,
					() -> local(templateAdapter).createTemplate(serviceId, mapper.toPap(template)).map(response -> mapBody(response, mapper::toCm)))
					.doOnNext(response -> log.info("Template {}: created{} {}.", response.body().getId(), PapOperationFailures.inService(serviceId), where(remote)));
		});
	}

	public Mono<HttpResponse<List<TemplateVO>>> getTemplates(@Nullable String serviceId, @Nullable Integer page, @Nullable Integer pageSize,
			@Nullable String cmAddress, @Nullable String cmClientId, @Nullable Collection<String> cmScope) {
		return Mono.defer(() -> {
			requireServiceId(serviceId);
			requirePaging(page, pageSize);
			Optional<ContractManagement> remote = RemoteTargets.fromQuery(cmAddress, cmClientId, cmScope);
			String what = "list the templates" + PapOperationFailures.inService(serviceId);
			return execute(remote, HttpMethod.GET, templatePath(serviceId, null) + query(page, pageSize), null, TEMPLATES, what,
					() -> local(templateAdapter).getTemplates(serviceId, page, pageSize).map(response -> mapBody(response, mapper::toCm)))
					.doOnNext(response -> log.debug("Listed {} templates{} {}.", response.body().size(), PapOperationFailures.inService(serviceId), where(remote)));
		});
	}

	public Mono<HttpResponse<TemplateVO>> getTemplate(@Nullable String serviceId, String templateId,
			@Nullable String cmAddress, @Nullable String cmClientId, @Nullable Collection<String> cmScope) {
		return Mono.defer(() -> {
			requireServiceId(serviceId);
			requireTemplateId(templateId);
			Optional<ContractManagement> remote = RemoteTargets.fromQuery(cmAddress, cmClientId, cmScope);
			String what = "get template " + templateId + PapOperationFailures.inService(serviceId);
			return execute(remote, HttpMethod.GET, templatePath(serviceId, templateId), null, TEMPLATE, what,
					() -> local(templateAdapter).getTemplate(serviceId, templateId).map(response -> mapBody(response, mapper::toCm)));
		});
	}

	public Mono<HttpResponse<TemplateVO>> updateTemplate(@Nullable String serviceId, String templateId, @Nullable TemplateRequestVO request) {
		return Mono.defer(() -> {
			requireServiceId(serviceId);
			requireTemplateId(templateId);
			TemplateCreateVO template = requireTemplate(request);
			Optional<ContractManagement> remote = RemoteTargets.fromBody(request.getContractManagement());
			String what = "update template " + templateId + PapOperationFailures.inService(serviceId);
			return execute(remote, HttpMethod.PUT, templatePath(serviceId, templateId), remoteBody(template), TEMPLATE, what,
					() -> local(templateAdapter).updateTemplate(serviceId, templateId, mapper.toPap(template)).map(response -> mapBody(response, mapper::toCm)))
					.doOnNext(response -> log.info("Template {}: updated{} {}.", templateId, PapOperationFailures.inService(serviceId), where(remote)));
		});
	}

	public Mono<HttpResponse<Object>> deleteTemplate(@Nullable String serviceId, String templateId, @Nullable TemplateDeleteRequestVO request) {
		return Mono.defer(() -> {
			requireServiceId(serviceId);
			requireTemplateId(templateId);
			Optional<ContractManagement> remote = RemoteTargets.fromBody(request == null ? null : request.getContractManagement());
			String what = "delete template " + templateId + PapOperationFailures.inService(serviceId);
			Mono<HttpResponse<String>> forwarded = remote
					.map(management -> contractManagement().forward(management, HttpMethod.DELETE, templatePath(serviceId, templateId), null, Argument.STRING, what))
					.orElse(null);
			Mono<HttpResponse<Object>> answer = forwarded != null
					? forwarded.map(response -> HttpResponse.<Object>status(response.getStatus()))
					: local(templateAdapter).deleteTemplate(serviceId, templateId).map(response -> HttpResponse.<Object>status(response.getStatus()));
			return answer.doOnNext(response -> log.info("Template {}: deleted{} {}.", templateId, PapOperationFailures.inService(serviceId), where(remote)));
		});
	}

	// validation and mappings

	public Mono<HttpResponse<ValidationResponseVO>> validatePolicy(@Nullable ValidationRequestVO request) {
		return Mono.defer(() -> {
			PolicyValidationVO validation = requireValidation(request);
			Optional<ContractManagement> remote = RemoteTargets.fromBody(request.getContractManagement());
			// the policy and its input are not logged, the input may carry a token
			return execute(remote, HttpMethod.POST, PAP_PATH + "/validate", new ValidationRequestVO().validation(validation), VALIDATION_RESPONSE,
					"validate a policy",
					() -> local(validationAdapter).validatePolicy(mapper.toPap(validation)).map(response -> mapBody(response, mapper::toCm)))
					.doOnNext(response -> log.debug("Validated a policy {}: allow={}.", where(remote), response.body().getAllow()));
		});
	}

	public Mono<HttpResponse<MappingsVO>> getMappings(@Nullable String cmAddress, @Nullable String cmClientId, @Nullable Collection<String> cmScope) {
		return Mono.defer(() -> {
			Optional<ContractManagement> remote = RemoteTargets.fromQuery(cmAddress, cmClientId, cmScope);
			return execute(remote, HttpMethod.GET, PAP_PATH + "/mappings", null, MAPPINGS, "get the mappings",
					() -> local(validationAdapter).getMappings().map(response -> mapBody(response, mapper::toCm)));
		});
	}

	// shared

	private <T> Mono<HttpResponse<T>> execute(Optional<ContractManagement> remote, HttpMethod method, String path, @Nullable Object body,
			Argument<T> responseType, String what, Supplier<Mono<HttpResponse<T>>> local) {
		return remote
				.map(management -> contractManagement().forward(management, method, path, body, responseType, what))
				.orElseGet(local);
	}

	/**
	 * What the remote contract management receives is the same request as this one, without the remote to send it to - it has
	 * to execute it at its own PAP.
	 */
	private static TemplateRequestVO remoteBody(TemplateCreateVO template) {
		return new TemplateRequestVO().template(template);
	}

	private static <A, B> HttpResponse<B> mapBody(HttpResponse<A> response, Function<A, B> mapping) {
		return HttpResponse.<B>status(response.getStatus()).body(mapping.apply(response.body()));
	}

	private static <T> T local(Optional<T> adapter) {
		return adapter.orElseThrow(() -> new PapOperationException(FailureReason.PAP_OPERATION_UNAVAILABLE, HttpStatus.NOT_IMPLEMENTED,
				"The PAP integration is disabled (general.enable-odrl-pap), so the operation cannot be executed at the local PAP."));
	}

	private RemoteContractManagementClient contractManagement() {
		return remoteClient.orElseThrow(() -> new PapOperationException(FailureReason.PAP_OPERATION_UNAVAILABLE, HttpStatus.NOT_IMPLEMENTED,
				"The central marketplace is disabled (general.enable-central-marketplace), so the operation cannot be sent to a remote contract management."));
	}

	private static String where(Optional<ContractManagement> remote) {
		return remote.map(management -> "at the contract management " + management.getAddress()).orElse("at the PAP");
	}

	private static String templatePath(@Nullable String serviceId, @Nullable String templateId) {
		StringBuilder path = new StringBuilder(PAP_PATH);
		if (serviceId != null) {
			path.append("/service/").append(encode(serviceId));
		}
		path.append("/template");
		if (templateId != null) {
			path.append('/').append(encode(templateId));
		}
		return path.toString();
	}

	private static String query(@Nullable Integer page, @Nullable Integer pageSize) {
		List<String> parameters = new ArrayList<>();
		if (page != null) {
			parameters.add("page=" + page);
		}
		if (pageSize != null) {
			parameters.add("pageSize=" + pageSize);
		}
		return parameters.isEmpty() ? "" : "?" + String.join("&", parameters);
	}

	private static String encode(String segment) {
		return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
	}

	private static void requireServiceId(@Nullable String serviceId) {
		if (serviceId != null) {
			requireSegment(serviceId, "service id");
		}
	}

	private static void requireTemplateId(@Nullable String templateId) {
		requireSegment(templateId, "template id");
	}

	/**
	 * A dot segment is not changed by the encoding and would be resolved by whoever receives the path, e.g. {@code /pap/service/../template}
	 * would be the general instead of the service templates.
	 */
	private static void requireSegment(@Nullable String id, String name) {
		if (id == null || id.isBlank()) {
			throw RemoteTargets.invalid("The %s is blank.".formatted(name));
		}
		if (id.strip().equals(".") || id.strip().equals("..")) {
			throw RemoteTargets.invalid("The %s is not valid: '%s' is a relative path segment.".formatted(name, id.strip()));
		}
	}

	private static TemplateCreateVO requireTemplate(@Nullable TemplateRequestVO request) {
		if (request == null || request.getTemplate() == null) {
			throw RemoteTargets.invalid("The request does not contain a template.");
		}
		return request.getTemplate();
	}

	private static void requirePaging(@Nullable Integer page, @Nullable Integer pageSize) {
		if (page != null && page < 0) {
			throw RemoteTargets.invalid("The page has to be 0 or greater, but is %s.".formatted(page));
		}
		if (pageSize != null && pageSize < 1) {
			throw RemoteTargets.invalid("The pageSize has to be 1 or greater, but is %s.".formatted(pageSize));
		}
	}

	private static PolicyValidationVO requireValidation(@Nullable ValidationRequestVO request) {
		if (request == null || request.getValidation() == null) {
			throw RemoteTargets.invalid("The request does not contain a validation.");
		}
		PolicyValidationVO validation = request.getValidation();
		if (validation.getPolicy() == null || validation.getPolicy().isEmpty()) {
			throw RemoteTargets.invalid("The validation does not contain a policy.");
		}
		if (validation.getTestRequest() != null && validation.getJsonInput() != null) {
			throw RemoteTargets.invalid("The validation contains a testRequest and a jsonInput, only one of them is possible.");
		}
		return validation;
	}
}
