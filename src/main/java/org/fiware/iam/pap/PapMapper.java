package org.fiware.iam.pap;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.util.List;

/**
 * Maps between the model of the contract management API and the one of the PAP client, for templates, validation and mappings.
 */
@Mapper(componentModel = "jsr330")
public interface PapMapper {

	@Mapping(target = "unknownProperties", ignore = true)
	org.fiware.iam.odrl.pap.model.TemplateCreateVO toPap(org.fiware.iam.cm.model.TemplateCreateVO template);

	org.fiware.iam.cm.model.TemplateVO toCm(org.fiware.iam.odrl.pap.model.TemplateVO template);

	List<org.fiware.iam.cm.model.TemplateVO> toCm(List<org.fiware.iam.odrl.pap.model.TemplateVO> templates);

	@Mapping(target = "unknownProperties", ignore = true)
	org.fiware.iam.odrl.pap.model.TemplatePlaceholderVO toPap(org.fiware.iam.cm.model.TemplatePlaceholderVO placeholder);

	org.fiware.iam.cm.model.TemplatePlaceholderVO toCm(org.fiware.iam.odrl.pap.model.TemplatePlaceholderVO placeholder);

	@Mapping(target = "unknownProperties", ignore = true)
	org.fiware.iam.odrl.pap.model.ValidationRequestVO toPap(org.fiware.iam.cm.model.PolicyValidationVO validation);

	@Mapping(target = "unknownProperties", ignore = true)
	org.fiware.iam.odrl.pap.model.TestRequestVO toPap(org.fiware.iam.cm.model.TestRequestVO testRequest);

	@Mapping(target = "unknownProperties", ignore = true)
	org.fiware.iam.odrl.pap.model.HeadersVO toPap(org.fiware.iam.cm.model.TestRequestHeadersVO headers);

	@Mapping(target = "unknownProperties", ignore = true)
	org.fiware.iam.odrl.pap.model.GenericJsonInputVO toPap(org.fiware.iam.cm.model.GenericJsonInputVO jsonInput);

	org.fiware.iam.cm.model.ValidationResponseVO toCm(org.fiware.iam.odrl.pap.model.ValidationResponseVO response);

	org.fiware.iam.cm.model.MappingsVO toCm(org.fiware.iam.odrl.pap.model.MappingsVO mappings);

	org.fiware.iam.cm.model.MappingVO toCm(org.fiware.iam.odrl.pap.model.MappingVO mapping);
}
