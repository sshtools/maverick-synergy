package com.sshtools.synergy.tests;

/*-
 * #%L
 * Integration Tests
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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.sshtools.client.SshClient;
import com.sshtools.client.SshClient.SshClientBuilder;
import com.sshtools.common.forwarding.ForwardingPolicy;
import com.sshtools.common.ssh.SshException;

/**
 * Integration tests for local TCP port-forwarding via SSH.
 *
 * <p>Each test starts an in-process echo server, creates an SSH local-forward
 * tunnel to that echo server, and then verifies that data sent through the
 * tunnel is correctly echoed back.
 */
@DisplayName("Port forwarding")
class PortForwardingIT extends AbstractSshIntegrationTest {

    /**
     * Opens a password-authenticated connection with the client-side
     * {@link ForwardingPolicy} configured to allow local forwarding.
     * Without this, {@link SshClient#startLocalForwarding} throws
     * {@code UnauthorizedException} before even contacting the server.
     */
    private SshClient connectWithForwarding() throws IOException, SshException {
        return SshClientBuilder.create()
            .withHostname("127.0.0.1")
            .withPort(SERVER.getPort())
            .withUsername(SshServerExtension.TEST_USER)
            .withPassword(SshServerExtension.TEST_PASSWORD)
            .onConfigure(ctx -> {
                ctx.setHostKeyVerification((host, pk) -> true);
                ctx.getForwardingPolicy().allowForwarding();
            })
            .build();
    }

    private ServerSocket echoServerSocket;
    private ExecutorService echoExecutor;
    private AtomicBoolean echoRunning;

    // -----------------------------------------------------------------------
    // Echo server lifecycle
    // -----------------------------------------------------------------------

    /**
     * Starts a minimal TCP echo server bound to a random OS-assigned port on
     * loopback.  The server reads up to 1 KB from each accepted connection and
     * writes the same bytes back before closing.
     */
    @BeforeEach
    void startEchoServer() throws IOException {
        echoRunning = new AtomicBoolean(true);
        echoServerSocket = new ServerSocket(0);   // OS picks port
        SERVER.allowForwardingTo("127.0.0.1", echoServerSocket.getLocalPort());
        echoExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "echo-server");
            t.setDaemon(true);
            return t;
        });
        echoExecutor.submit(() -> {
            while (echoRunning.get()) {
                try {
                    echoServerSocket.setSoTimeout(200);
                    Socket client;
                    try {
                        client = echoServerSocket.accept();
                    } catch (java.net.SocketTimeoutException e) {
                        continue;   // check echoRunning flag again
                    }
                    try (Socket c = client) {
                        InputStream in  = c.getInputStream();
                        OutputStream out = c.getOutputStream();
                        byte[] buf = new byte[1024];
                        int n = in.read(buf);
                        if (n > 0) {
                            out.write(buf, 0, n);
                            out.flush();
                        }
                    }
                } catch (IOException e) {
                    if (echoRunning.get()) {
                        // Unexpected error — log but continue
                        e.printStackTrace();
                    }
                }
            }
        });
    }

    @AfterEach
    void stopEchoServer() throws IOException {
        echoRunning.set(false);
        echoExecutor.shutdownNow();
        if (echoServerSocket != null && !echoServerSocket.isClosed()) {
            SERVER.revokeForwardingTo("127.0.0.1", echoServerSocket.getLocalPort());
            echoServerSocket.close();
        }
    }

    // -----------------------------------------------------------------------
    // Tests
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("startLocalForwarding() returns a positive port number")
    void startLocalForwarding_returnsPositivePort() throws Exception {
        int echoPort = echoServerSocket.getLocalPort();

        try (SshClient ssh = connectWithForwarding()) {
            int localPort = ssh.startLocalForwarding("127.0.0.1", 0, "127.0.0.1", echoPort);
            assertTrue(localPort > 0,
                    "startLocalForwarding() must return a positive port; got " + localPort);
            ssh.stopLocalForwarding("127.0.0.1", localPort);
        }
    }

    @Test
    @DisplayName("Data sent through local forward tunnel is echoed back intact")
    void localForward_dataRoundTrips() throws Exception {
        int echoPort = echoServerSocket.getLocalPort();
        byte[] payload = "tunnel-test-payload".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        CountDownLatch receivedLatch = new CountDownLatch(1);
        byte[] received = new byte[payload.length];

        try (SshClient ssh = connectWithForwarding()) {
            int localPort = ssh.startLocalForwarding("127.0.0.1", 0, "127.0.0.1", echoPort);
            assertTrue(localPort > 0, "local forwarding port must be positive");

            // Connect through the SSH tunnel to the echo server
            try (Socket tunnel = new Socket("127.0.0.1", localPort)) {
                tunnel.setSoTimeout(5000);
                OutputStream out = tunnel.getOutputStream();
                InputStream  in  = tunnel.getInputStream();

                out.write(payload);
                out.flush();

                int offset = 0;
                while (offset < received.length) {
                    int n = in.read(received, offset, received.length - offset);
                    if (n < 0) break;
                    offset += n;
                }
                receivedLatch.countDown();
            }

            ssh.stopLocalForwarding("127.0.0.1", localPort);
            assertTrue(ssh.getContext().getForwardingManager()
                    .getLocalBinds(ssh.getConnection().getConnectionProtocol()).isEmpty(),
                    "stopLocalForwarding() must detach an OS-assigned port");
        }

        assertTrue(receivedLatch.await(0, TimeUnit.SECONDS),
                "should have received echo before closing tunnel socket");
        assertArrayEquals(payload, received,
                "data received through tunnel must match sent payload");
    }

    @Test
    @DisplayName("Forwarding can be established and torn down multiple times")
    void forwardingMultipleTimes() throws Exception {
        int echoPort = echoServerSocket.getLocalPort();

        try (SshClient ssh = connectWithForwarding()) {
            for (int i = 0; i < 3; i++) {
                int localPort = ssh.startLocalForwarding("127.0.0.1", 0, "127.0.0.1", echoPort);
                assertTrue(localPort > 0, "iteration " + i + ": port must be positive");
                ssh.stopLocalForwarding("127.0.0.1", localPort);
                assertTrue(ssh.getContext().getForwardingManager()
                        .getLocalBinds(ssh.getConnection().getConnectionProtocol()).isEmpty(),
                        "stopLocalForwarding() must detach an OS-assigned port");
            }
        }
    }

    @Test
    @DisplayName("Large payload (16 KB) through tunnel is echoed back without corruption")
    void largePayload_roundTrips() throws Exception {
        // Use a dedicated one-shot frame-based echo server to avoid needing
        // shutdownOutput(), which does not propagate cleanly through SSH tunnels.
        byte[] payload = new byte[16 * 1024];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i & 0xFF);
        }

        try (ServerSocket frameEchoServer = new ServerSocket(0)) {
            int echoPort = frameEchoServer.getLocalPort();
            SERVER.allowForwardingTo("127.0.0.1", echoPort);
            try {
                // One-shot frame echo: reads a 4-byte length, then that many bytes, writes them back.
                Thread echoThread = new Thread(() -> {
                    try (Socket client = frameEchoServer.accept()) {
                        DataInputStream din = new DataInputStream(client.getInputStream());
                        DataOutputStream dout = new DataOutputStream(client.getOutputStream());
                        int len = din.readInt();
                        byte[] buf = new byte[len];
                        din.readFully(buf);
                        dout.writeInt(len);
                        dout.write(buf);
                        dout.flush();
                    } catch (IOException e) { /* server side closed */ }
                }, "frame-echo");
                echoThread.setDaemon(true);
                echoThread.start();

                try (SshClient ssh = connectWithForwarding()) {
                    int localPort = ssh.startLocalForwarding("127.0.0.1", 0, "127.0.0.1", echoPort);
                    assertTrue(localPort > 0, "local forwarding port must be positive");

                    byte[] received;
                    try (Socket tunnel = new Socket("127.0.0.1", localPort)) {
                        tunnel.setSoTimeout(10_000);
                        DataOutputStream out = new DataOutputStream(tunnel.getOutputStream());
                        DataInputStream in = new DataInputStream(tunnel.getInputStream());

                        out.writeInt(payload.length);
                        out.write(payload);
                        out.flush();

                        int returnedLen = in.readInt();
                        received = new byte[returnedLen];
                        in.readFully(received);
                    }

                    ssh.stopLocalForwarding("127.0.0.1", localPort);
                    assertArrayEquals(payload, received, "16 KB payload must round-trip without corruption");
                }
            } finally {
                SERVER.revokeForwardingTo("127.0.0.1", echoPort);
            }
        }
    }

    @Test
    @DisplayName("Two independent SSH connections can forward simultaneously to the same target")
    void twoConnections_forwardSimultaneously() throws Exception {
        int echoPort = echoServerSocket.getLocalPort();
        byte[] p1 = "connection-one".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] p2 = "connection-two".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        try (SshClient ssh1 = connectWithForwarding();
             SshClient ssh2 = connectWithForwarding()) {

            int port1 = ssh1.startLocalForwarding("127.0.0.1", 0, "127.0.0.1", echoPort);
            int port2 = ssh2.startLocalForwarding("127.0.0.1", 0, "127.0.0.1", echoPort);
            assertTrue(port1 > 0, "ssh1 local port must be positive");
            assertTrue(port2 > 0, "ssh2 local port must be positive");

            byte[] r1 = sendAndReceive("127.0.0.1", port1, p1);
            byte[] r2 = sendAndReceive("127.0.0.1", port2, p2);

            assertArrayEquals(p1, r1, "payload via connection-1 must echo correctly");
            assertArrayEquals(p2, r2, "payload via connection-2 must echo correctly");

            ssh1.stopLocalForwarding("127.0.0.1", port1);
            ssh2.stopLocalForwarding("127.0.0.1", port2);
        }
    }

    @Test
    @DisplayName("Concurrent stop on one tunnel does not block unrelated start on another connection")
    void concurrentStopDoesNotBlockUnrelatedStart() throws Exception {
        int echoPort = echoServerSocket.getLocalPort();

        try (SshClient teardownClient = connectWithForwarding();
             SshClient unrelatedClient = connectWithForwarding()) {

            int tunnelPort = teardownClient.startLocalForwarding("127.0.0.1", 0, "127.0.0.1", echoPort);
            assertTrue(tunnelPort > 0, "setup tunnel must bind to a positive port");

            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                CountDownLatch startGate = new CountDownLatch(1);

                Future<?> stopFuture = pool.submit(() -> {
                    awaitStart(startGate);
                    teardownClient.stopLocalForwarding("127.0.0.1", tunnelPort);
                });

                Future<Integer> startFuture = pool.submit(() -> {
                    awaitStart(startGate);
                    return unrelatedClient.startLocalForwarding("127.0.0.1", 0, "127.0.0.1", echoPort);
                });

                startGate.countDown();

                Integer unrelatedPort = startFuture.get(3, TimeUnit.SECONDS);
                assertTrue(unrelatedPort != null && unrelatedPort > 0,
                        "unrelated startLocalForwarding should complete quickly and bind a positive port");

                stopFuture.get(3, TimeUnit.SECONDS);
                unrelatedClient.stopLocalForwarding("127.0.0.1", unrelatedPort);
            } finally {
                pool.shutdownNow();
                pool.awaitTermination(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    @DisplayName("Stress: stop race does not stall unrelated starts")
    void stressStopRaceDoesNotStallUnrelatedStarts() throws Exception {
        int echoPort = echoServerSocket.getLocalPort();
        final int iterations = 50;

        try (SshClient teardownClient = connectWithForwarding()) {
            for (int i = 0; i < iterations; i++) {
                int tunnelPort = teardownClient.startLocalForwarding("127.0.0.1", 0, "127.0.0.1", echoPort);
                assertTrue(tunnelPort > 0, "iteration " + i + ": setup tunnel must bind to a positive port");

                List<SshClient> clients = new ArrayList<>();
                ExecutorService racePool = Executors.newFixedThreadPool(6);
                try {
                    for (int c = 0; c < 4; c++) {
                        clients.add(connectWithForwarding());
                    }

                    CountDownLatch startGate = new CountDownLatch(1);

                    Future<?> stopFuture = racePool.submit(() -> {
                        awaitStart(startGate);
                        teardownClient.stopLocalForwarding("127.0.0.1", tunnelPort);
                    });

                    List<Future<Integer>> starts = new ArrayList<>();
                    for (SshClient client : clients) {
                        starts.add(racePool.submit(() -> {
                            awaitStart(startGate);
                            return client.startLocalForwarding("127.0.0.1", 0, "127.0.0.1", echoPort);
                        }));
                    }

                    startGate.countDown();

                    for (int c = 0; c < starts.size(); c++) {
                        Integer p;
                        try {
                            p = starts.get(c).get(3, TimeUnit.SECONDS);
                        } catch (TimeoutException e) {
                            throw new AssertionError("iteration " + i + ": unrelated start " + c + " blocked too long", e);
                        }
                        assertTrue(p != null && p > 0,
                                "iteration " + i + ": unrelated start " + c + " must bind positive port");
                    }

                    stopFuture.get(5, TimeUnit.SECONDS);
                    assertTrue(teardownClient.getContext().getForwardingManager()
                            .getLocalBinds(teardownClient.getConnection().getConnectionProtocol()).isEmpty(),
                            "iteration " + i + ": stopped forwarding must be detached");
                } finally {
                    racePool.shutdownNow();
                    racePool.awaitTermination(5, TimeUnit.SECONDS);
                    for (SshClient client : clients) {
                        try {
                            client.close();
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Private utilities
    // -----------------------------------------------------------------------

    /** Sends {@code payload} to {@code host:port} and returns the echoed bytes. */
    private static byte[] sendAndReceive(String host, int port, byte[] payload) throws IOException {
        byte[] received = new byte[payload.length];
        try (Socket s = new Socket(host, port)) {
            s.setSoTimeout(5000);
            s.getOutputStream().write(payload);
            s.getOutputStream().flush();
            int offset = 0;
            while (offset < received.length) {
                int n = s.getInputStream().read(received, offset, received.length - offset);
                if (n < 0) break;
                offset += n;
            }
        }
        return received;
    }

    private static void awaitStart(CountDownLatch startGate) {
        try {
            if (!startGate.await(3, TimeUnit.SECONDS)) {
                throw new AssertionError("timed out waiting for race start gate");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted waiting for race start gate", e);
        }
    }
}
