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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.sshtools.client.SshClient;
import com.sshtools.client.SshClient.SshClientBuilder;
import com.sshtools.client.shell.ExpectShell;
import com.sshtools.client.shell.ExpectShell.ExpectShellBuilder;
import com.sshtools.client.shell.ExpectShell.OS;
import com.sshtools.client.shell.ShellProcess;
import com.sshtools.client.tasks.ShellTask;
import com.sshtools.client.tasks.ShellTask.ShellTaskBuilder;
import com.sshtools.common.command.AbstractExecutableCommand;
import com.sshtools.common.command.ExecutableCommand;
import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.common.publickey.SshKeyPairGenerator;
import com.sshtools.common.ssh.ChannelOpenException;
import com.sshtools.common.ssh.SessionChannel;
import com.sshtools.common.ssh.SessionChannelServer;
import com.sshtools.common.ssh.SshConnection;
import com.sshtools.common.ssh.UnsupportedChannelException;
import com.sshtools.common.ssh.components.SshKeyPair;
import com.sshtools.server.DefaultServerChannelFactory;
import com.sshtools.server.InMemoryPasswordAuthenticator;
import com.sshtools.server.SshServer;
import com.sshtools.server.SshServerContext;
import com.sshtools.server.vsession.commands.os.NativeSessionChannel;
import com.sshtools.synergy.ssh.ChannelNG;

class ExpectShellExitStatusIT {

	@Test
	void exitStatusIsPreservedAcrossPersistentPosixShellCommands() throws Exception {
		assumeTrue(Files.isExecutable(Path.of("/bin/sh")), "/bin/sh is required");

		verifyShell(Path.of("/bin/sh"));

		for(Path shell : List.of(Path.of("/bin/bash"), Path.of("/usr/bin/bash"))) {
			if(Files.isExecutable(shell)) {
				verifyShell(shell);
				break;
			}
		}
	}

	private static void verifyShell(Path shellPath) throws Exception {
		try (ShellServer server = new ShellServer(shellPath)) {
			try(SshClient control = connect(server)) {
				assertEquals(1, control.executeCommandWithResult("false"),
						"direct exec must remain the control");
			}

			try(SshClient client = connect(server)) {
				AtomicReference<Throwable> failure = new AtomicReference<>();
				AtomicBoolean shellRun = new AtomicBoolean();
				ShellTask task = ShellTaskBuilder.create()
						.withClient(client)
						.withTermType("xterm")
						.withColumns(80)
						.withRows(24)
						.onTask((shellTask, session) -> {
							shellRun.set(true);
							try {
								ExpectShell shell = ExpectShellBuilder.create()
										.withTask(shellTask)
										.withOS(OS.UNIX)
										.withoutDetectSettings()
										.withStartupTimeout(Duration.ofSeconds(10))
										.build();

								assertEquals(0, shell.executeWithExitCode("true"));
								assertEquals(1, shell.executeWithExitCode("false"));
								assertEquals(42, shell.executeWithExitCode("sh -c 'exit 42'"));
								assertEquals(0, shell.executeWithExitCode("true"),
										"successful command must not inherit the previous failure");

								ShellProcess outputAndFailure =
										waitFor(shell.executeCommand("sh -c 'echo example; exit 7'"));
								assertEquals("example", outputAndFailure.getCommandOutput());
								assertEquals(7, outputAndFailure.getExitCode());

								assertEquals(0, shell.executeWithExitCode("cd /"));
								ShellProcess pwd = waitFor(shell.executeCommand("pwd"));
								assertEquals("/", pwd.getCommandOutput());
								assertEquals(0, pwd.getExitCode());

								ShellProcess waiting = shell.executeCommand("sleep 30");
								ExecutorService executor = Executors.newSingleThreadExecutor();
								try {
									Future<ShellProcess> completion = executor.submit(waiting::waitFor);
									Thread.sleep(250);
									waiting.getOutputStream().write(3);
									waiting.getOutputStream().flush();
									ShellProcess interrupted = completion.get(10, TimeUnit.SECONDS);
									assertNotEquals(0, interrupted.getExitCode());
								} finally {
									executor.shutdownNow();
								}

								ShellProcess recovered = waitFor(shell.executeCommand("echo recovered"));
								assertEquals("recovered", recovered.getCommandOutput());
								assertEquals(0, recovered.getExitCode());
							} catch(Throwable t) {
								failure.set(t);
							}
						})
						.build();

				client.addTask(task);
				task.waitFor(Duration.ofSeconds(60));
				assertTrue(task.isDone(), "shell task did not finish within the bound");
				assertTrue(shellRun.get(), "shell callback was not run: " + task.getLastError());
				if(failure.get() != null) {
					throw new AssertionError("ExpectShell regression check failed", failure.get());
				}
			}
		}
	}

	private static ShellProcess waitFor(ShellProcess process) throws Exception {
		ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			Future<ShellProcess> result = executor.submit(process::waitFor);
			return result.get(10, TimeUnit.SECONDS);
		} finally {
			executor.shutdownNow();
		}
	}

	private static SshClient connect(ShellServer server) throws Exception {
		String hostKey = server.hostKey.getPublicKey().getFingerprint();
		return SshClientBuilder.create()
				.withHostname("127.0.0.1")
				.withPort(server.server.getPort())
				.withUsername(server.username)
				.withPassword(server.password)
				.onConfigure(context -> context.setHostKeyVerification(
						(host, key) -> hostKey.equals(key.getFingerprint())))
				.build();
	}

	private static final class ShellServer implements AutoCloseable {
		private final String username = "expect-" + UUID.randomUUID();
		private final String password = UUID.randomUUID().toString();
		private final SshServer server;
		private final SshKeyPair hostKey;

		private ShellServer(Path shell) throws Exception {
			hostKey = SshKeyPairGenerator.generateKeyPair(SshKeyPairGenerator.ED25519, 0);
			server = new SshServer(0);
			server.addHostKey(hostKey);
			server.addAuthenticator(new InMemoryPasswordAuthenticator()
					.addUser(username, password.toCharArray()));
			server.setChannelFactory(new PosixShellChannelFactory(shell));
			server.start();
		}

		@Override
		public void close() {
			if(server.isRunning()) {
				server.stop();
			}
		}
	}

	private static final class PosixShellChannelFactory extends DefaultServerChannelFactory {
		private final Path shell;

		private PosixShellChannelFactory(Path shell) {
			this.shell = shell;
		}

		@Override
		protected ChannelNG<SshServerContext> createSessionChannel(SshConnection con)
				throws UnsupportedChannelException, PermissionDeniedException, ChannelOpenException {
			return new PosixSessionChannel(con, shell);
		}

		@Override
		public ExecutableCommand executeCommand(SessionChannel sessionChannel, String[] args,
				Map<String, String> environment) throws PermissionDeniedException, UnsupportedChannelException {
			ControlCommand command = new ControlCommand();
			command.init((SessionChannelServer) sessionChannel);
			if(!command.createProcess(args, environment)) {
				throw new UnsupportedChannelException("Unable to execute " + args[0]);
			}
			return command;
		}
	}

	private static final class ControlCommand extends AbstractExecutableCommand {
		private final AtomicInteger exitCode = new AtomicInteger(STILL_ACTIVE);
		private Process process;

		@Override
		public boolean createProcess(String[] args, Map<String, String> environment) {
			try {
				ProcessBuilder builder = new ProcessBuilder(args);
				if(environment != null) {
					builder.environment().putAll(environment);
				}
				process = builder.start();
				return true;
			} catch(IOException e) {
				return false;
			}
		}

		@Override
		public void onStart() {
			new Thread(() -> {
				try {
					exitCode.set(process.waitFor());
				} catch(InterruptedException e) {
					Thread.currentThread().interrupt();
					exitCode.set(130);
				} finally {
					session.close();
				}
			}, "expect-shell-control-command").start();
		}

		@Override
		public void kill() {
			process.destroy();
		}

		@Override
		public int getExitCode() {
			return exitCode.get();
		}
	}

	private static final class PosixSessionChannel extends NativeSessionChannel {
		private final Path shell;

		private PosixSessionChannel(SshConnection con, Path shell) {
			super(con);
			this.shell = shell;
		}

		@Override
		protected List<String> configureCommand(String cmd, List<String> cmdArgs) throws IOException {
			return cmd == null || cmd.isEmpty() ? List.of(shell.toString()) : cmdArgs;
		}
	}
}
