package com.sshtools.server.tests;

/*-
 * #%L
 * Server API Tests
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

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;

import org.junit.jupiter.api.Test;

import com.sshtools.server.ConnectionProtocolServer;
import com.sshtools.server.SshServerContext;
import com.sshtools.server.TransportProtocolServer;
import com.sshtools.synergy.ssh.Connection;
import com.sshtools.synergy.ssh.ForwardingManager;

class ConnectionProtocolServerTest {

	@Test
	@SuppressWarnings("unchecked")
	void onStopClosesConnectionOwnedForwardingListeners() throws IOException {
		TransportProtocolServer transport = mock(TransportProtocolServer.class);
		SshServerContext context = mock(SshServerContext.class);
		Connection<SshServerContext> connection = mock(Connection.class);
		ForwardingManager<SshServerContext> forwardingManager = mock(ForwardingManager.class);

		when(transport.getSshContext()).thenReturn(context);
		when(context.getChannelLimit()).thenReturn(8);
		when(transport.getConnection()).thenReturn(connection);
		when(transport.getContext()).thenReturn(context);
		when(context.getForwardingManager()).thenReturn(forwardingManager);

		TestConnectionProtocolServer protocol = new TestConnectionProtocolServer(transport);
		protocol.stopProtocol();

		verify(forwardingManager).closeAllRemote(protocol);
	}

	private static class TestConnectionProtocolServer extends ConnectionProtocolServer {

		TestConnectionProtocolServer(TransportProtocolServer transport) {
			super(transport, "test");
		}

		void stopProtocol() {
			onStop();
		}
	}
}
