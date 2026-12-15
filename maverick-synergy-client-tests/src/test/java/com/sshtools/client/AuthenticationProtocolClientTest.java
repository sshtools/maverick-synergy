package com.sshtools.client;

/*-
 * #%L
 * Client API Tests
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

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;

import org.junit.jupiter.api.Test;

import com.sshtools.common.ssh.SshException;
import com.sshtools.synergy.nio.DisconnectRequestFuture;
import com.sshtools.synergy.ssh.Connection;

class AuthenticationProtocolClientTest {

	@Test
	void callerControlledLoopAdvancesAfterSynchronousFailure() throws IOException, SshException {
		TransportProtocolClient transport = mock(TransportProtocolClient.class);
		@SuppressWarnings("unchecked")
		Connection<SshClientContext> connection = mock(Connection.class);
		SshClientContext context = mock(SshClientContext.class);
		DisconnectRequestFuture disconnectFuture = mock(DisconnectRequestFuture.class);

		when(transport.getConnection()).thenReturn(connection);
		when(transport.getDisconnectFuture()).thenReturn(disconnectFuture);

		AuthenticationProtocolClient protocol = new AuthenticationProtocolClient(transport, context, "test");
		protocol.noneAuthenticator.failure();

		RecordingAuthenticator first = new RecordingAuthenticator("first", true);
		RecordingAuthenticator second = new RecordingAuthenticator("second", true);
		RecordingAuthenticator third = new RecordingAuthenticator("third", false);

		protocol.addAuthentication(first);
		protocol.addAuthentication(second);
		protocol.addAuthentication(third);

		assertEquals(1, first.attempts);
		assertEquals(1, second.attempts);
		assertEquals(1, third.attempts);
		assertSame(third, protocol.currentAuthenticator);
	}

	private static final class RecordingAuthenticator extends SimpleClientAuthenticator {
		private final String name;
		private final boolean completeSynchronously;
		private int attempts;

		private RecordingAuthenticator(String name, boolean completeSynchronously) {
			this.name = name;
			this.completeSynchronously = completeSynchronously;
		}

		@Override
		public void authenticate(TransportProtocolClient transport, String username) {
			attempts++;
			if(completeSynchronously) {
				failure();
			}
		}

		@Override
		public String getName() {
			return name;
		}
	}
}
