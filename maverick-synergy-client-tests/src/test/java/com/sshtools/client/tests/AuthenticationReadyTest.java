package com.sshtools.client.tests;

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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import com.sshtools.client.AuthenticationService;
import com.sshtools.client.SshClientContext;
import com.sshtools.client.TransportProtocolClient;
import com.sshtools.synergy.nio.ConnectRequestFuture;

class AuthenticationReadyTest {
    @Test
    void connectionIsPublishedOnlyAfterNoneHasReleasedTheAuthenticationSlot() throws Exception {
        var endpoint = mock(TransportProtocolClient.class, RETURNS_DEEP_STUBS);
        var future = mock(ConnectRequestFuture.class);
        when(endpoint.getConnectFuture()).thenReturn(future);
        var service = new AuthenticationService(endpoint, mock(SshClientContext.class), "user") {
            void assertReady() {
                assertTrue(noneAuthenticator.isDone(), "none still pending at connection publication");
                assertNull(currentAuthenticator, "initial method still owns the authentication slot");
                assertFalse(Thread.holdsLock(noneAuthenticator));
            }
        };
        doAnswer(call -> {
            service.assertReady();
            return null;
        }).when(future).connected(eq(endpoint), any());
        service.start();
        // SSH_MSG_USERAUTH_FAILURE with a single supported method and no partial success.
        service.processMessage(new byte[] {51, 0, 0, 0, 8, 'p', 'a', 's', 's', 'w', 'o', 'r', 'd', 0});
        verify(future).connected(eq(endpoint), any());
    }
}
