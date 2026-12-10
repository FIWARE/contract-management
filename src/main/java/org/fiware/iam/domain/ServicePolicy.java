package org.fiware.iam.domain;

import io.micronaut.core.annotation.Nullable;

import java.util.Map;

/**
 * An ODRL policy and the PAP service it belongs to; a {@code null} serviceId means the main policy.
 */
public record ServicePolicy(@Nullable String serviceId, Map<String, Object> policy) {
}
