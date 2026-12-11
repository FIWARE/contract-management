package org.fiware.iam.http;

import io.micronaut.http.client.DefaultHttpClientConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NoRedirectHttpClientConfigurationTest {

	@Test
	void aRedirectIsNeverFollowedWhateverTheGlobalSettingsSay() {
		DefaultHttpClientConfiguration defaults = new DefaultHttpClientConfiguration();
		defaults.setFollowRedirects(true);

		assertTrue(defaults.isFollowRedirects());
		assertFalse(new NoRedirectHttpClientConfiguration(defaults).isFollowRedirects());
	}
}
