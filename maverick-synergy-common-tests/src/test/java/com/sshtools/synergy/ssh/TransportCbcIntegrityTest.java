package com.sshtools.synergy.ssh;

/*-
 * #%L
 * Common API Tests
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.junit.jupiter.api.Test;

import com.sshtools.common.ssh.components.jce.AES128Cbc;
import com.sshtools.common.ssh.components.jce.AES128Ctr;
import com.sshtools.common.ssh.components.jce.HmacSha256;
import com.sshtools.common.ssh.components.jce.HmacSha256ETM;

class TransportCbcIntegrityTest {

	@Test
	void negotiationRejectsCbcWithEncryptAndMac() throws Exception {
		assertThrows(IOException.class,
				() -> TransportProtocol.validateCbcIntegrityFirst(
						new AES128Cbc(), new HmacSha256()));
		assertThrows(IOException.class,
				() -> TransportProtocol.validateCbcIntegrityFirst(
						new AES128Cbc(), null));
	}

	@Test
	void negotiationAllowsCbcOnlyWithEncryptThenMac() throws Exception {
		assertTrue(TransportProtocol.usesIntegrityFirstPacketFormat(
				new AES128Cbc(), new HmacSha256ETM()));
	}

	@Test
	void nonCbcFramingRetainsEncryptAndMacCompatibility() throws Exception {
		assertFalse(TransportProtocol.usesIntegrityFirstPacketFormat(
				new AES128Ctr(), new HmacSha256()));
	}
}
