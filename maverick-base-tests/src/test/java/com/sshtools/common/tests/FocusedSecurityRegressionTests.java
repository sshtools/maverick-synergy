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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.lang.reflect.Field;
import java.security.spec.InvalidKeySpecException;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import org.junit.BeforeClass;
import org.junit.Test;

import com.sshtools.common.auth.OpenSshCertificateAuthenticationProvider;
import com.sshtools.common.config.AdaptiveConfiguration;
import com.sshtools.common.files.UploadQuota;
import com.sshtools.common.publickey.CertificateExtension;
import com.sshtools.common.publickey.CriticalOption;
import com.sshtools.common.publickey.OpenSshCertificate;
import com.sshtools.common.publickey.SshCertificateAuthority;
import com.sshtools.common.publickey.SshKeyPairGenerator;
import com.sshtools.common.publickey.SshPublicKeyFileFactory;
import com.sshtools.common.ssh.SshException;
import com.sshtools.common.ssh.components.ComponentFactory;
import com.sshtools.common.ssh.components.SshKeyPair;
import com.sshtools.common.ssh.components.SshCertificate;
import com.sshtools.common.ssh.components.SshCipher;
import com.sshtools.common.ssh.components.jce.AES128Ctr;
import com.sshtools.common.ssh.components.jce.AES256Ctr;
import com.sshtools.common.ssh.components.jce.Ssh2DsaPublicKey;
import com.sshtools.common.ssh.components.jce.Ssh2RsaPublicKey;
import com.sshtools.common.util.ByteArrayReader;
import com.sshtools.common.util.ByteArrayWriter;

public class FocusedSecurityRegressionTests {

	private static SshKeyPair rsa;

	@BeforeClass
	public static void createKeys() throws Exception {
		rsa = SshKeyPairGenerator.generateKeyPair(SshKeyPairGenerator.SSH2_RSA, 1024);
	}

	@Test
	public void adaptiveConfigurationIgnoresClientIdentForSecuritySettings() throws Exception {
		AdaptiveConfiguration config = AdaptiveConfiguration.getConfiguration(
				"target/focused-security-sshd.cfg");
		config.setPatternConfig("attacker-client", AdaptiveConfiguration.PASSWORD_AUTHENTICATION, "false");

		assertTrue(config.getBoolean(AdaptiveConfiguration.PASSWORD_AUTHENTICATION, true,
				"203.0.113.9", "attacker-client"));
		assertEquals("false", config.getPatternConfig(AdaptiveConfiguration.PASSWORD_AUTHENTICATION,
				"attacker-client"));
	}

	@Test
	public void adaptiveConfigurationIgnoresClientIdentForAlgorithmLists() throws Exception {
		AdaptiveConfiguration config = AdaptiveConfiguration.getConfiguration(
				"target/focused-security-algorithms.cfg");
		String supported = "safe,compatible";
		String attackerSelection = "safe";
		for (String key : List.of(AdaptiveConfiguration.CIPHERS, AdaptiveConfiguration.MACS,
				AdaptiveConfiguration.KEY_EXCHANGE, AdaptiveConfiguration.PUBLIC_KEYS)) {
			config.setPatternConfig("attacker-client", key, attackerSelection);
			assertEquals(supported,
					config.createAlgorithmList(supported, key, "attacker-client", "203.0.113.9"));
		}

		ComponentFactory<SshCipher> factory = new ComponentFactory<>(null);
		factory.add(new AES128Ctr.AES128CtrFactory());
		factory.add(new AES256Ctr.AES256CtrFactory());
		config.setPatternConfig("attacker-client", AdaptiveConfiguration.CIPHERS, "aes128-ctr");
		assertEquals(factory.list("aes256-ctr"),
				config.createAlgorithmList(factory, AdaptiveConfiguration.CIPHERS,
						"aes256-ctr", "attacker-client", "203.0.113.9"));
	}

	@Test
	public void certificateProviderEnforcesHardenedUserCertificatePolicy() throws Exception {
		SshKeyPair ca = SshKeyPairGenerator.generateKeyPair(
				SshKeyPairGenerator.SSH2_RSA, 1024);
		SshKeyPair otherCa = SshKeyPairGenerator.generateKeyPair(
				SshKeyPairGenerator.SSH2_RSA, 1024);
		OpenSshCertificateAuthenticationProvider provider =
				new OpenSshCertificateAuthenticationProvider(ca.getPublicKey());
		MockConnection connection = connection("alice", "192.0.2.25");

		assertTrue(provider.isAuthorizedKey(certificate(rsa, ca, List.of("alice"),
				SshCertificate.SSH_CERT_TYPE_USER, List.of(
						new CriticalOption.Builder().sourceAddress("192.0.2.0/24").build().get(0)),
				1), connection));
		assertFalse(provider.isAuthorizedKey(certificate(rsa, ca, List.of(),
				SshCertificate.SSH_CERT_TYPE_USER, List.of(), 1), connection));
		assertFalse(provider.isAuthorizedKey(certificate(rsa, ca, List.of("bob"),
				SshCertificate.SSH_CERT_TYPE_USER, List.of(), 1), connection));
		assertFalse(provider.isAuthorizedKey(certificate(rsa, ca, List.of("alice"),
				SshCertificate.SSH_CERT_TYPE_HOST, List.of(), 1), connection));
		assertFalse(provider.isAuthorizedKey(certificate(rsa, ca, List.of("alice"),
				SshCertificate.SSH_CERT_TYPE_USER, List.of(), -2), connection));
		assertFalse(provider.isAuthorizedKey(certificate(rsa, otherCa, List.of("alice"),
				SshCertificate.SSH_CERT_TYPE_USER, List.of(), 1), connection));
		assertFalse(provider.isAuthorizedKey(certificate(rsa, ca, List.of("alice"),
				SshCertificate.SSH_CERT_TYPE_USER, new CriticalOption.Builder()
						.sourceAddress("198.51.100.0/24").build(), 1), connection));
		assertFalse(provider.isAuthorizedKey(certificate(rsa, ca, List.of("alice"),
				SshCertificate.SSH_CERT_TYPE_USER, new CriticalOption.Builder()
						.forceCommand("/bin/true").build(), 1), connection));
		assertFalse(provider.isAuthorizedKey(certificate(rsa, ca, List.of("alice"),
				SshCertificate.SSH_CERT_TYPE_USER, new CriticalOption.Builder()
						.createCustomOption("future-option", "value").build(), 1), connection));
		assertFalse(provider.isAuthorizedKey(certificate(rsa, ca, List.of("alice"),
				SshCertificate.SSH_CERT_TYPE_USER, List.of(), 1),
				connection("", "192.0.2.25")));
	}

	@Test
	public void adaptiveConfigurationUsesUnambiguousCacheKeys() throws Exception {
		AdaptiveConfiguration config = AdaptiveConfiguration.getConfiguration(
				"target/focused-security-cache.cfg");
		config.setPatternConfig("a,b", "CacheA", "first");
		config.setPatternConfig("a", "CacheA", "wrong");
		config.setPatternConfig("b,c", "CacheA", "second");

		assertEquals("first", config.getPatternConfig("CacheA", "a,b", "c"));
		assertEquals("wrong", config.getPatternConfig("CacheA", "a", "b,c"));
	}

	@Test
	public void adaptiveConfigurationBoundsItsAttackerControlledValueCache() throws Exception {
		AdaptiveConfiguration config = AdaptiveConfiguration.getConfiguration(
				"target/focused-security-bounded-cache.cfg");
		config.setPatternConfig(".*", "Bounded", "value");
		for (int i = 0; i < 2048; i++) {
			config.getPatternConfig("Bounded", "peer-" + i);
		}
		Field cacheField = AdaptiveConfiguration.class.getDeclaredField("cachedValues");
		cacheField.setAccessible(true);
		assertTrue(((Map<?, ?>) cacheField.get(config)).size() <= 1024);
	}

	@Test
	public void rejectsOversizedDsaParametersBeforeJce() {
		BigInteger huge = BigInteger.ONE.shiftLeft(9000);
		assertThrows(InvalidKeySpecException.class,
				() -> new Ssh2DsaPublicKey(huge, BigInteger.valueOf(3), BigInteger.TWO, BigInteger.TWO));
	}

	@Test
	public void publicKeyDecoderRejectsTrailingBytes() throws Exception {
		byte[] encoded = rsa.getPublicKey().getEncoded();
		byte[] trailing = Arrays.copyOf(encoded, encoded.length + 1);
		assertThrows(IOException.class, () -> SshPublicKeyFileFactory.decodeSSH2PublicKey(trailing));
	}

	@Test
	public void certificateDecoderBoundsRecursiveSignerKeys() throws Exception {
		SshKeyPair root = SshKeyPairGenerator.generateKeyPair(
				SshKeyPairGenerator.SSH2_RSA, 1024);
		OpenSshCertificate certificate = SshCertificateAuthority.generateCertificate(
				rsa.getPublicKey(), 1, SshCertificate.SSH_CERT_TYPE_USER, "chain",
				List.of("alice"), 1, Calendar.DATE, TimeZone.getTimeZone("UTC"),
				List.<CriticalOption>of(), List.<CertificateExtension>of(), root);
		byte[] nested = certificate.getEncoded();
		for (int i = 0; i < 6; i++) {
			nested = replaceCertificateSigner(certificate.getEncoded(), nested);
		}
		byte[] finalCertificate = nested;
		assertThrows(IOException.class,
				() -> SshPublicKeyFileFactory.decodeSSH2PublicKey(finalCertificate));
	}

	private byte[] replaceCertificateSigner(byte[] encoded, byte[] signer) throws Exception {
		try (ByteArrayReader reader = new ByteArrayReader(encoded);
				ByteArrayWriter writer = new ByteArrayWriter()) {
			reader.readString();
			reader.readBinaryString();
			reader.readBigInteger();
			reader.readBigInteger();
			reader.readUINT64();
			reader.readInt();
			reader.readString();
			reader.readBinaryString();
			reader.readUINT64();
			reader.readUINT64();
			reader.readBinaryString();
			reader.readBinaryString();
			reader.readString();
			int signerOffset = reader.getPosition();
			reader.readBinaryString();
			int trailingOffset = reader.getPosition();
			writer.write(encoded, 0, signerOffset);
			writer.writeBinaryString(signer);
			writer.write(encoded, trailingOffset, encoded.length - trailingOffset);
			return writer.toByteArray();
		}
	}

	@Test
	public void rsaRejectsUnknownWrappedSignatureAlgorithms() throws Exception {
		Ssh2RsaPublicKey key = (Ssh2RsaPublicKey) rsa.getPublicKey();
		try (ByteArrayWriter writer = new ByteArrayWriter()) {
			writer.writeString("ssh-rsa-attacker");
			writer.writeBinaryString(new byte[key.getSignatureLength()]);
			assertThrows(SshException.class, () -> key.verifySignature(writer.toByteArray(), new byte[0]));
		}
	}

	@Test
	public void uploadQuotaIsOverflowSafeAndRollsBackOnlyReservedBytes() {
		MockConnection connection = new MockConnection("user", "session",
				new InetSocketAddress("127.0.0.1", 22),
				new InetSocketAddress("127.0.0.1", 12345), null);
		assertTrue(UploadQuota.reserve(connection, Long.MAX_VALUE, Long.MAX_VALUE - 1));
		assertFalse(UploadQuota.reserve(connection, Long.MAX_VALUE, 2));
		assertEquals(Long.MAX_VALUE - 1, UploadQuota.used(connection));
		UploadQuota.rollback(connection, Long.MAX_VALUE - 5);
		assertEquals(4, UploadQuota.used(connection));
	}

	private MockConnection connection(String username, String remoteIp) {
		return new MockConnection(username, "session",
				new InetSocketAddress("127.0.0.1", 22),
				new InetSocketAddress(remoteIp, 12345), null) {
			@Override
			public String getRemoteIPAddress() {
				return remoteIp;
			}
		};
	}

	private OpenSshCertificate certificate(SshKeyPair user, SshKeyPair ca,
			List<String> principals, int type, List<CriticalOption> options,
			int validityDays) throws Exception {
		return SshCertificateAuthority.generateCertificate(user,
				1, type, "test", principals, validityDays, Calendar.DATE,
				TimeZone.getTimeZone("UTC"), options, List.of(), ca).getCertificate();
	}
}
