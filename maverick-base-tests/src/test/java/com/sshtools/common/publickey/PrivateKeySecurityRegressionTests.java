package com.sshtools.common.publickey;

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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.sshtools.common.ssh.components.SshKeyPair;

public class PrivateKeySecurityRegressionTests {

	@Rule
	public TemporaryFolder temporary = new TemporaryFolder();

	@Test
	public void legacyPemWriterUsesIteratedSaltedKdf() throws Exception {
		PEMWriter writer = new PEMWriter();
		writer.setType(PEM.RSA_PRIVATE_KEY);
		byte[] plaintext = "private-key-payload".getBytes("UTF-8");
		byte[] encrypted = writer.encryptPayload(plaintext, "correct horse battery staple");

		StringWriter formatted = new StringWriter();
		writer.write(formatted, encrypted);
		String pem = formatted.toString();
		assertTrue(pem.contains("KDF-Info: PBKDF2-HMAC-SHA256"));
		assertTrue(pem.contains("KDF-Iterations: "));
		assertFalse(pem.contains("KDF-Info: MD5"));

		byte[] decrypted = new PEMReader(new StringReader(pem)).decryptPayload(
				"correct horse battery staple");
		byte[] content = new byte[plaintext.length];
		System.arraycopy(decrypted, 0, content, 0, content.length);
		assertArrayEquals(plaintext, content);
	}

	@Test
	public void privateKeyCreationIsOwnerOnlyAndSafelyReplaced() throws Exception {
		SshKeyPair pair = SshKeyPairGenerator.generateKeyPair(
				SshKeyPairGenerator.SSH2_RSA, 1024);
		File target = temporary.newFile("id_test");
		Files.write(target.toPath(), "old".getBytes("UTF-8"));

		SshPrivateKeyFileFactory.createFile(pair, "passphrase", target);
		assertTrue(target.length() > 3);
		try {
			Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(target.toPath());
			assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
					permissions);
		} catch (UnsupportedOperationException e) {
			// Non-POSIX platforms use the safe FileChannel/temp-file fallback.
		}
		SshPrivateKeyFileFactory.parse(target).toKeyPair("passphrase");
	}
}
