package com.sshtools.server.vsession;

/*-
 * #%L
 * Virtual Sessions Tests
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

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.sshtools.common.files.AbstractFileFactory;
import com.sshtools.common.files.VirtualMountProvider;
import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.common.permissions.Permissions;
import com.sshtools.common.shell.ShellPolicy;
import com.sshtools.common.shell.ShellPolicy.ShellPermission;
import com.sshtools.common.ssh.Context;
import com.sshtools.common.ssh.SshConnection;
import com.sshtools.common.ssh.SshConnectionManager;
import com.sshtools.server.vsession.commands.Help;
import com.sshtools.server.vsession.commands.Kill;
import com.sshtools.server.vsession.commands.Sleep;
import com.sshtools.server.vsession.commands.admin.Connections;
import com.sshtools.server.vsession.commands.admin.AdminCommandFactory;
import com.sshtools.server.vsession.commands.fs.Disks;

class VirtualSessionFocusedRemediationTests {

	@AfterEach
	void clearThreadLocal() {
		VirtualConsole.clearCurrentConsole();
	}

	@Test
	void terminalDimensionsArePositiveAndBounded() {
		assertEquals(80, TerminalSafety.dimension(-100, 80));
		assertEquals(80, TerminalSafety.dimension(0, 80));
		assertEquals(TerminalSafety.MAX_DIMENSION, TerminalSafety.dimension(Integer.MAX_VALUE, 80));
		assertEquals(132, TerminalSafety.dimension("132", 80));
		assertEquals(80, TerminalSafety.dimension("invalid", 80));

		TestSession session = new TestSession(16);
		TestVirtualShell shell = new TestVirtualShell(session.connection, new ShellCommandFactory());
		shell.allocate(-20, Integer.MAX_VALUE);
		assertEquals(TerminalSafety.DEFAULT_COLUMNS, shell.env.get("COLS"));
		assertEquals(TerminalSafety.MAX_DIMENSION, shell.env.get("ROWS"));
	}

	@Test
	void administrativePermissionIsExplicit() {
		ShellPolicy ordinary = ShellPolicy.ShellPolicyBuilder.create()
				.withPermissions(ShellPermission.SHELL, ShellPermission.EXEC, ShellPermission.SUBSYSTEM)
				.build();
		ShellPolicy administrative = ShellPolicy.ShellPolicyBuilder.create()
				.withPermissions(ShellPermission.SHELL, ShellPermission.EXEC, ShellPermission.ADMINISTRATIVE)
				.build();
		SshConnection connection = mock(SshConnection.class);

		assertFalse(ordinary.check(connection, ShellPermission.ADMINISTRATIVE));
		assertTrue(administrative.check(connection, ShellPermission.ADMINISTRATIVE));
		Context context = mock(Context.class);
		when(connection.getContext()).thenReturn(context);
		when(connection.isAuthenticated()).thenReturn(true);
		when(context.getPolicy(ShellPolicy.class)).thenReturn(ordinary);
		ShellCommandFactory commands = new ShellCommandFactory(new AdminCommandFactory());
		assertFalse(commands.getPermittedCommands(connection).contains("shutdown"));
	}

	@Test
	void completionAndHelpDoNotInstantiateDeniedCommands() {
		CountingCommand.constructions.set(0);
		ShellCommandFactory factory = new ShellCommandFactory();
		factory.installCommand("secret", CountingCommand.class);
		ShellPolicy policy = ShellPolicy.ShellPolicyBuilder.create()
				.withPermissions(ShellPermission.EXEC)
				.withPermissionCheck(new Permissions.PermissionCheck() {
					@Override
					public <T> boolean check(T connection, Permissions.Permission permission, Object... args) {
						return permission != ShellPermission.EXEC
								|| args.length == 0 || !"secret".equals(args[0]);
					}
				})
				.build();
		SshConnection connection = mock(SshConnection.class);
		Context context = mock(Context.class);
		when(connection.getContext()).thenReturn(context);
		when(context.getPolicy(ShellPolicy.class)).thenReturn(policy);
		VirtualConsole console = mock(VirtualConsole.class);
		Msh shell = mock(Msh.class);
		when(console.getConnection()).thenReturn(connection);
		when(console.getContext()).thenReturn(context);
		when(console.getShell()).thenReturn(shell);
		doReturn(factory).when(shell).getCommandFactory();

		assertFalse(factory.getPermittedCommands(connection).contains("secret"));
		assertThrows(java.io.IOException.class, () -> new Help<>().run(new String[] {"help", "secret"}, console));
		assertEquals(0, CountingCommand.constructions.get());
	}

	@Test
	void backgroundJobsUseThreadIdentityRespectLimitAndCancel() throws Exception {
		BlockingCommand.reset();
		TestSession session = new TestSession(1);
		CommandFactory<ShellCommand> factory = new CommandFactory<ShellCommand>() {};
		factory.installCommand("block", BlockingCommand.class);
		Msh shell = new Msh(factory);
		shell.setCommandFactory(factory);

		assertEquals(0, shell.doSpawn(session.console, new String[] {"block"}, true));
		assertTrue(BlockingCommand.started.await(2, TimeUnit.SECONDS));
		assertEquals(1, shell.getRunningJobCount());
		assertThrows(PermissionDeniedException.class,
				() -> shell.doSpawn(session.console, new String[] {"block"}, true));
		Msh.Job job = shell.runningJobs.values().iterator().next();
		assertEquals(job.getId(), job.getJobId());

		shell.cancelBackgroundJobs();
		assertTrue(BlockingCommand.finished.await(2, TimeUnit.SECONDS));
		assertNull(VirtualConsole.getCurrentConsole());
	}

	@Test
	void sleepRejectsUnboundedBlocking() throws Exception {
		TestSession session = new TestSession(16);
		VirtualSessionPolicy policy = VirtualSessionPolicy.VirtualSessionPolicyBuilder.create()
				.withMaxBlockingMilliseconds(5).build();
		when(session.context.getPolicy(VirtualSessionPolicy.class)).thenReturn(policy);
		assertThrows(IllegalArgumentException.class,
				() -> new Sleep().run(new String[] {"sleep", "1s"}, session.console));
	}

	@Test
	void connectionsRequireAdminAndSanitizeAuthenticatedFields() throws Exception {
		TestSession session = new TestSession(16);
		session.connection = mock(SshConnection.class);
		when(session.console.getConnection()).thenReturn(session.connection);
		when(session.connection.getContext()).thenReturn(session.context);
		when(session.connection.isAuthenticated()).thenReturn(true);
		when(session.connection.getConnectionManager()).thenReturn(session.manager);
		assertThrows(PermissionDeniedException.class,
				() -> new Connections().run(new String[] {"con"}, session.console));

		ShellPolicy admin = ShellPolicy.ShellPolicyBuilder.create()
				.withPermissions(ShellPermission.EXEC, ShellPermission.ADMINISTRATIVE).build();
		when(session.context.getPolicy(ShellPolicy.class)).thenReturn(admin);
		SshConnection visible = mock(SshConnection.class);
		SshConnection hidden = mock(SshConnection.class);
		when(visible.isAuthenticated()).thenReturn(true);
		when(visible.getUUID()).thenReturn("id\u001b[31m");
		when(visible.getUsername()).thenReturn("user\r\n");
		when(visible.getRemoteIPAddress()).thenReturn("127.0.0.1\t");
		when(hidden.isAuthenticated()).thenReturn(false);
		when(session.manager.getAllConnections()).thenReturn(List.of(visible, hidden));

		new Connections().run(new String[] {"con"}, session.console);
		verify(session.console, atLeastOnce()).println(argThat(line ->
				line.contains("id?[31m") && line.contains("127.0.0.1?")
				&& line.contains("user??") && !line.contains("\u001b")
				&& !line.contains("\r") && !line.contains("\t")));
		verify(session.console, never()).println(contains("127.0.0.1\t"));
	}

	@Test
	void crossUserKillRequiresAdministrativePermission() throws Exception {
		TestSession session = new TestSession(16);
		SshConnection other = mock(SshConnection.class);
		when(other.isAuthenticated()).thenReturn(true);
		when(other.getUsername()).thenReturn("bob");
		when(session.manager.getConnectionById("other")).thenReturn(other);

		assertThrows(java.io.IOException.class,
				() -> new Kill().run(new String[] {"kill", "other"}, session.console));
		verify(other, never()).disconnect(anyString());

		ShellPolicy admin = ShellPolicy.ShellPolicyBuilder.create()
				.withPermissions(ShellPermission.EXEC, ShellPermission.ADMINISTRATIVE).build();
		when(session.context.getPolicy(ShellPolicy.class)).thenReturn(admin);
		new Kill().run(new String[] {"kill", "other"}, session.console);
		verify(other).disconnect("Killed by alice");
	}

	@Test
	void disksExposeOnlyVirtualMountNames() throws Exception {
		TestSession session = new TestSession(16);
		@SuppressWarnings("unchecked")
		AbstractFileFactory<?> direct = mock(AbstractFileFactory.class);
		when(session.console.getFileFactory()).thenReturn((AbstractFileFactory) direct);
		assertThrows(PermissionDeniedException.class,
				() -> new Disks().run(new String[] {"disks"}, session.console));

		VirtualMountFactory mounts = mock(VirtualMountFactory.class);
		when(mounts.getVirtualMountPaths()).thenReturn(List.of("/home", "/shared"));
		when(session.console.getFileFactory()).thenReturn((AbstractFileFactory) mounts);
		new Disks().run(new String[] {"disks"}, session.console);
		verify(session.console).println("/home");
		verify(session.console).println("/shared");
		assertThrows(PermissionDeniedException.class,
				() -> new Disks().run(new String[] {"disks", "/etc"}, session.console));
	}

	private interface VirtualMountFactory extends AbstractFileFactory, VirtualMountProvider {
	}

	private static final class TestVirtualShell extends VirtualShellNG {
		TestVirtualShell(SshConnection connection, ShellCommandFactory factory) {
			super(connection, factory);
		}

		void allocate(int columns, int rows) {
			assertTrue(allocatePseudoTerminal("ansi\r\n", columns, rows, 0, 0, null));
		}
	}

	public static class CountingCommand extends ShellCommand {
		static final AtomicInteger constructions = new AtomicInteger();
		public CountingCommand() {
			super("secret", SUBSYSTEM_SHELL, "secret", "secret");
			constructions.incrementAndGet();
		}
		@Override
		public void run(String[] args, VirtualConsole console) { }
	}

	public static class BlockingCommand extends ShellCommand {
		static CountDownLatch started;
		static CountDownLatch finished;
		static void reset() {
			started = new CountDownLatch(1);
			finished = new CountDownLatch(1);
		}
		public BlockingCommand() {
			super("block", SUBSYSTEM_SHELL, "block", "block");
		}
		@Override
		public void run(String[] args, VirtualConsole console) {
			started.countDown();
			try {
				Thread.sleep(10_000);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} finally {
				finished.countDown();
			}
		}
	}

	private static final class TestSession {
		final VirtualConsole console = mock(VirtualConsole.class);
		SshConnection connection = mock(SshConnection.class);
		final Context context = mock(Context.class);
		final SshConnectionManager manager = mock(SshConnectionManager.class);

		TestSession(int maximumJobs) {
			ShellPolicy shell = ShellPolicy.ShellPolicyBuilder.create()
					.withPermissions(ShellPermission.SHELL, ShellPermission.EXEC, ShellPermission.SUBSYSTEM).build();
			VirtualSessionPolicy virtual = VirtualSessionPolicy.VirtualSessionPolicyBuilder.create()
					.withMaxBackgroundJobs(maximumJobs).build();
			when(connection.getContext()).thenReturn(context);
			when(connection.getUUID()).thenReturn("session-id");
			when(connection.getUsername()).thenReturn("alice");
			when(connection.isAuthenticated()).thenReturn(true);
			when(connection.getConnectionManager()).thenReturn(manager);
			when(context.getPolicy(ShellPolicy.class)).thenReturn(shell);
			when(context.getPolicy(VirtualSessionPolicy.class)).thenReturn(virtual);
			when(console.getConnection()).thenReturn(connection);
			when(console.getContext()).thenReturn(context);
		}
	}
}
