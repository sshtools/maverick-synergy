package com.sshtools.sshd;

/*-
 * #%L
 * Maverick Synergy SSHD
 * %%
 * Copyright (C) 2002 - 2026 JADAPTIVE Limited
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Lesser Public License for more details.
 * 
 * You should have received a copy of the GNU General Lesser Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/lgpl-3.0.html>.
 * #L%
 */

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashSet;
import java.util.Set;

import com.sshtools.common.auth.AuthenticationMechanismFactory;
import com.sshtools.common.auth.Authenticator;
import com.sshtools.common.auth.HomeDirectoryProvider;
import com.sshtools.common.auth.UsernamePolicy;
import com.sshtools.common.ssh.SshConnection;

final class UserHomeResolver {

	private static final Set<String> AUTHENTICATION_METHODS =
			Set.of("password", "publickey", "keyboard-interactive");

	private UserHomeResolver() {
	}

	static Path resolve(SshConnection connection) throws IOException {
		String username = UsernamePolicy.requireValid(connection.getUsername());
		AuthenticationMechanismFactory<?> factory =
				connection.getContext().getPolicy(AuthenticationMechanismFactory.class);
		if (factory != null) {
			Set<Authenticator> providers = new LinkedHashSet<>();
			for (String method : AUTHENTICATION_METHODS) {
				try {
					for (Authenticator provider : factory.getProviders(method, connection)) {
						providers.add(provider);
					}
				} catch (IllegalArgumentException ignored) {
					// The method may not be configured.
				}
			}
			for (Authenticator provider : providers) {
				if (provider instanceof HomeDirectoryProvider homeProvider) {
					Path home = homeProvider.getHomeDirectory(username, connection);
					if (home != null) {
						if (!home.isAbsolute()) {
							throw new IOException("Provider returned an invalid home directory");
						}
						return home.normalize();
					}
				}
			}
		}
		return Paths.get("/home", username).toAbsolutePath().normalize();
	}
}
