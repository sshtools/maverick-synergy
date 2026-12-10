package com.sshtools.server.components.jce;

/*-
 * #%L
 * Server API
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

import java.time.Duration;
import java.util.Objects;

import com.sshtools.common.ssh.SshException;
import com.sshtools.common.ssh.components.SshKeyPair;
import com.sshtools.common.ssh.components.jce.JCEComponentManager;

/**
 * Thread-safe, bounded-lifetime cache for RFC 4432 transient RSA keys.
 *
 * <p>A key is generated during component validation and reused by subsequent
 * handshakes until rotation is due. Handshakes that already acquired a key keep
 * a stable reference while a later handshake rotates the cache.</p>
 */
final class RsaTransientKeyCache {

	static final Duration DEFAULT_ROTATION_INTERVAL = Duration.ofMinutes(30);

	private final int bitLength;
	private final long rotationIntervalNanos;
	private final KeyGenerator generator;
	private volatile CachedKey cached;

	RsaTransientKeyCache(int bitLength) {
		this(bitLength, DEFAULT_ROTATION_INTERVAL, bits ->
				JCEComponentManager.getInstance().generateRsaKeyPair(bits, 2));
	}

	RsaTransientKeyCache(int bitLength, Duration rotationInterval, KeyGenerator generator) {
		if (bitLength < 1024) {
			throw new IllegalArgumentException("RSA key size must be at least 1024 bits");
		}
		this.bitLength = bitLength;
		rotationIntervalNanos = Objects.requireNonNull(rotationInterval).toNanos();
		if (rotationIntervalNanos <= 0) {
			throw new IllegalArgumentException("RSA key rotation interval must be positive");
		}
		this.generator = Objects.requireNonNull(generator);
	}

	SshKeyPair acquire() throws SshException {
		long now = System.nanoTime();
		CachedKey current = cached;
		if (current != null && now - current.generatedAtNanos < rotationIntervalNanos) {
			return current.key;
		}

		synchronized (this) {
			current = cached;
			now = System.nanoTime();
			if (current == null || now - current.generatedAtNanos >= rotationIntervalNanos) {
				current = new CachedKey(generator.generate(bitLength), now);
				cached = current;
			}
		}
		return current.key;
	}

	void preGenerate() throws SshException {
		acquire();
	}

	@FunctionalInterface
	interface KeyGenerator {
		SshKeyPair generate(int bitLength) throws SshException;
	}

	private static final class CachedKey {
		private final SshKeyPair key;
		private final long generatedAtNanos;

		private CachedKey(SshKeyPair key, long generatedAtNanos) {
			this.key = Objects.requireNonNull(key);
			this.generatedAtNanos = generatedAtNanos;
		}
	}
}
