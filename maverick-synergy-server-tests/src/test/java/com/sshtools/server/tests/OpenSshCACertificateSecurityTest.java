package com.sshtools.server.tests;

/*-
 * #%L
 * Server API Tests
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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

import org.junit.jupiter.api.Test;

import com.sshtools.common.publickey.CertificateExtension;
import com.sshtools.common.publickey.CriticalOption;
import com.sshtools.common.publickey.SshCertificateAuthority;
import com.sshtools.common.publickey.SshKeyPairGenerator;
import com.sshtools.common.ssh.SshConnection;
import com.sshtools.common.ssh.components.SshCertificate;
import com.sshtools.common.ssh.components.SshKeyPair;
import com.sshtools.common.ssh.components.SshPublicKey;
import com.sshtools.server.OpenSshCACertificateStoreImpl;

class OpenSshCACertificateSecurityTest {

	@Test
	void enforcesPrincipalsAndKnownCriticalOptions() throws Exception {
		SshKeyPair ca = SshKeyPairGenerator.generateKeyPair(
				SshKeyPairGenerator.SSH2_RSA, 1024);
		SshKeyPair user = SshKeyPairGenerator.generateKeyPair(
				SshKeyPairGenerator.SSH2_RSA, 1024);
		SshConnection connection = mock(SshConnection.class);
		when(connection.getUsername()).thenReturn("alice");
		when(connection.getRemoteIPAddress()).thenReturn("192.0.2.25");
		OpenSshCACertificateStoreImpl store = new OpenSshCACertificateStoreImpl(ca.getPublicKey());

		SshPublicKey allowed = certificate(user, ca, List.of("alice"),
				new CriticalOption.Builder().sourceAddress("192.0.2.0/24").build());
		assertTrue(store.isAuthorizedKey(allowed, connection));

		assertFalse(store.isAuthorizedKey(certificate(user, ca, List.of("bob"), List.of()), connection));
		assertFalse(store.isAuthorizedKey(certificate(user, ca, List.of(), List.of()), connection));
		assertFalse(store.isAuthorizedKey(certificate(user, ca, List.of("alice"),
				new CriticalOption.Builder().sourceAddress("198.51.100.0/24").build()), connection));
		assertFalse(store.isAuthorizedKey(certificate(user, ca, List.of("alice"),
				new CriticalOption.Builder().sourceAddress("!192.0.2.25/32", "192.0.2.0/24").build()),
				connection));
		assertFalse(store.isAuthorizedKey(certificate(user, ca, List.of("alice"),
				new CriticalOption.Builder().forceCommand("/bin/true").build()), connection));
		assertFalse(store.isAuthorizedKey(certificate(user, ca, List.of("alice"),
				new CriticalOption.Builder().createCustomOption("future-restriction", "value").build()),
				connection));
	}

	private SshPublicKey certificate(SshKeyPair user, SshKeyPair ca,
			List<String> principals, List<CriticalOption> options) throws Exception {
		return SshCertificateAuthority.generateCertificate(user,
				1, SshCertificate.SSH_CERT_TYPE_USER, "test", principals,
				1, Calendar.DATE, TimeZone.getTimeZone("UTC"), options,
				new CertificateExtension.Builder().defaultExtensions().build(),
				ca).getCertificate();
	}
}
