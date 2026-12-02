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

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

import org.junit.Test;

import com.sshtools.common.ssh.SshException;
import com.sshtools.common.nio.WriteOperationRequest;
import com.sshtools.common.util.UnsignedInteger32;

public class ChannelInputStreamCloseTest {

    @Test
    public void drainsBufferedInputAfterChannelClose() throws Exception {
        TestChannel channel = new TestChannel();
        channel.cache.put(ByteBuffer.wrap(new byte[] { 1, 2, 3 }));
        channel.state = ChannelNG.CHANNEL_CLOSED;
        channel.disposeCache(channel.cache);

        InputStream in = channel.getInputStream();
        assertEquals(3, in.available());
        assertEquals(1, in.read());
        assertEquals(2, in.available());
        assertEquals(2, in.read());
        assertEquals(3, in.read());
        assertEquals(-1, in.read());
    }

    private static final class TestChannel extends ChannelNG<SshContext> {

        private TestChannel() {
            super("test", 32_768, new UnsignedInteger32(32_768),
                    new UnsignedInteger32(32_768), new UnsignedInteger32(1),
                    null, false);
        }

        @Override protected void onChannelFree() { }
        @Override protected byte[] createChannel() throws IOException { return null; }
        @Override protected byte[] openChannel(byte[] data) throws WriteOperationRequest { return null; }
        @Override public void sendWindowAdjust(UnsignedInteger32 count) { }
        @Override protected void onChannelOpenConfirmation() { }
        @Override protected void onChannelClosed() { }
        @Override protected void onChannelOpen() { }
        @Override protected void onChannelClosing() { }
        @Override protected void onChannelRequest(String type, boolean wantreply, byte[] requestdata) { }
        @Override protected void onRemoteEOF() { }
        @Override protected void onLocalEOF() { }
    }
}
