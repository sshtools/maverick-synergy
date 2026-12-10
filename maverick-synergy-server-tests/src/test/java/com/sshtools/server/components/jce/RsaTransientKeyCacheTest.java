package com.sshtools.server.components.jce;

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
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.sshtools.common.ssh.components.SshKeyPair;

class RsaTransientKeyCacheTest {

	@Test
	void concurrentHandshakesReuseOnePregeneratedKey() throws Exception {
		AtomicInteger generated = new AtomicInteger();
		RsaTransientKeyCache cache = new RsaTransientKeyCache(1024, Duration.ofMinutes(30),
				bits -> {
					generated.incrementAndGet();
					return new SshKeyPair();
				});
		cache.preGenerate();
		ExecutorService executor = Executors.newFixedThreadPool(8);
		try {
			List<Callable<SshKeyPair>> tasks = new ArrayList<>();
			for (int i = 0; i < 32; i++) {
				tasks.add(cache::acquire);
			}
			SshKeyPair expected = cache.acquire();
			for (var result : executor.invokeAll(tasks)) {
				assertSame(expected, result.get());
			}
			assertEquals(1, generated.get());
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void expiredKeysRotate() throws Exception {
		AtomicInteger generated = new AtomicInteger();
		RsaTransientKeyCache cache = new RsaTransientKeyCache(1024, Duration.ofNanos(1),
				bits -> {
					generated.incrementAndGet();
					return new SshKeyPair();
				});
		SshKeyPair first = cache.acquire();
		Thread.sleep(2);
		SshKeyPair second = cache.acquire();

		assertNotSame(first, second);
		assertEquals(2, generated.get());
	}
}
