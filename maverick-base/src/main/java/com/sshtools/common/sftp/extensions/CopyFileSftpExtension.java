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
import java.nio.file.FileAlreadyExistsException;
import java.util.Date;

import com.sshtools.common.files.UploadQuota;
import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.common.policy.FileSystemPolicy;
import com.sshtools.common.sftp.AbstractFileSystem;
import com.sshtools.common.sftp.SftpStatusEventException;
import com.sshtools.common.sftp.SftpSubsystem;
import com.sshtools.common.util.ByteArrayReader;

public class CopyFileSftpExtension extends AbstractSftpExtension {

	public static final String EXTENSION_NAME = "copy-file";

	public CopyFileSftpExtension() {
		super(EXTENSION_NAME, true);
	}

	@Override
	public void processMessage(ByteArrayReader msg, int requestId, SftpSubsystem sftp) {

		try {
			String source = msg.readString();
			String destination = msg.readString();
			boolean overwrite = msg.readBoolean();
			
			AbstractFileSystem fs = sftp.getFileSystem();
			long planned = fs.copyFileLength(source, destination);
			Date started = new Date();
			sftp.authorizeSftpRead(source, null, planned);
			sftp.authorizeSftpWrite(destination, null, planned);
			FileSystemPolicy policy = sftp.getContext().getPolicy(FileSystemPolicy.class);
			boolean quotaReserved = false;
			boolean copied = false;
			try {
				if (policy.hasUploadQuota()) {
					if (!UploadQuota.reserve(sftp.getConnection(), policy.getConnectionUploadQuota(), planned)) {
						throw new IOException("User upload quota exceeded");
					}
					quotaReserved = true;
				}
				long actual = fs.copyFile(source, destination, overwrite, planned);
				copied = true;
				if (quotaReserved && planned > actual) {
					UploadQuota.rollback(sftp.getConnection(), planned - actual);
					quotaReserved = false;
				}
				sftp.accountSftpTransfer(source, null, actual, false, started, null);
				sftp.accountSftpTransfer(destination, null, actual, true, started, null);
			} catch (IOException | PermissionDeniedException | RuntimeException ex) {
				if (quotaReserved && !copied) {
					UploadQuota.rollback(sftp.getConnection(), planned);
				}
				throw ex;
			}
			
			sftp.sendStatusMessage(requestId, SftpSubsystem.STATUS_FX_OK, "The copy-file operation completed.");
			
		} catch(FileAlreadyExistsException e) {
			sftp.sendStatusMessage(requestId, SftpSubsystem.SSH_FX_FILE_ALREADY_EXISTS, e.getMessage());
		} catch(IOException e) {
			sftp.sendStatusMessage(requestId, SftpSubsystem.STATUS_FX_FAILURE, e.getMessage());
		} catch (PermissionDeniedException e) {
			sftp.sendStatusMessage(requestId, SftpSubsystem.STATUS_FX_PERMISSION_DENIED, e.getMessage());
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
