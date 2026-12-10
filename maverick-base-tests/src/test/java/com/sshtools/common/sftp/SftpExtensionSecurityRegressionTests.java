package com.sshtools.common.sftp;

/*-
 * #%L
 * Base API Tests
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.Test;

import com.sshtools.common.events.Event;
import com.sshtools.common.events.EventCodes;
import com.sshtools.common.files.UploadQuota;
import com.sshtools.common.files.direct.NioFileFactory;
import com.sshtools.common.files.direct.NioFileFactory.NioFileFactoryBuilder;
import com.sshtools.common.policy.FileSystemPolicy;
import com.sshtools.common.policy.FileSystemPolicy.FileSystemPolicyBuilder;
import com.sshtools.common.sftp.extensions.CopyDataSftpExtension;
import com.sshtools.common.sftp.extensions.CopyFileSftpExtension;
import com.sshtools.common.sftp.extensions.FilenameHashingExtension;
import com.sshtools.common.ssh.Context;
import com.sshtools.common.ssh.Packet;
import com.sshtools.common.ssh.SshConnection;
import com.sshtools.common.tests.MockConnection;
import com.sshtools.common.tests.MockContext;
import com.sshtools.common.util.ByteArrayReader;
import com.sshtools.common.util.ByteArrayWriter;
import com.sshtools.common.util.UnsignedInteger32;
import com.sshtools.common.util.UnsignedInteger64;

public class SftpExtensionSecurityRegressionTests {

	@Test
	public void selectorsRejectOversizedAndUnsafePatterns() {
		assertThrows(IllegalArgumentException.class,
				() -> new RegexSftpFileFilter("(a+)+$"));
		assertThrows(IllegalArgumentException.class,
				() -> new RegexSftpFileFilter("a*a*"));
		assertThrows(IllegalArgumentException.class,
				() -> new GlobSftpFileFilter("{one,two,three}"));
		assertThrows(IllegalArgumentException.class,
				() -> new GlobSftpFileFilter("x".repeat(SftpLimits.MAX_FILTER_PATTERN_LENGTH + 1)));
		assertTrue(new RegexSftpFileFilter("report[0-9]?\\.txt").matches("report4.txt"));
		assertTrue(new GlobSftpFileFilter("*.txt").matches("report.txt"));
		assertFalse(new GlobSftpFileFilter("*.txt").matches("x".repeat(
				SftpLimits.MAX_FILTER_NAME_LENGTH + 1)));
	}

	@Test
	public void copyDataRejectsAliasOverlapIncludingZeroLengthAndReturnsActualCount() throws Exception {
		Fixture fixture = new Fixture(100);
		Path sourcePath = fixture.home.resolve("source.bin");
		Path destinationPath = fixture.home.resolve("destination.bin");
		Files.write(sourcePath, new byte[] { 1, 2, 3, 4, 5, 6 });
		Files.write(destinationPath, new byte[] { 9, 9, 9, 9, 9, 9 });

		byte[] source = fixture.fs.openFile("source.bin", new UnsignedInteger32(AbstractFileSystem.OPEN_READ),
				Optional.empty(), null);
		byte[] alias = fixture.fs.openFile("source.bin",
				new UnsignedInteger32(AbstractFileSystem.OPEN_READ | AbstractFileSystem.OPEN_WRITE),
				Optional.empty(), null);
		assertThrows(IOException.class, () -> fixture.fs.copyData(source, UnsignedInteger64.ZERO,
				UnsignedInteger64.ZERO, alias, UnsignedInteger64.ONE));
		assertThrows(IOException.class, () -> fixture.fs.copyData(source, UnsignedInteger64.ZERO,
				new UnsignedInteger64(3), alias, new UnsignedInteger64(2)));

		byte[] destination = fixture.fs.openFile("destination.bin",
				new UnsignedInteger32(AbstractFileSystem.OPEN_WRITE), Optional.empty(), null);
		assertEquals(4, fixture.fs.copyData(source, UnsignedInteger64.ONE,
				new UnsignedInteger64(4), destination, UnsignedInteger64.ZERO));
		assertEquals(0, UploadQuota.used(fixture.connection));
	}

	@Test
	public void copyDataExtensionHonorsEventsAndAccountsActualUploadQuota() throws Exception {
		Fixture fixture = new Fixture(4);
		Files.write(fixture.home.resolve("source.bin"), new byte[] { 1, 2, 3, 4, 5, 6 });
		Files.write(fixture.home.resolve("destination.bin"), new byte[] { 9, 9, 9, 9, 9, 9 });
		byte[] source = fixture.fs.openFile("source.bin", new UnsignedInteger32(AbstractFileSystem.OPEN_READ),
				Optional.empty(), null);
		byte[] destination = fixture.fs.openFile("destination.bin",
				new UnsignedInteger32(AbstractFileSystem.OPEN_WRITE), Optional.empty(), null);
		RecordingSubsystem subsystem = new RecordingSubsystem(fixture);

		try (ByteArrayWriter request = new ByteArrayWriter()) {
			request.writeBinaryString(source);
			request.writeUINT64(UnsignedInteger64.ZERO);
			request.writeUINT64(new UnsignedInteger64(4));
			request.writeBinaryString(destination);
			request.writeUINT64(UnsignedInteger64.ZERO);
			new CopyDataSftpExtension().processMessage(new ByteArrayReader(request.toByteArray()), 1, subsystem);
		}

		assertEquals(List.of(EventCodes.EVENT_SFTP_FILE_DOWNLOAD_INIT,
				EventCodes.EVENT_SFTP_FILE_UPLOAD_INIT,
				EventCodes.EVENT_SFTP_FILE_DOWNLOAD_COMPLETE,
				EventCodes.EVENT_SFTP_FILE_UPLOAD_COMPLETE), subsystem.eventIds);
		assertEquals(4, UploadQuota.used(fixture.connection));
		assertEquals(SftpSubsystem.STATUS_FX_OK, subsystem.status);
		assertTrue(java.util.Arrays.equals(new byte[] { 1, 2, 3, 4, 9, 9 },
				Files.readAllBytes(fixture.home.resolve("destination.bin"))));
	}

	@Test
	public void copyDataEventVetoPreventsAnyWrite() throws Exception {
		Fixture fixture = new Fixture(10);
		Files.write(fixture.home.resolve("source.bin"), new byte[] { 1, 2, 3, 4 });
		Files.write(fixture.home.resolve("destination.bin"), new byte[] { 9, 9, 9, 9 });
		byte[] source = fixture.fs.openFile("source.bin", new UnsignedInteger32(AbstractFileSystem.OPEN_READ),
				Optional.empty(), null);
		byte[] destination = fixture.fs.openFile("destination.bin",
				new UnsignedInteger32(AbstractFileSystem.OPEN_WRITE), Optional.empty(), null);
		RecordingSubsystem subsystem = new RecordingSubsystem(fixture);
		subsystem.vetoEvents = true;

		try (ByteArrayWriter request = new ByteArrayWriter()) {
			request.writeBinaryString(source);
			request.writeUINT64(UnsignedInteger64.ZERO);
			request.writeUINT64(new UnsignedInteger64(4));
			request.writeBinaryString(destination);
			request.writeUINT64(UnsignedInteger64.ZERO);
			new CopyDataSftpExtension().processMessage(new ByteArrayReader(request.toByteArray()), 1, subsystem);
		}

		assertEquals(SftpSubsystem.STATUS_FX_PERMISSION_DENIED, subsystem.status);
		assertEquals(0, UploadQuota.used(fixture.connection));
		assertTrue(java.util.Arrays.equals(new byte[] { 9, 9, 9, 9 },
				Files.readAllBytes(fixture.home.resolve("destination.bin"))));
	}

	@Test
	public void copyFileExtensionAuthorizesBeforeCopyAndAccountsActualBytes() throws Exception {
		Fixture fixture = new Fixture(4);
		Files.write(fixture.home.resolve("source.bin"), new byte[] { 1, 2, 3, 4 });
		Files.write(fixture.home.resolve("destination.bin"), new byte[] { 9, 9, 9, 9 });
		RecordingSubsystem subsystem = new RecordingSubsystem(fixture);
		try (ByteArrayWriter request = new ByteArrayWriter()) {
			request.writeString("source.bin");
			request.writeString("destination.bin");
			request.writeBoolean(true);
			new CopyFileSftpExtension().processMessage(
					new ByteArrayReader(request.toByteArray()), 2, subsystem);
		}
		assertEquals(List.of(EventCodes.EVENT_SFTP_FILE_DOWNLOAD_INIT,
				EventCodes.EVENT_SFTP_FILE_UPLOAD_INIT,
				EventCodes.EVENT_SFTP_FILE_DOWNLOAD_COMPLETE,
				EventCodes.EVENT_SFTP_FILE_UPLOAD_COMPLETE), subsystem.eventIds);
		assertEquals(4, UploadQuota.used(fixture.connection));
		assertTrue(java.util.Arrays.equals(new byte[] { 1, 2, 3, 4 },
				Files.readAllBytes(fixture.home.resolve("destination.bin"))));
	}

	@Test
	public void filenameHashingClosesOwnedHandleWhenReplyFailsAndBoundsBlocks() throws Exception {
		Fixture fixture = new Fixture(100);
		byte[] bytes = new byte[8192];
		Files.write(fixture.home.resolve("data.bin"), bytes);
		RecordingSubsystem subsystem = new RecordingSubsystem(fixture);

		try (ByteArrayWriter request = new ByteArrayWriter()) {
			request.writeString("data.bin");
			request.writeString("md5");
			request.writeUINT64(UnsignedInteger64.ZERO);
			request.writeUINT64(new UnsignedInteger64(2048));
			request.writeInt(1024);
			new FilenameHashingExtension().processMessage(
					new ByteArrayReader(request.toByteArray()), 7, subsystem);
		}
		assertNotNull(subsystem.lastReply);
		assertEquals(48, subsystem.lastReply.length);
		assertTrue(fixture.fs.openFiles.isEmpty());

		subsystem.failReplies = true;
		try (ByteArrayWriter request = new ByteArrayWriter()) {
			request.writeString("data.bin");
			request.writeString("md5");
			request.writeUINT64(UnsignedInteger64.ZERO);
			request.writeUINT64(new UnsignedInteger64(32));
			request.writeInt(0);
			new FilenameHashingExtension().processMessage(
					new ByteArrayReader(request.toByteArray()), 8, subsystem);
		}
		assertTrue(fixture.fs.openFiles.isEmpty());

		subsystem.lastReply = null;
		try (ByteArrayWriter request = new ByteArrayWriter()) {
			request.writeString("data.bin");
			request.writeString("md5");
			request.writeUINT64(UnsignedInteger64.ZERO);
			request.writeUINT64(new UnsignedInteger64(2048));
			request.writeInt(SftpLimits.MIN_HASH_BLOCK_SIZE - 1);
			new FilenameHashingExtension().processMessage(
					new ByteArrayReader(request.toByteArray()), 9, subsystem);
		}
		assertEquals(SftpSubsystem.STATUS_FX_FAILURE, subsystem.status);
		assertEquals(null, subsystem.lastReply);

		try (ByteArrayWriter request = new ByteArrayWriter()) {
			request.writeString("data.bin");
			request.writeString("md5");
			request.writeUINT64(UnsignedInteger64.ZERO);
			request.writeUINT64(new UnsignedInteger64(SftpLimits.MAX_EXTENSION_WORK_BYTES + 1));
			request.writeInt(0);
			new FilenameHashingExtension().processMessage(
					new ByteArrayReader(request.toByteArray()), 10, subsystem);
		}
		assertEquals(SftpSubsystem.STATUS_FX_FAILURE, subsystem.status);
		assertEquals(null, subsystem.lastReply);
	}

	@Test
	public void mkdirWithTrailingSeparatorUsesExactTargetParent() throws Exception {
		Fixture fixture = new Fixture(100);
		Files.createDirectories(fixture.home.resolve("parent"));
		assertTrue(fixture.fs.makeDirectory("parent/child///", null));
		assertTrue(Files.isDirectory(fixture.home.resolve("parent/child")));
	}

	@Test
	public void sftpStatusMessagesAreRedacted() throws Exception {
		Fixture fixture = new Fixture(100);
		WireSubsystem subsystem = new WireSubsystem(fixture);
		Field encoding = SftpSubsystem.class.getDeclaredField("charsetEncoding");
		encoding.setAccessible(true);
		encoding.set(subsystem, StandardCharsets.UTF_8);
		Field version = SftpSubsystem.class.getDeclaredField("version");
		version.setAccessible(true);
		version.setInt(subsystem, 3);

		subsystem.sendStatusMessage(3, SftpSubsystem.STATUS_FX_FAILURE,
				"database password=secret and /private/backend/path");
		String wire = new String(subsystem.lastReply, StandardCharsets.UTF_8);
		assertFalse(wire.contains("secret"));
		assertFalse(wire.contains("/private"));
		assertTrue(wire.contains("operation failed"));
	}

	private static final class Fixture {
		final Path home;
		final MockContext context;
		final MockConnection connection;
		final AbstractFileSystem fs;

		Fixture(long quota) throws Exception {
			Files.createDirectories(Path.of("target"));
			home = Files.createTempDirectory(Path.of("target"),
					"sftp-security-" + UUID.randomUUID() + "-");
			NioFileFactory factory = NioFileFactoryBuilder.create().withHome(home.toFile()).build();
			FileSystemPolicy policy = FileSystemPolicyBuilder.create()
					.withFileFactory(connection -> factory)
					.withConnectionUploadQuota(quota)
					.build();
			context = new MockContext() {
				@SuppressWarnings("unchecked")
				@Override
				public <P> P getPolicy(Class<P> type) {
					return type == FileSystemPolicy.class
							? (P) policy
							: super.getPolicy(type);
				}
			};
			connection = new MockConnection("user", "session",
					new InetSocketAddress("127.0.0.1", 22),
					new InetSocketAddress("127.0.0.1", 12345), context);
			fs = new AbstractFileSystem(connection, AbstractFileSystem.SFTP);
		}
	}

	private static class RecordingSubsystem extends SftpSubsystem {
		final Fixture fixture;
		final List<Integer> eventIds = new ArrayList<>();
		byte[] lastReply;
		int status = -1;
		boolean failReplies;
		boolean vetoEvents;

		RecordingSubsystem(Fixture fixture) {
			this.fixture = fixture;
		}

		@Override
		public AbstractFileSystem getFileSystem() {
			return fixture.fs;
		}

		@Override
		public Context getContext() {
			return fixture.context;
		}

		@Override
		public SshConnection getConnection() {
			return fixture.connection;
		}

		@Override
		public void fireEvent(Event event) {
			eventIds.add(event.getId());
			if (vetoEvents) {
				throw new SftpStatusEventException(SftpSubsystem.STATUS_FX_PERMISSION_DENIED);
			}
		}

		@Override
		public void sendStatusMessage(int id, int reason, String description) {
			status = reason;
		}

		@Override
		public void sendMessage(Packet packet) throws IOException {
			if (failReplies) {
				throw new IOException("synthetic reply failure");
			}
			lastReply = packet.toByteArray();
		}
	}

	private static final class WireSubsystem extends SftpSubsystem {
		final Fixture fixture;
		byte[] lastReply;

		WireSubsystem(Fixture fixture) {
			this.fixture = fixture;
		}

		@Override
		public SshConnection getConnection() {
			return fixture.connection;
		}

		@Override
		public void sendMessage(Packet packet) {
			lastReply = packet.toByteArray();
		}
	}
}
