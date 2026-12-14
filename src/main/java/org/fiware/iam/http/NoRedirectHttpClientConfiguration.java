package org.fiware.iam.http;

import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClientConfiguration;
import jakarta.inject.Singleton;

/**
 * Client settings for calls to a host the caller of CM has chosen: the global client settings, but never following a redirect,
 * so such a host cannot point CM (and the token it sends) at another, e.g. internal, host. Set in code, so no configuration file
 * can turn it off.
 */
@Singleton
public class NoRedirectHttpClientConfiguration extends HttpClientConfiguration {

	private final ConnectionPoolConfiguration connectionPoolConfiguration;

	public NoRedirectHttpClientConfiguration(DefaultHttpClientConfiguration defaults) {
		super(defaults);
		this.connectionPoolConfiguration = defaults.getConnectionPoolConfiguration();
		setFollowRedirects(false);
	}

	@Override
	public ConnectionPoolConfiguration getConnectionPoolConfiguration() {
		return connectionPoolConfiguration;
	}
}
