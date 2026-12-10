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

import java.io.IOException;
import java.util.Date;

import com.sshtools.common.files.UploadQuota;
import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.common.policy.FileSystemPolicy;
import com.sshtools.common.sftp.AbstractFileSystem;
import com.sshtools.common.sftp.InvalidHandleException;
import com.sshtools.common.sftp.SftpLimits;
import com.sshtools.common.sftp.SftpStatusEventException;
import com.sshtools.common.sftp.SftpSubsystem;
import com.sshtools.common.util.ByteArrayReader;
import com.sshtools.common.util.UnsignedInteger64;

public class CopyDataSftpExtension extends AbstractSftpExtension {

	public static final String EXTENSION_NAME = "copy-data";

	public CopyDataSftpExtension() {
		super(EXTENSION_NAME, true);
	}

	@Override
	public void processMessage(ByteArrayReader msg, int requestId, SftpSubsystem sftp) {

		try {
			byte[] handle = msg.readBinaryString();
		    UnsignedInteger64 offset = msg.readUINT64();
		    UnsignedInteger64 length = msg.readUINT64();
		    
		    byte[] toHandle = msg.readBinaryString();
		    UnsignedInteger64 toOffset = msg.readUINT64();

			long copyLength = length.longValue();
			if (copyLength < 0 || copyLength > SftpLimits.MAX_EXTENSION_WORK_BYTES) {
				throw new IOException("copy-data length exceeds the configured extension work limit");
			}
		    
			AbstractFileSystem fs = sftp.getFileSystem();
			long planned = fs.copyDataLength(handle, offset, length, toHandle, toOffset);
			String sourcePath = fs.getPathForHandle(handle);
			String destinationPath = fs.getPathForHandle(toHandle);
			Date started = new Date();
			sftp.authorizeSftpRead(sourcePath, handle, planned);
			sftp.authorizeSftpWrite(destinationPath, toHandle, planned);
			FileSystemPolicy policy = sftp.getContext().getPolicy(FileSystemPolicy.class);
			boolean quotaReserved = false;
			boolean copied = false;
			long actual = 0;
			try {
				if (policy.hasUploadQuota()) {
					if (!UploadQuota.reserve(sftp.getConnection(), policy.getConnectionUploadQuota(), planned)) {
						throw new IOException("User upload quota exceeded");
					}
					quotaReserved = true;
				}
				actual = fs.copyData(handle, offset, new UnsignedInteger64(planned), toHandle, toOffset);
				copied = true;
				if (quotaReserved && planned > actual) {
					UploadQuota.rollback(sftp.getConnection(), planned - actual);
					quotaReserved = false;
				}
				sftp.accountSftpTransfer(sourcePath, handle, actual, false, started, null);
				sftp.accountSftpTransfer(destinationPath, toHandle, actual, true, started, null);
			} catch (IOException | PermissionDeniedException | InvalidHandleException | RuntimeException ex) {
				if (quotaReserved && !copied) {
					UploadQuota.rollback(sftp.getConnection(), planned);
				}
				throw ex;
			}
			
			sftp.sendStatusMessage(requestId, SftpSubsystem.STATUS_FX_OK, "The copy-data operation completed.");
			
		} catch(IOException e) {
			sftp.sendStatusMessage(requestId, SftpSubsystem.STATUS_FX_FAILURE, e.getMessage());
		} catch (PermissionDeniedException e) {
			sftp.sendStatusMessage(requestId, SftpSubsystem.STATUS_FX_PERMISSION_DENIED, e.getMessage());
		} catch (InvalidHandleException e) {
			sftp.sendStatusMessage(requestId, SftpSubsystem.STATUS_FX_NO_SUCH_FILE, e.getMessage());
		} catch (SftpStatusEventException e) {
			sftp.sendStatusMessage(requestId, e.getStatus(), e.getMessage());
		} catch (RuntimeException e) {
			sftp.sendStatusMessage(requestId, SftpSubsystem.STATUS_FX_FAILURE, e.getMessage());
		}
	}

	@Override
	public boolean supportsExtendedMessage(int messageId) {
		return false;
	}

	@Override
	public void processExtendedMessage(ByteArrayReader msg, SftpSubsystem sftp) {
		

	}

}
