package com.sshtools.bc.tests;

/*-
 * #%L
 * BouncyCastle JCE Support Tests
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

import java.io.StringReader;

import org.bouncycastle.asn1.pkcs.PBES2Parameters;
import org.bouncycastle.asn1.pkcs.PBKDF2Params;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo;

import com.sshtools.common.publickey.InvalidPassphraseException;
import com.sshtools.common.publickey.SshKeyPairGenerator;
import com.sshtools.common.publickey.SshPrivateKeyFile;
import com.sshtools.common.publickey.SshPrivateKeyFileFactory;
import com.sshtools.common.ssh.components.ComponentManager;
import com.sshtools.common.ssh.components.jce.JCEProvider;

import junit.framework.TestCase;

public class BCPrivateKeyEncryptionTest extends TestCase {

	@Override
	protected void setUp() {
		JCEProvider.enableBouncyCastle(true);
		ComponentManager.reset();
	}

	public void testEncryptedPemUsesIteratedSaltedPkcs8() throws Exception {
		var pair = SshKeyPairGenerator.generateKeyPair(
				SshKeyPairGenerator.SSH2_RSA, 1024);
		SshPrivateKeyFile file = SshPrivateKeyFileFactory.create(
				pair, "password", SshPrivateKeyFileFactory.OPENSSL_FORMAT);
		String formatted = new String(file.getFormattedKey(), "UTF-8");
		assertTrue(formatted.contains("BEGIN ENCRYPTED PRIVATE KEY"));
		assertFalse(formatted.contains("DEK-Info:"));

		Object parsedObject;
		try (PEMParser parser = new PEMParser(new StringReader(formatted))) {
			parsedObject = parser.readObject();
		}
		assertTrue(parsedObject instanceof PKCS8EncryptedPrivateKeyInfo);
		PKCS8EncryptedPrivateKeyInfo encrypted =
				(PKCS8EncryptedPrivateKeyInfo) parsedObject;
		assertEquals(PKCSObjectIdentifiers.id_PBES2,
				encrypted.getEncryptionAlgorithm().getAlgorithm());
		PBES2Parameters pbes2 = PBES2Parameters.getInstance(
				encrypted.getEncryptionAlgorithm().getParameters());
		assertEquals(PKCSObjectIdentifiers.id_PBKDF2,
				pbes2.getKeyDerivationFunc().getAlgorithm());
		PBKDF2Params pbkdf2 = PBKDF2Params.getInstance(
				pbes2.getKeyDerivationFunc().getParameters());
		assertTrue(pbkdf2.getSalt().length >= 16);
		assertTrue(pbkdf2.getIterationCount().intValueExact() >= 100000);
		assertEquals(PKCSObjectIdentifiers.id_hmacWithSHA256,
				pbkdf2.getPrf().getAlgorithm());

		assertNotNull(SshPrivateKeyFileFactory.parse(file.getFormattedKey()).toKeyPair("password"));
		try {
			SshPrivateKeyFileFactory.parse(file.getFormattedKey()).toKeyPair("wrong");
			fail("Expected an invalid passphrase failure");
		} catch (InvalidPassphraseException expected) {
		}
	}
}
