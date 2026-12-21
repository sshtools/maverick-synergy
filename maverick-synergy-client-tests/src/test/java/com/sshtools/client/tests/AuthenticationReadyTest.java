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

import java.time.Duration;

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

    @Test
    @org.junit.jupiter.api.Timeout(5)
    void skippingProbeAllowsImmediateAuthenticationAndOnlyPublishesOnce() throws Exception {
        var endpoint = mock(TransportProtocolClient.class, RETURNS_DEEP_STUBS);
        var config = mock(SshClientContext.class);
        when(config.isSkipNoneAuthentication()).thenReturn(true);
        var service = new AuthenticationService(endpoint, config, "user") {
            void publishAgain() { signalReady(); }
        };
        var method = mock(com.sshtools.client.ClientAuthenticator.class);
        var future = endpoint.getConnectFuture();
        doAnswer(call -> {
            service.authenticate(method, Duration.ofSeconds(30));
            return null;
        }).when(future).connected(eq(endpoint), any());
        service.start();
        service.publishAgain();
        verify(method).authenticate(endpoint, "user");
        verify(endpoint.getConnectFuture()).connected(eq(endpoint), any());
        verify(endpoint, never()).postMessage(any());
    }

    @Test
    @org.junit.jupiter.api.Timeout(5)
    void legacyClientCanSkipProbe() throws Exception {
        var endpoint = mock(TransportProtocolClient.class, RETURNS_DEEP_STUBS);
        var config = mock(SshClientContext.class);
        when(config.isSkipNoneAuthentication()).thenReturn(true);
        var service = new com.sshtools.client.LegacyAuthenticationProtocolClient(endpoint, config, "user");
        service.start();
        verify(endpoint.getConnectFuture()).connected(eq(endpoint), any());
        verify(endpoint, never()).postMessage(any());
        var method = mock(com.sshtools.client.ClientAuthenticator.class);
        service.addAuthentication(java.util.List.of(method));
        verify(method).authenticate(endpoint, "user");
    }

    @Test
    @org.junit.jupiter.api.Timeout(5)
    void earlyCallerDoesNotHoldTheServiceLockWhileWaitingForDiscovery() throws Exception {
        var endpoint = mock(TransportProtocolClient.class, RETURNS_DEEP_STUBS);
        var waiting = new java.util.concurrent.CountDownLatch(1);
        var service = new AuthenticationService(endpoint, mock(SshClientContext.class), "user") {
            @Override
            protected void checkReady() throws java.io.IOException {
                assertFalse(Thread.holdsLock(this));
                waiting.countDown();
                super.checkReady();
            }
        };
        service.start();
        var method = mock(com.sshtools.client.ClientAuthenticator.class);
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var pending = executor.submit(() -> service.authenticate(method, Duration.ofSeconds(30)));
            assertTrue(waiting.await(2, java.util.concurrent.TimeUnit.SECONDS));
            verify(method, never()).authenticate(any(), any());
            service.processMessage(new byte[] {51, 0, 0, 0, 8, 'p', 'a', 's', 's', 'w', 'o', 'r', 'd', 0});
            pending.get(2, java.util.concurrent.TimeUnit.SECONDS);
            verify(method).authenticate(endpoint, "user");
        } finally {
            executor.shutdownNow();
        }
    }
}
