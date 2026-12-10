package com.sshtools.common.sftp.extensions;

/*-
 * #%L
 * Base API
 * %%
 * Copyright (C) 2002 - 2024 JADAPTIVE Limited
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Objects;

import com.sshtools.common.logger.Log;
import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.common.sftp.SftpSubsystem;
import com.sshtools.common.sftp.SftpLimits;
import com.sshtools.common.sftp.SftpStatusEventException;
import com.sshtools.common.ssh.Packet;
import com.sshtools.common.util.ByteArrayReader;

public abstract class FileHashingExtension extends AbstractDigestExtension {

	
	public FileHashingExtension(String name) {
		super(name);
	}

	@Override
	public void processMessage(ByteArrayReader msg, int requestId, SftpSubsystem sftp) {
		byte[] handle = null;
		try {
			handle = getFileHandle(msg, sftp);
			String algorithms = msg.readString();
			long startOffset = msg.readUINT64().longValue();
			long length = msg.readUINT64().longValue();
			int blockSize = (int) msg.readInt();

			String selectedAlgorithm = selectAlgorithm(algorithms);
			if (selectedAlgorithm == null) {
				throw new IOException("No supported digest algorithm was requested");
			}
			if (startOffset < 0 || length < 0 || startOffset > Long.MAX_VALUE - length) {
				throw new IOException("Hash range is outside the supported range");
			}
			if (length > SftpLimits.MAX_EXTENSION_WORK_BYTES) {
				throw new IOException("Hash range exceeds the configured extension work limit");
			}
			long effectiveLength = resolveLength(handle, startOffset, length, sftp);
			if (effectiveLength > SftpLimits.MAX_EXTENSION_WORK_BYTES) {
				throw new IOException("Hash range exceeds the configured extension work limit");
			}
			Date started = new Date();
			String path = sftp.getFileSystem().getPathForHandle(handle);
			sftp.authorizeSftpRead(path, handle, effectiveLength);

			if (blockSize < 0) {
				throw new IOException("Hash block size is outside the supported range");
			} else if (blockSize <= 1) {
				byte[] hashValue = doHash(selectedAlgorithm, handle, startOffset, effectiveLength, sftp);
				sftp.accountSftpTransfer(path, handle, effectiveLength, false, started, null);
				sendReply(requestId, selectedAlgorithm, Arrays.asList(hashValue), sftp);
			} else {
				if (blockSize < SftpLimits.MIN_HASH_BLOCK_SIZE
						|| blockSize > SftpLimits.MAX_HASH_BLOCK_SIZE) {
					throw new IOException("Hash block size is outside the supported range");
				}
				long blockCount = (effectiveLength + blockSize - 1L) / blockSize;
				if (blockCount > SftpLimits.MAX_HASH_BLOCKS) {
					throw new IOException("Hash block count exceeds the supported response limit");
				}
				List<byte[]> hashes = new ArrayList<>();
				long remaining = effectiveLength;
				while (remaining > 0) {
					long current = Math.min(blockSize, remaining);
					hashes.add(doHash(selectedAlgorithm, handle, startOffset, current, sftp));
					startOffset += current;
					remaining -= current;
				}
				sftp.accountSftpTransfer(path, handle, effectiveLength, false, started, null);
				sendReply(requestId, selectedAlgorithm, hashes, sftp);
			}
		} catch (SftpStatusEventException e) {
			sftp.sendStatusMessage(requestId, e.getStatus(), e.getMessage());
		} catch (Exception e) {
			Log.error("Failed to process EXT_MD5_HASH_HANDLE", e);
			sftp.sendStatusMessage(requestId, SftpSubsystem.STATUS_FX_FAILURE, "Hash operation failed");
		} finally {
			if (handle != null && ownsFileHandle()) {
				try {
					sftp.getFileSystem().closeFile(handle);
				} catch (Exception e) {
					Log.error("Failed to close filename hash handle", e);
				} finally {
					sftp.getFileSystem().freeHandle(handle);
				}
			}
		}
	}

	private long resolveLength(byte[] handle, long startOffset, long length, SftpSubsystem sftp)
			throws Exception {
		long fileSize = sftp.getFileSystem().getFileForHandle(handle).length();
		if (startOffset > fileSize) {
			throw new EOFException("Hash offset is beyond end of file");
		}
		return length == 0 ? fileSize - startOffset : Math.min(length, fileSize - startOffset);
	}

	protected boolean ownsFileHandle() {
		return false;
	}
	
	protected abstract byte[] getFileHandle(ByteArrayReader msg, SftpSubsystem sftp) throws IOException, PermissionDeniedException;

	protected void sendReply(int requestId, String algorithm, List<byte[]> hashValue, SftpSubsystem sftp) throws IOException {
		
        Packet reply = new Packet();
	       
        try {
        	reply.write(SftpSubsystem.SSH_FXP_EXTENDED_REPLY);
        	reply.writeInt(requestId);
        	reply.writeString(algorithm);
        	for(byte[] hash : hashValue) {
        		reply.write(hash);
        	}
       
        	sftp.sendMessage(reply);
        
        } finally {
        	reply.close();
        }
		
	}

	private String selectAlgorithm(String algorithms) {
		String[] tmp = algorithms.split(",");
		for(String alg : tmp) {
			String result = ALGOS.get(alg);
			if(Objects.nonNull(result)) {
				return alg;
			}
		}
		return null;
	}
}
