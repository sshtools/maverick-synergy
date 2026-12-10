package com.sshtools.server;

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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ProxyProtocolSecurityTest {

	@Test
	void parsesOnlyCompleteNumericProxyTcpLines() throws Exception {
		var directive = TransportProtocolServer.parseProxyProtocolLine(
				"PROXY TCP4 192.0.2.10 203.0.113.5 49152 22");
		assertArrayEquals(new byte[] { (byte) 192, 0, 2, 10 },
				directive.sourceAddress.getAddress());
		assertArrayEquals(new byte[] { (byte) 203, 0, 113, 5 },
				directive.targetAddress.getAddress());
	}

	@Test
	void rejectsPartialFamilyMismatchedAndTrailingDirectives() {
		assertThrows(Exception.class, () -> TransportProtocolServer.parseProxyProtocolLine(
				"PROXY TCP4 192.0.2.10 203.0.113.5 49152"));
		assertThrows(Exception.class, () -> TransportProtocolServer.parseProxyProtocolLine(
				"PROXY TCP4 2001:db8::1 203.0.113.5 49152 22"));
		assertThrows(Exception.class, () -> TransportProtocolServer.parseProxyProtocolLine(
				"PROXY TCP4 192.0.2.10 203.0.113.5 49152 22 extra"));
		assertThrows(Exception.class, () -> TransportProtocolServer.parseProxyProtocolLine(
				"PROXY TCP4 proxy.example 203.0.113.5 49152 22"));
	}
}
