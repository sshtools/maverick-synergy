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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import com.sshtools.common.auth.AuthenticationMechanismFactory;
import com.sshtools.common.auth.Authenticator;
import com.sshtools.common.auth.HomeDirectoryProvider;
import com.sshtools.common.config.AdaptiveConfiguration;
import com.sshtools.common.ssh.Context;
import com.sshtools.common.ssh.SshConnection;

class UsernameAndHomeSecurityTest {

	@Test
	void rejectsTraversalUsernameBeforeFilesystemInterpolation() throws Exception {
		AdaptiveConfiguration config = AdaptiveConfiguration.getConfiguration(
				"target/username-security.cfg");
		SshConnection connection = mock(SshConnection.class);
		when(connection.getUsername()).thenReturn("../alice");

		assertThrows(IOException.class,
				() -> new AdaptiveConfigFileFactory(config).getFileFactory(connection));
	}

	@Test
	@SuppressWarnings("unchecked")
	void prefersProviderSuppliedHomeDirectory() throws Exception {
		Path providerHome = Path.of("/srv/ssh/alice");
		SshConnection connection = mock(SshConnection.class);
		Context context = mock(Context.class);
		AuthenticationMechanismFactory<Context> factory = mock(AuthenticationMechanismFactory.class);
		Provider provider = new Provider(providerHome);
		when(connection.getUsername()).thenReturn("alice");
		when(connection.getContext()).thenReturn(context);
		when(context.getPolicy(AuthenticationMechanismFactory.class)).thenReturn(factory);
		when(factory.getProviders(anyString(), eq(connection))).thenReturn(new Authenticator[] { provider });

		assertEquals(providerHome, UserHomeResolver.resolve(connection));
	}

	private static final class Provider implements Authenticator, HomeDirectoryProvider {
		private final Path home;

		private Provider(Path home) {
			this.home = home;
		}

		@Override
		public Path getHomeDirectory(String username, SshConnection connection) {
			return home;
		}
	}
}
