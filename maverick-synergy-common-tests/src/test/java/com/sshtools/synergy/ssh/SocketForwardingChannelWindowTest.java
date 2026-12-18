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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;

import com.sshtools.common.forwarding.ForwardingPolicy;
import com.sshtools.common.forwarding.ForwardingPolicy.ForwardingPolicyBuilder;
import com.sshtools.common.ssh.Context;
import com.sshtools.common.ssh.SshConnection;

class SocketForwardingChannelWindowTest {

	@Test
	@SuppressWarnings("resource")
	void outboundBufferDoesNotConsumeLocalWindow() throws Exception {
		ForwardingPolicy policy = ForwardingPolicyBuilder.create().build();
		Context context = (Context) Proxy.newProxyInstance(
				getClass().getClassLoader(),
				new Class<?>[] { Context.class },
				(proxy, method, args) -> method.getName().equals("getPolicy") ? policy : defaultValue(method.getReturnType()));
		SshConnection connection = (SshConnection) Proxy.newProxyInstance(
				getClass().getClassLoader(),
				new Class<?>[] { SshConnection.class },
				(proxy, method, args) -> method.getName().equals("getContext") ? context : defaultValue(method.getReturnType()));
		LocalForwardingChannel<SshContext> channel = new LocalForwardingChannel<>(
				SocketForwardingChannel.LOCAL_FORWARDING_CHANNEL_TYPE, connection);
		long initialWindow = channel.getLocalWindow().longValue();

		channel.toChannel.put(ByteBuffer.wrap(new byte[] { 1, 2, 3 }));
		assertEquals(3, channel.toChannel.get(new byte[3], 0, 3));
		assertEquals(initialWindow, channel.getLocalWindow().longValue());

		channel.cache.put(ByteBuffer.wrap(new byte[] { 4, 5, 6 }));
		assertEquals(3, channel.cache.get(new byte[3], 0, 3));
		assertEquals(initialWindow - 3, channel.getLocalWindow().longValue());
	}

	private static Object defaultValue(Class<?> type) {
		if (!type.isPrimitive()) {
			return null;
		}
		if (type == boolean.class) {
			return false;
		}
		if (type == char.class) {
			return '\0';
		}
		return 0;
	}
}
