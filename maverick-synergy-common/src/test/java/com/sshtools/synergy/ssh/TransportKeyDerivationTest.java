package com.sshtools.synergy.ssh;

/*-
 * #%L
 * Common API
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

/*-
 * #%L
 * Common API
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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Lesser Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this program. If not, see
 * <http://www.gnu.org/licenses/lgpl-3.0.html>.
 * #L%
 */

import static org.junit.Assert.assertArrayEquals;

import java.security.MessageDigest;

import org.junit.Test;

import com.sshtools.common.ssh.components.jce.SHA1Digest;
import com.sshtools.common.util.ByteArrayWriter;

public class TransportKeyDerivationTest {

    @Test
    public void hashesAllPreviousBlocksForExtendedKeys() throws Exception {
        byte[] secret = new byte[] { 1, 2, 3, 4 };
        byte[] exchangeHash = new byte[20];
        byte[] sessionId = new byte[20];
        for (int i = 0; i < exchangeHash.length; i++) {
            exchangeHash[i] = (byte) (i + 10);
            sessionId[i] = (byte) (i + 40);
        }

        byte[] expected = deriveRfc4253Key(
                secret, exchangeHash, 'F', sessionId, 64);
        byte[] actual = TransportProtocol.deriveSshKey(
                new SHA1Digest(), secret, exchangeHash, 'F', sessionId, 64);

        assertArrayEquals(expected, actual);
    }

    private static byte[] deriveRfc4253Key(byte[] secret, byte[] exchangeHash,
            char id, byte[] sessionId, int requiredLength) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-1");
        byte[] key = null;

        while (key == null || key.length < requiredLength) {
            digest.reset();
            digest.update(ByteArrayWriter.encodeInt(secret.length));
            digest.update(secret);
            digest.update(exchangeHash);
            if (key == null) {
                digest.update((byte) id);
                digest.update(sessionId);
            } else {
                digest.update(key);
            }
            byte[] block = digest.digest();
            if (key == null) {
                key = block;
            } else {
                byte[] combined = new byte[key.length + block.length];
                System.arraycopy(key, 0, combined, 0, key.length);
                System.arraycopy(block, 0, combined, key.length, block.length);
                key = combined;
            }
        }
        return key;
    }
}
