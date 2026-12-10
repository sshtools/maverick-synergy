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

import java.net.InetSocketAddress;

import org.junit.Test;

import com.sshtools.common.auth.UsernamePolicy;
import com.sshtools.common.forwarding.ForwardingPolicy;
import com.sshtools.common.forwarding.ForwardingPolicy.ForwardingPolicyBuilder;
import com.sshtools.common.forwarding.ForwardingRequest;
import com.sshtools.common.forwarding.ForwardingRequest.ForwardingRole;
import com.sshtools.common.forwarding.ForwardingRequest.ForwardingType;

public class ForwardingSecurityRegressionTests {

	@Test
	public void emptyForwardingGrantsDenyDestinations() {
		ForwardingPolicy policy = ForwardingPolicyBuilder.create()
				.allowTCPForwarding()
				.build();
		ForwardingRequest request = ForwardingRequest.ofTcpDestination("127.0.0.1", 22);

		assertFalse(policy.validate(null, ForwardingRole.CONNECT, ForwardingType.LOCAL, request));
	}

	@Test
	public void explicitForwardingGrantsAuthorizePinnedAddress() throws Exception {
		ForwardingPolicy policy = ForwardingPolicyBuilder.create()
				.allowTCPForwarding()
				.build();
		ForwardingPolicy legacy = policy;
		legacy.grantForwarding("127.0.0.1:22");
		ForwardingRequest resolved = policy.resolveAndValidate(null, ForwardingRole.CONNECT,
				ForwardingType.LOCAL, ForwardingRequest.ofTcpDestination("localhost", 22))
				.orElseThrow();

		InetSocketAddress address = resolved.resolvedDestinationAddress().orElseThrow();
		assertTrue(address.getAddress().isLoopbackAddress());
		assertSame(resolved, resolved.resolve());
	}

	@Test
	public void usernamePolicyRejectsPathAndControlSyntax() {
		assertTrue(UsernamePolicy.isValid("alice.smith-2"));
		assertFalse(UsernamePolicy.isValid("../alice"));
		assertFalse(UsernamePolicy.isValid("alice/bob"));
		assertFalse(UsernamePolicy.isValid("alice\u0000bob"));
		assertFalse(UsernamePolicy.isValid("."));
		assertFalse(UsernamePolicy.isValid(".."));
	}
}
