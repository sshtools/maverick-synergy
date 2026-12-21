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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.sshtools.common.nio.WriteOperationRequest;
import com.sshtools.common.ssh.ChannelOpenException;
import com.sshtools.common.util.UnsignedInteger32;

class ChannelCloseStateTest {

	@Test
	void acceptsRemoteCloseWhileChannelIsOpen() {
		TestChannel channel = new TestChannel(ChannelNG.CHANNEL_OPEN, false);

		assertTrue(channel.markCloseReceived());
		assertTrue(channel.receivedClose.get());
	}

	@Test
	void acceptsRemoteCloseAfterRemoteInitiatedLocalClose() {
		TestChannel channel = new TestChannel(ChannelNG.CHANNEL_OPEN, false);

		assertTrue(channel.markCloseReceived());
		channel.state = ChannelNG.CHANNEL_CLOSED;
		channel.sentClose.set(true);

		assertTrue(channel.receivedClose.get());
		assertTrue(channel.sentClose.get());
	}

	@Test
	void acceptsRemoteCloseAfterLocalCloseWasAlreadySent() {
		TestChannel channel = new TestChannel(ChannelNG.CHANNEL_OPEN, true);

		assertTrue(channel.markCloseReceived());
		assertTrue(channel.isOpen(),
				"Sending close must not prevent crossed inbound data from being received");
		assertTrue(channel.receivedClose.get());
	}

	@Test
	void acceptsRemoteCloseWhileChannelOpenIsStillInProgress() {
		TestChannel channel = new TestChannel(ChannelNG.CHANNEL_UNINITIALIZED, false);

		assertTrue(channel.markCloseReceived());
	}

	@Test
	void rejectsSecondRemoteClose() {
		TestChannel channel = new TestChannel(ChannelNG.CHANNEL_OPEN, false);

		assertTrue(channel.markCloseReceived());
		assertFalse(channel.markCloseReceived());
	}

	@Test
	void localAndRemoteCloseCanBeRecordedConcurrently() throws Exception {
		TestChannel channel = new TestChannel(ChannelNG.CHANNEL_OPEN, false);
		CountDownLatch start = new CountDownLatch(1);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<Boolean> remoteClose = executor.submit(() -> {
				start.await();
				return channel.markCloseReceived();
			});
			Future<?> localClose = executor.submit(() -> {
				start.await();
				synchronized (channel) {
					channel.sentClose.set(true);
				}
				return null;
			});

			start.countDown();
			assertTrue(remoteClose.get());
			localClose.get();
			assertTrue(channel.receivedClose.get());
			assertTrue(channel.sentClose.get());
			assertTrue(channel.isOpen());
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void concurrentRemoteCloseMessagesAreAcceptedExactlyOnce() throws Exception {
		TestChannel channel = new TestChannel(ChannelNG.CHANNEL_CLOSED, true);
		CountDownLatch start = new CountDownLatch(1);
		AtomicInteger accepted = new AtomicInteger();

		ExecutorService executor = Executors.newFixedThreadPool(8);
		try {
			Future<?>[] closes = new Future<?>[32];
			for (int i = 0; i < closes.length; i++) {
				closes[i] = executor.submit(() -> {
					start.await();
					if (channel.markCloseReceived()) {
						accepted.incrementAndGet();
					}
					return null;
				});
			}

			start.countDown();
			for (Future<?> close : closes) {
				close.get();
			}

			assertEquals(1, accepted.get());
		} finally {
			executor.shutdownNow();
		}
	}

	private static class TestChannel extends ChannelNG<SshContext> {

		TestChannel(int state, boolean sentClose) {
			super("test", 32768, new UnsignedInteger32(32768), new UnsignedInteger32(32768),
					new UnsignedInteger32(1), null, true);
			this.state = state;
			this.sentClose.set(sentClose);
		}

		@Override
		protected void onChannelFree() {
		}

		@Override
		protected byte[] createChannel() throws IOException {
			return null;
		}

		@Override
		protected byte[] openChannel(byte[] requestdata) throws WriteOperationRequest, ChannelOpenException {
			return null;
		}

		@Override
		protected void onChannelOpenConfirmation() {
		}

		@Override
		protected void onChannelClosed() {
		}

		@Override
		protected void onChannelOpen() {
		}

		@Override
		protected void onChannelClosing() {
		}

		@Override
		protected void onChannelRequest(String type, boolean wantreply, byte[] requestdata) {
		}

		@Override
		protected void onRemoteEOF() {
		}

		@Override
		protected void onLocalEOF() {
		}
	}
}
