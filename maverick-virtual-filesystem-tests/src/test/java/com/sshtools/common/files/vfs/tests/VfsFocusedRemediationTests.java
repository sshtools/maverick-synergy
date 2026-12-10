package com.sshtools.common.files.vfs.tests;

/*-
 * #%L
 * Virtual File System Tests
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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Assume;
import org.junit.Test;

import com.sshtools.common.files.AbstractFile;
import com.sshtools.common.files.AbstractFileFactory;
import com.sshtools.common.files.ReadOnlyFileFactory;
import com.sshtools.common.files.direct.NioFileFactory.NioFileFactoryBuilder;
import com.sshtools.common.files.vfs.VFSFileFactory;
import com.sshtools.common.files.vfs.VirtualFile;
import com.sshtools.common.files.vfs.VirtualFileFactory;
import com.sshtools.common.files.vfs.VirtualMappedFile;
import com.sshtools.common.files.vfs.VirtualMountTemplate;
import com.sshtools.common.permissions.PermissionDeniedException;

public class VfsFocusedRemediationTests {

	@Test
	public void vfsFactoryAcceptsOnlyConfinedRelativePaths() throws Exception {
		Path root = Files.createTempDirectory("vfs-root-");
		Files.writeString(root.resolve("inside.txt"), "inside");
		VFSFileFactory factory = new VFSFileFactory(root.toUri().toASCIIString());

		assertEquals("inside", Files.readString(Path.of(factory.getFile("inside.txt").getAbsolutePath()
				.substring("file:".length()))));
		assertDenied(() -> factory.getFile(root.resolve("inside.txt").toUri().toASCIIString()));
		assertDenied(() -> factory.getFile(root.resolve("inside.txt").toAbsolutePath().toString()));
		assertDenied(() -> factory.getFile("../outside.txt"));
		assertDenied(() -> factory.getFile("%2e%2e/outside.txt"));
		assertDenied(() -> factory.getFile("%252e%252e/outside.txt"));
		assertDenied(() -> factory.getFile("dir%2f..%2foutside.txt"));
		assertDenied(() -> factory.getFile("", "../outside.txt"));
		assertDenied(() -> factory.getFile("inside.txt", "../../outside.txt"));
	}

	@Test
	public void vfsRecursiveCopyCannotFollowSymlinkOutsideRoot() throws Exception {
		Path root = Files.createTempDirectory("vfs-copy-root-");
		Path outside = Files.createTempDirectory("vfs-copy-outside-");
		Files.createDirectories(root.resolve("source"));
		Files.writeString(outside.resolve("secret.txt"), "secret");
		try {
			Files.createSymbolicLink(root.resolve("source/link"), outside);
		} catch (UnsupportedOperationException | IOException e) {
			Assume.assumeNoException(e);
		}

		VFSFileFactory factory = new VFSFileFactory(root.toUri().toASCIIString());
		try {
			factory.getFile("destination").copyFrom(factory.getFile("source"));
			fail("Expected recursive copy through an escaping symlink to be rejected");
		} catch (IOException | PermissionDeniedException expected) {
			assertFalse(Files.exists(root.resolve("destination/link/secret.txt")));
		}
	}

	@Test
	public void mountRootsCannotBeMovedOrDeleted() throws Exception {
		Path root = Files.createTempDirectory("virtual-root-");
		Path childRoot = Files.createDirectories(root.resolve("mounted"));
		VirtualFileFactory factory = virtualFactory(root, childRoot);
		VirtualFile mountRoot = factory.getFile("/mounted");

		assertDenied(() -> mountRoot.moveTo(factory.getFile("/moved")));
		assertDenied(() -> mountRoot.delete(true));
		assertTrue(Files.isDirectory(childRoot));
	}

	@Test
	public void childMoveUsesCanonicalBackingObjects() throws Exception {
		Path root = Files.createTempDirectory("virtual-move-");
		Path targetRoot = Files.createTempDirectory("virtual-target-");
		Files.writeString(root.resolve("source.txt"), "source");
		VirtualFileFactory factory = virtualFactory(root, targetRoot);

		factory.getFile("/source.txt").moveTo(factory.getFile("/mounted/destination.txt"));

		assertFalse(Files.exists(root.resolve("source.txt")));
		assertEquals("source", Files.readString(targetRoot.resolve("destination.txt")));
	}

	@Test
	public void aliasSelectsCanonicalReadOnlyGoverningMount() throws Exception {
		Path root = Files.createTempDirectory("virtual-alias-");
		Path shared = Files.createDirectories(root.resolve("shared"));
		Files.writeString(shared.resolve("secret.txt"), "secret");
		try {
			Files.createSymbolicLink(root.resolve("alias"), shared);
		} catch (UnsupportedOperationException | IOException e) {
			Assume.assumeNoException(e);
		}

		VirtualFileFactory factory = new VirtualFileFactory(
				new VirtualMountTemplate("/", root.toString(), nio(root, false), false),
				new VirtualMountTemplate("/shared", shared.toString(), new ReadOnlyFileFactory(nio(shared, false)), false));
		AbstractFile aliased = factory.getFile("/alias/secret.txt");

		assertTrue(aliased instanceof VirtualMappedFile);
		assertEquals("/shared", ((VirtualMappedFile) aliased).getParentMount().getMount());
		assertFalse(aliased.isWritable());
		assertDenied(() -> aliased.getOutputStream());
	}

	@Test
	public void crossMountSymlinkAndAmbiguousBackingRootsAreRejected() throws Exception {
		Path root = Files.createTempDirectory("virtual-cross-");
		Path outside = Files.createTempDirectory("virtual-outside-");
		Files.writeString(outside.resolve("secret.txt"), "secret");
		try {
			Files.createSymbolicLink(root.resolve("escape"), outside);
		} catch (UnsupportedOperationException | IOException e) {
			Assume.assumeNoException(e);
		}
		VirtualFileFactory cross = new VirtualFileFactory(
				new VirtualMountTemplate("/", root.toString(), nio(root, false), false));
		assertDenied(() -> cross.getFile("/escape/secret.txt"));

		Path shared = Files.createDirectories(root.resolve("shared"));
		try {
			Files.createSymbolicLink(root.resolve("ambiguous"), shared);
		} catch (UnsupportedOperationException | IOException e) {
			Assume.assumeNoException(e);
		}
		VirtualFileFactory ambiguous = new VirtualFileFactory(
				new VirtualMountTemplate("/", root.toString(), nio(root, false), false),
				new VirtualMountTemplate("/one", shared.toString(), nio(shared, false), false),
				new VirtualMountTemplate("/two", shared.toString(), nio(shared, false), false));
		assertDenied(() -> ambiguous.getFile("/ambiguous/file.txt"));
	}

	private VirtualFileFactory virtualFactory(Path root, Path mounted) throws Exception {
		return new VirtualFileFactory(
				new VirtualMountTemplate("/", root.toString(), nio(root, false), false),
				new VirtualMountTemplate("/mounted", mounted.toString(), nio(mounted, false), false));
	}

	private AbstractFileFactory<?> nio(Path root, boolean sandbox) {
		var builder = NioFileFactoryBuilder.create().withHome(root.toFile());
		return builder.withSandbox(sandbox).build();
	}

	private void assertDenied(ThrowingCall call) {
		try {
			call.run();
			fail("Expected permission denial");
		} catch (PermissionDeniedException expected) {
		} catch (Exception e) {
			fail("Expected PermissionDeniedException but got " + e);
		}
	}

	private interface ThrowingCall {
		void run() throws Exception;
	}
}
