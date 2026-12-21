package com.sshtools.common.util;

/*-
 * #%L
 * Utils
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

import java.io.EOFException;
import java.io.IOException;
import java.nio.BufferOverflowException;
import java.nio.ByteBuffer;
import java.util.Objects;

public class CachingDataWindow {

	protected ByteBuffer cache;
	protected boolean blocking;
	protected boolean open = true;
	protected long timeout = 30000;

	public CachingDataWindow(long size, boolean blocking) {
		this.blocking = blocking;
		cache = ByteBuffer.allocate(Math.toIntExact(size));
		cache.flip();
	}

	public synchronized void enableBlocking() {
		blocking = true;
	}

	public synchronized void disableBlocking() {
		blocking = false;
	}

	public synchronized boolean hasRemaining() {
		return Objects.nonNull(cache) && cache.hasRemaining();
	}

	public synchronized void close() {
		if(open) {
			open = false;
			if(!cache.hasRemaining()) {
				cache = null;
			}
			notifyAll();
		}
	}

	public void put(ByteBuffer data) throws IOException {
		long start = System.currentTimeMillis();
		while(data.hasRemaining()) {
			synchronized(this) {
				verifyWritable();
				cache.compact();
				int count = Math.min(cache.remaining(), data.remaining());
				if(count > 0) {
					int limit = data.limit();
					cache.put((ByteBuffer) data.limit(data.position() + count));
					data.limit(limit);
					cache.flip();
					notifyAll();
				}

				if(!data.hasRemaining()) {
					break;
				}
				if(!blocking) {
					throw new BufferOverflowException();
				}
				try {
					wait(1000);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException("Interrupted during cache put wait", e);
				}
				if(System.currentTimeMillis() - start > timeout) {
					throw new IOException(String.format(
							"Timeout trying to put %d bytes into cache", data.remaining()));
				}
			}
		}
	}

	public synchronized int get(byte[] data, int offset, int length) throws IOException {
		waitForData();
		int count = copyTo(ByteBuffer.wrap(data, offset, length));
		consumed(count);
		notifyAll();
		return count;
	}

	public synchronized int get(ByteBuffer data) throws IOException {
		waitForData();
		int count = copyTo(data);
		consumed(count);
		notifyAll();
		return count;
	}

	protected void consumed(int count) throws IOException {
	}

	private int copyTo(ByteBuffer destination) throws EOFException {
		verifyReadable();
		int count = Math.min(destination.remaining(), cache.remaining());
		int limit = cache.limit();
		cache.limit(cache.position() + count);
		destination.put(cache);
		cache.limit(limit);
		return count;
	}

	private void verifyWritable() throws EOFException {
		if(!open) {
			throw new EOFException();
		}
	}

	private void verifyReadable() throws EOFException {
		if(!isOpen()) {
			throw new EOFException();
		}
	}

	private void waitForData() throws EOFException {
		verifyReadable();
		if(blocking) {
			while(open && !cache.hasRemaining()) {
				try {
					wait(1000);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException("Interrupted during cache get wait", e);
				}
			}
		}
		verifyReadable();
	}

	public synchronized int remaining() {
		return Objects.isNull(cache) ? 0 : cache.remaining();
	}

	public synchronized boolean isOpen() {
		return open || (Objects.nonNull(cache) && cache.hasRemaining());
	}

	public synchronized void waitFor(long timeout) throws InterruptedException {
		wait(timeout);
	}
}
