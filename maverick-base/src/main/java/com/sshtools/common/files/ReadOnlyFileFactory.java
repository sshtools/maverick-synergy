package com.sshtools.common.files;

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
import java.io.OutputStream;
import java.util.List;
import java.util.stream.Collectors;

import com.sshtools.common.events.Event;
import com.sshtools.common.files.ReadOnlyFileFactory.ReadOnlyAbstractFile;
import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.common.sftp.MultipartTransfer;
import com.sshtools.common.sftp.SftpFileAttributes;

public class ReadOnlyFileFactory implements AbstractFileFactory<ReadOnlyAbstractFile> {

	AbstractFileFactory<?> fileFactory;

	private static PermissionDeniedException readOnly() {
		return new PermissionDeniedException("The file system is read-only");
	}
	
	public ReadOnlyFileFactory(AbstractFileFactory<?> fileFactory) {
		this.fileFactory = fileFactory;
	}
	
	@Override
	public ReadOnlyAbstractFile getFile(String path) throws PermissionDeniedException, IOException {
		return new ReadOnlyAbstractFile(fileFactory.getFile(path));
	}

	@Override
	public Event populateEvent(Event evt) {
		return evt;
	}

	@Override
	public ReadOnlyAbstractFile getDefaultPath() throws PermissionDeniedException, IOException {
		return new ReadOnlyAbstractFile(fileFactory.getDefaultPath());
	}
	
	public class ReadOnlyAbstractFile extends AbstractFileAdapter {

		@Override
		public boolean isWritable() throws IOException {
			return false;
		}

		public ReadOnlyAbstractFile(AbstractFile file) {
			super(file);
		}

		private ReadOnlyAbstractFile wrap(AbstractFile target) {
			return target == null ? null : new ReadOnlyAbstractFile(target);
		}

		@Override
		public AbstractFileFactory<? extends AbstractFile> getFileFactory() {
			return ReadOnlyFileFactory.this;
		}

		@Override
		public ReadOnlyAbstractFile getParentFile() throws IOException, PermissionDeniedException {
			return wrap(super.getParentFile());
		}

		@Override
		public List<AbstractFile> getChildren() throws IOException, PermissionDeniedException {
			return super.getChildren().stream().map(this::wrap).collect(Collectors.toUnmodifiableList());
		}

		@Override
		public List<AbstractFile> getChildren(int maximumEntries) throws IOException, PermissionDeniedException {
			return file.getChildren(maximumEntries).stream().map(this::wrap).collect(Collectors.toUnmodifiableList());
		}

		@Override
		public ReadOnlyAbstractFile resolveFile(String child) throws IOException, PermissionDeniedException {
			return wrap(super.resolveFile(child));
		}

		@Override
		public boolean createFolder() throws IOException, PermissionDeniedException {
			throw readOnly();
		}

		@Override
		public boolean createNewFile() throws IOException, PermissionDeniedException {
			throw readOnly();
		}

		@Override
		public void truncate() throws IOException, PermissionDeniedException {
			throw readOnly();
		}

		@Override
		public OutputStream getOutputStream() throws IOException, PermissionDeniedException {
			throw readOnly();
		}

		@Override
		public OutputStream getOutputStream(boolean append) throws IOException, PermissionDeniedException {
			throw readOnly();
		}

		@Override
		public AbstractFileRandomAccess openFile(boolean writeAccess) throws IOException, PermissionDeniedException {
			if (writeAccess) {
				throw readOnly();
			}
			return super.openFile(false);
		}

		@Override
		public void setAttributes(SftpFileAttributes attrs) throws IOException {
			throw new IOException(readOnly().getMessage(), readOnly());
		}

		@Override
		public void copyFrom(AbstractFile src) throws IOException, PermissionDeniedException {
			throw readOnly();
		}

		@Override
		public void moveTo(AbstractFile target) throws IOException, PermissionDeniedException {
			throw readOnly();
		}

		@Override
		public boolean delete(boolean recursive) throws IOException, PermissionDeniedException {
			throw readOnly();
		}

		@Override
		public void symlinkFrom(String target) throws IOException, PermissionDeniedException {
			throw readOnly();
		}

		@Override
		public void linkFrom(String target) throws IOException, PermissionDeniedException {
			throw readOnly();
		}

		@Override
		public MultipartTransfer startMultipartUpload(AbstractFile targetFile) throws IOException, PermissionDeniedException {
			throw readOnly();
		}
	}
}
