package com.sshtools.synergy.nio.ssl;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.channels.SocketChannel;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.sshtools.synergy.nio.ProtocolEngine;

class TlsSecurityRegressionTest {

	@Test
	void initialHandshakeCompletionIsOneShot() throws Exception {
		AtomicInteger connections = new AtomicInteger();
		ProtocolEngine engine = (ProtocolEngine) Proxy.newProxyInstance(
				ProtocolEngine.class.getClassLoader(),
				new Class<?>[] { ProtocolEngine.class },
				(proxy, method, args) -> {
					if ("onSocketConnect".equals(method.getName())) {
						connections.incrementAndGet();
					}
					return defaultValue(method.getReturnType());
				});
		SSLSocketConnection connection = new SSLSocketConnection(null);
		setField(connection, "protocolEngine", engine);
		setField(connection, "initialHandshake", true);

		assertTrue(connection.finishInitialHandshake());
		assertFalse(connection.finishInitialHandshake());
		assertFalse(connection.finishInitialHandshake());
		assertEquals(1, connections.get());
	}

	@Test
	void expiredRawHandshakeIsClosed() throws Exception {
		SSLSocketConnection connection = new SSLSocketConnection(null);
		AtomicInteger closes = new AtomicInteger();
		ProtocolEngine engine = (ProtocolEngine) Proxy.newProxyInstance(
				ProtocolEngine.class.getClassLoader(),
				new Class<?>[] { ProtocolEngine.class },
				(proxy, method, args) -> {
					if ("onSocketClose".equals(method.getName())) {
						closes.incrementAndGet();
					}
					return defaultValue(method.getReturnType());
				});
		SocketChannel channel = SocketChannel.open();
		setField(connection, "protocolEngine", engine);
		setField(connection, "socketChannel", channel);
		setField(connection, "initialHandshake", true);
		setField(connection, "acceptedTimeNanos", System.nanoTime() - 2_000_000_000L);

		assertTrue(connection.handshakeTimedOut(1));
		assertFalse(channel.isOpen());
		assertEquals(1, closes.get());
	}

	private static void setField(Object target, String name, Object value) throws Exception {
		Class<?> type = target.getClass();
		while (type != null) {
			try {
				Field field = type.getDeclaredField(name);
				field.setAccessible(true);
				field.set(target, value);
				return;
			} catch (NoSuchFieldException e) {
				type = type.getSuperclass();
			}
		}
		throw new NoSuchFieldException(name);
	}

	private static Object defaultValue(Class<?> type) {
		if (!type.isPrimitive() || type == void.class) {
			return null;
		}
		if (type == boolean.class) return false;
		if (type == char.class) return '\0';
		return 0;
	}
}
