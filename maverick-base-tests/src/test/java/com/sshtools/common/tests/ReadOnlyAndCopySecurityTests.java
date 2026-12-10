package com.sshtools.common.tests;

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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

import com.sshtools.common.files.AbstractFile;
import com.sshtools.common.files.ReadOnlyFileFactory;
import com.sshtools.common.files.direct.NioFileFactory.NioFileFactoryBuilder;
import com.sshtools.common.permissions.PermissionDeniedException;

public class ReadOnlyAndCopySecurityTests {

	@Test
	public void readOnlyWrapperBlocksEveryWriteAndSurvivesTraversal() throws Exception {
		Path home = Files.createTempDirectory("readonly-factory-");
		Files.writeString(home.resolve("file.txt"), "content");
		Files.createDirectory(home.resolve("folder"));
		Files.writeString(home.resolve("folder/child.txt"), "child");

		ReadOnlyFileFactory factory = new ReadOnlyFileFactory(NioFileFactoryBuilder.create()
				.withHome(home.toFile()).withoutSandbox().build());
		AbstractFile file = factory.getFile("file.txt");
		AbstractFile folder = factory.getFile("folder");
		AbstractFile child = folder.resolveFile("child.txt");

		assertSame(factory, child.getFileFactory());
		assertTrue(child instanceof ReadOnlyFileFactory.ReadOnlyAbstractFile);
		assertTrue(folder.getChildren().get(0) instanceof ReadOnlyFileFactory.ReadOnlyAbstractFile);
		assertTrue(child.getParentFile() instanceof ReadOnlyFileFactory.ReadOnlyAbstractFile);
		assertFalse(file.isWritable());

		assertDenied(file::createNewFile);
		assertDenied(file::truncate);
		assertDenied(() -> file.getOutputStream());
		assertDenied(() -> file.getOutputStream(true));
		assertDenied(() -> file.openFile(true));
		assertDenied(() -> file.copyFrom(file));
		assertDenied(() -> file.moveTo(file));
		assertDenied(() -> file.delete(false));
		assertDenied(() -> file.setAttributes(file.getAttributes()));
		assertDenied(() -> file.symlinkFrom("elsewhere"));
		assertDenied(() -> file.linkFrom("elsewhere"));
		assertDenied(() -> folder.createFolder());
	}

	@Test
	public void recursiveCopyRejectsSelfAndDescendantBeforeReadingChildren() throws Exception {
		Path home = Files.createTempDirectory("copy-self-");
		AbstractFile root = NioFileFactoryBuilder.create().withHome(home.toFile()).build()
				.getFile("");
		AbstractFile source = root.resolveFile("source");
		source.createFolder();
		AbstractFile descendant = source.resolveFile("nested");

		assertCopyDenied(descendant, source);
		assertCopyDenied(source, source);
		assertFalse(descendant.exists());
	}

	@Test
	public void recursiveCopyDepthIsBounded() throws Exception {
		Path home = Files.createTempDirectory("copy-depth-");
		Path sourcePath = home.resolve("source");
		Files.createDirectories(sourcePath);
		Path cursor = sourcePath;
		for (int i = 0; i < 130; i++) {
			cursor = Files.createDirectory(cursor.resolve("d"));
		}
		Files.writeString(cursor.resolve("value.txt"), "value");

		AbstractFile source = NioFileFactoryBuilder.create().withHome(home.toFile()).build().getFile("source");
		AbstractFile destination = source.getFileFactory().getFile("destination");
		assertCopyDenied(destination, source);
	}

	private void assertCopyDenied(AbstractFile destination, AbstractFile source) {
		try {
			destination.copyFrom(source);
			org.junit.Assert.fail("Expected copy to be rejected");
		} catch (IOException | PermissionDeniedException expected) {
			assertTrue(expected.getMessage().contains("cop")
					|| expected.getMessage().contains("limit")
					|| expected.getMessage().contains("itself"));
		}
	}

	private void assertDenied(ThrowingCall call) {
		try {
			call.run();
			org.junit.Assert.fail("Expected a read-only failure");
		} catch (Exception expected) {
			assertTrue(expected.getMessage().contains("read-only"));
		}
	}

	private interface ThrowingCall {
		void run() throws Exception;
	}
}
