package com.sshtools.common.auth;

/*-
 * #%L
 * Base API
 * %%
 * Copyright (C) 2002 - 2024 JADAPTIVE Limited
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

import java.io.IOException;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.common.publickey.CriticalOption;
import com.sshtools.common.publickey.OpenSshCertificate;
import com.sshtools.common.publickey.SshPublicKeyFile;
import com.sshtools.common.publickey.authorized.Patterns;
import com.sshtools.common.ssh.SshConnection;
import com.sshtools.common.ssh.SshException;
import com.sshtools.common.ssh.components.SshPublicKey;

public class OpenSshCertificateAuthenticationProvider implements PublicKeyAuthenticationProvider {

	Set<SshPublicKey> caKeys = new HashSet<SshPublicKey>();
	
	public OpenSshCertificateAuthenticationProvider(SshPublicKey... caPublicKey) {
		caKeys.addAll(Arrays.asList(caPublicKey));
	}
	
	public OpenSshCertificateAuthenticationProvider(Collection<SshPublicKey> caPublicKeys) {
		caKeys.addAll(caPublicKeys);
	}
	
	public void addCAKey(SshPublicKey caKey) throws SshException {
		caKeys.add(caKey);
	}
	
	public void removeKey(SshPublicKey caKey) {
		caKeys.remove(caKey);
	}
	
	@Override
	public boolean isAuthorizedKey(SshPublicKey key, SshConnection con) throws IOException {
		
		if(!(key.isCertificate())) {
			return false;
		}
		
		OpenSshCertificate cert = (OpenSshCertificate) key;
		
		if(cert.getType()!=OpenSshCertificate.SSH_CERT_TYPE_USER) {
			return false;
		}
		
		BigInteger now = BigInteger.valueOf(System.currentTimeMillis() / 1000L);
		BigInteger validAfter = cert.getValidAfterValue().bigIntValue();
		BigInteger validBefore = cert.getValidBeforeValue().bigIntValue();
		if (now.compareTo(validAfter) < 0 || now.compareTo(validBefore) >= 0) {
			return false;
		}

		String username = con == null ? null : con.getUsername();
		if (username == null || username.isEmpty()
				|| cert.getPrincipals().isEmpty()
				|| !cert.getPrincipals().contains(username)) {
			return false;
		}

		for (CriticalOption option : cert.getCriticalOptionsList()) {
			if (!option.isKnown() || CriticalOption.FORCE_COMMAND.equals(option.getName())) {
				return false;
			}
			if (CriticalOption.SOURCE_ADDRESS.equals(option.getName())) {
				try {
					String value = option.getStringValue();
					if (!Patterns.matchesWithCIDR(
							Arrays.asList(value.split(",", -1)),
							con.getRemoteIPAddress())) {
						return false;
					}
				} catch (IOException | IllegalArgumentException | IllegalStateException e) {
					return false;
				}
			} else {
				return false;
			}
		}
		
		for(SshPublicKey k : caKeys) {
			if(cert.getSignedBy().equals(k)) {
				return true;
			}
		}
		
		return false;
	}

	@Override
	public Iterator<SshPublicKeyFile> getKeys(SshConnection con) throws PermissionDeniedException, IOException {
		throw new UnsupportedOperationException();
	}

	@Override
	public void remove(SshPublicKey key, SshConnection con) throws IOException, PermissionDeniedException, SshException {
		throw new UnsupportedOperationException();
	}

	@Override
	public void add(SshPublicKey key, String comment, SshConnection con)
			throws IOException, PermissionDeniedException, SshException {
		throw new UnsupportedOperationException();
	}

	@Override
	public boolean checkKey(SshPublicKey key, SshConnection con) throws IOException {
		return isAuthorizedKey(key, con);
	}

}
