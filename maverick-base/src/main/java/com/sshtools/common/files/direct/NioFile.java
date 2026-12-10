package com.sshtools.common.files.direct;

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

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import com.sshtools.common.events.Event;
import com.sshtools.common.events.EventCodes;
import com.sshtools.common.files.AbstractFile;
import com.sshtools.common.files.AbstractFileFactory;
import com.sshtools.common.files.AbstractFileRandomAccess;
import com.sshtools.common.files.FileCopyGuard;
import com.sshtools.common.files.FileVolume;
import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.common.sftp.AbstractFileSystem;
import com.sshtools.common.sftp.OpenFile;
import com.sshtools.common.sftp.PosixPermissions;
import com.sshtools.common.sftp.PosixPermissions.PosixPermissionsBuilder;
import com.sshtools.common.sftp.SftpFileAttributes;
import com.sshtools.common.sftp.SftpFileAttributes.SftpFileAttributesBuilder;
import com.sshtools.common.util.IOUtils;
import com.sshtools.common.util.UnsignedInteger32;
import com.sshtools.common.util.UnsignedInteger64;

public final class NioFile implements AbstractFile {

	public static final int SSH_FXE_STATVFS_ST_RDONLY = 0x1; /* read-only */
	public static final int SSH_FXE_STATVFS_ST_NOSUID = 0x2; /* no setuid */
	private static final int MAX_SYMLINK_DEPTH = 32;

	private Path path;
	private Path home;
	private final NioFileFactory fileFactory;
	private boolean sandbox;

	NioFile(Path path, NioFileFactory fileFactory, Path home, boolean sandbox)
			throws IOException, PermissionDeniedException {
		
		this.path = path.toAbsolutePath().normalize();
		this.home = home.toAbsolutePath().normalize();
		this.fileFactory = fileFactory;
		this.sandbox = sandbox;

		checkSandbox();

		if (Files.exists(this.path)) {
			getAttributes();
		}
	}

	NioFile(String path, NioFileFactory fileFactory, Path home, boolean sandbox)
			throws IOException, PermissionDeniedException {
		this(home.resolve(path), fileFactory, home, sandbox);
	}

	private Path getCanonicalHome() throws PermissionDeniedException {
		try {
			return Files.exists(home) ? home.toRealPath() : home.toAbsolutePath().normalize();
		} catch (IOException ioe) {
			throw new PermissionDeniedException(
					MessageFormat.format("Sandbox root path {0} could not be canonicalized: {1}", home, ioe.getMessage()));
		}
	}

	private Path toCanonicalDestination(Path target) throws IOException {
		return toCanonicalDestination(target, 0);
	}

	private Path toCanonicalDestination(Path target, int depth) throws IOException {
		if (depth > MAX_SYMLINK_DEPTH) {
			throw new FileSystemException(target.toString(), null, "Too many levels of symbolic links");
		}

		Path absolute = target.toAbsolutePath().normalize();

		if (Files.isSymbolicLink(absolute)) {
			try {
				return absolute.toRealPath();
			} catch (NoSuchFileException nsfe) {
				Path linkTarget = Files.readSymbolicLink(absolute);
				Path parent = absolute.getParent();
				Path resolvedTarget = (linkTarget.isAbsolute() ? linkTarget : (parent == null ? linkTarget : parent.resolve(linkTarget))).normalize();
				return toCanonicalDestination(resolvedTarget, depth + 1);
			}
		}

		if (Files.exists(absolute, LinkOption.NOFOLLOW_LINKS)) {
			return absolute.toRealPath();
		}

		Path parent = absolute.getParent();
		if (parent == null) {
			return absolute;
		}

		Path canonicalParent = toCanonicalDestination(parent, depth);
		return canonicalParent.resolve(absolute.getFileName()).normalize();
	}

	void checkSandbox() throws PermissionDeniedException {
		checkSandbox(this.path);
	}

	void checkSandbox(Path target) throws PermissionDeniedException {
		if (!sandbox) {
			return;
		}
		Path realHome = getCanonicalHome();
		Path canonical;
		try {
			canonical = toCanonicalDestination(target);
		} catch (Exception e) {
			throw new PermissionDeniedException(
					MessageFormat.format("You cannot access paths outside of the sandbox path {0}. The path {1} could not be validated: {2}",
							realHome, target, e.getMessage()));
		}

		if (!canonical.startsWith(realHome)) {
			throw new PermissionDeniedException(
					MessageFormat.format("You cannot access paths outside of the sandbox path {0}. The path {1} resolves to {2}.",
							realHome, target, canonical));
		}
	}

	private boolean isRoot() {
		try {
			Path realHome = getCanonicalHome();
			Path canonical = toCanonicalDestination(path);
			return canonical.equals(realHome);
		} catch (Exception e) {
			return path.equals(home);
		}
	}

	@Override
	public boolean existsNoFollowLinks() throws IOException, PermissionDeniedException {
		checkSandbox();
		return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
	}

	@Override
	public void linkFrom(String target) throws IOException, PermissionDeniedException {
		checkSandbox();
		try {
			NioFile targetFile = fileFactory.getFile(target);
			targetFile.checkSandbox();
			Path targetPath = targetFile.path;
			if(target.startsWith("/")) {
				Files.createLink(path, targetPath);				
			}
			else {
				var relativeTo = path.toAbsolutePath().getParent();
				Files.createLink(path, relativeTo.relativize(targetPath));	
			}
		} catch (IOException nfe) {
			throw translateException(nfe);
		}
	}

	@Override
	public void symlinkFrom(String target) throws IOException, PermissionDeniedException {
		checkSandbox();
		try {
			NioFile targetFile = fileFactory.getFile(target);
			targetFile.checkSandbox();
			Path targetPath = targetFile.path;
			if(target.startsWith("/")) {
				Files.createSymbolicLink(path, targetPath);				
			}
			else {
				var relativeTo = path.toAbsolutePath().getParent();
				Files.createSymbolicLink(path, relativeTo.relativize(targetPath));	
			}
		} catch (IOException nfe) {
			throw translateException(nfe);
		}
	}

	@Override
	public String readSymbolicLink() throws IOException, PermissionDeniedException {
		checkSandbox();
		try {
			return Files.readSymbolicLink(path).toString();
		} catch (IOException ioe) {
			throw translateException(ioe);
		}
	}

	@Override
	public String getName() {
		return path.getFileName() == null ? "" : path.getFileName().toString();
	}

	@Override
	public InputStream getInputStream() throws IOException, PermissionDeniedException {
		checkSandbox();
		try {
			return Files.newInputStream(path);
		} catch (IOException ioe) {
			throw translateException(ioe);
		}
	}

	@Override
	public boolean exists() throws IOException, PermissionDeniedException {
		checkSandbox();
		return Files.exists(path);
	}

	@Override
	public List<AbstractFile> getChildren() throws IOException, PermissionDeniedException {
		return getChildren(Integer.MAX_VALUE);
	}

	@Override
	public List<AbstractFile> getChildren(int maximumEntries) throws IOException, PermissionDeniedException {
		checkSandbox();
		try (var stream = Files.newDirectoryStream(path)) {
			var l = new ArrayList<AbstractFile>();
			for (var p : stream) {
				if (l.size() >= maximumEntries) {
					throw new IOException("Directory contains more than " + maximumEntries
							+ " supported entries");
				}
				l.add(new NioFile(p, fileFactory, home, sandbox));
			}
			return Collections.unmodifiableList(l);
		}
	}

	@Override
	public String getAbsolutePath() throws IOException, PermissionDeniedException {
		checkSandbox();
		return path.toAbsolutePath().toString();
	}

	@Override
	public AbstractFile getParentFile() throws IOException, PermissionDeniedException {
		checkSandbox();
		if (isRoot()) {
			return null;
		}
		Path parent = path.getParent();
		if (parent == null) {
			return null;
		}
		if (sandbox) {
			try {
				Path realHome = getCanonicalHome();
				Path canonicalParent = toCanonicalDestination(parent);
				if (!canonicalParent.startsWith(realHome)) {
					return null;
				}
			} catch (Exception e) {
				return null;
			}
		}
		return new NioFile(parent, fileFactory, home, sandbox);
	}

	@Override
	public boolean isDirectory() throws IOException, PermissionDeniedException {
		checkSandbox();
		return Files.isDirectory(path);
	}

	@Override
	public boolean isFile() throws IOException, PermissionDeniedException {
		checkSandbox();
		return Files.isRegularFile(path);
	}

	@Override
	public OutputStream getOutputStream() throws IOException, PermissionDeniedException {
		return getOutputStream(false);
	}

	@Override
	public boolean isHidden() throws IOException, PermissionDeniedException {
		checkSandbox();
		return Files.isHidden(path);
	}

	@Override
	public boolean createFolder() throws PermissionDeniedException, IOException {
		checkSandbox();
		if(!Files.exists(path)) {
			try {
				Files.createDirectories(path);
				return true;
			} catch (IOException ioe) {
			}
		}
		return false;
	}

	@Override
	public boolean isReadable() throws IOException, PermissionDeniedException {
		checkSandbox();
		return (!Files.exists(path) && (path.getParent() == null || Files.isReadable(path.getParent())))
				|| Files.isReadable(path);
	}

	@Override
	public void copyFrom(AbstractFile src) throws IOException, PermissionDeniedException {
		checkSandbox();
		if (src instanceof NioFile) {
			checkSandbox(((NioFile) src).path);
			((NioFile) src).checkSandbox();
		}
		if (src.isDirectory()) {
			AbstractFile.super.copyFrom(src);
			return;
		}
		boolean copyRoot = FileCopyGuard.enter(src, this);
		try {
			if (src instanceof NioFile) {
				Files.copy(((NioFile) src).path, path);
			} else {
				AbstractFile.super.copyFrom(src);
			}
		} catch (IOException ioe) {
			throw translateException(ioe);
		} finally {
			FileCopyGuard.exit(copyRoot);
		}

	}

	@Override
	public void moveTo(AbstractFile target) throws IOException, PermissionDeniedException {
		checkSandbox();
		if (target instanceof NioFile) {
			checkSandbox(((NioFile) target).path);
			((NioFile) target).checkSandbox(this.path);
		}
		try {
			if (target instanceof NioFile) {
				Files.move(path, ((NioFile) target).path);
			} else {
				AbstractFile.super.moveTo(target);
			}
		} catch (IOException ioe) {
			throw translateException(ioe);
		}
	}

	@Override
	public boolean delete(boolean recursive) throws IOException, PermissionDeniedException {
		checkSandbox();
		if (sandbox && isRoot()) {
			throw new PermissionDeniedException("You cannot delete the sandbox root directory.");
		}
		if (recursive)
			return IOUtils.silentRecursiveDelete(path);
		else {
			try {
				Files.delete(path);
				return true;
			} catch (IOException ioe) {
			}
			return false;
		}
	}


	@Override
	public SftpFileAttributes getAttributesNoFollowLinks() throws FileNotFoundException, IOException, PermissionDeniedException {
		checkSandbox();
		if (!existsNoFollowLinks())
			throw new FileNotFoundException();
		return doGetAttributes();
	}

	@Override
	public SftpFileAttributes getAttributes() throws FileNotFoundException, IOException, PermissionDeniedException {
		checkSandbox();
		if (!exists())
			throw new FileNotFoundException();
		return doGetAttributes();

	}

	@Override
	public OpenFile open(UnsignedInteger32 flags, Optional<UnsignedInteger32> accessFlags, byte[] handle) throws IOException, PermissionDeniedException {
		checkSandbox();
	    var flagVal = flags.longValue();
	    var opts = new LinkedHashSet<>();
	    
	    if(accessFlags.isPresent()) {
	    	throw new UnsupportedOperationException();
	    }
	    else {
		    if((flagVal & AbstractFileSystem.OPEN_WRITE) != 0) {
		    	opts.add(StandardOpenOption.WRITE);
		    }
		    if((flagVal & AbstractFileSystem.OPEN_READ) != 0) {
		    	opts.add(StandardOpenOption.READ);
		    }
		    if((flagVal & AbstractFileSystem.OPEN_APPEND) != 0) {
		    	opts.add(StandardOpenOption.APPEND);
		    }
		    if((flagVal & AbstractFileSystem.OPEN_TRUNCATE) != 0) {
		    	opts.add(StandardOpenOption.TRUNCATE_EXISTING);
		    }
		    if((flagVal & AbstractFileSystem.OPEN_EXCLUSIVE) != 0) {
		    	opts.add(StandardOpenOption.CREATE_NEW);
		    }
		    else if((flagVal & AbstractFileSystem.OPEN_CREATE) != 0) {
		    	opts.add(StandardOpenOption.CREATE);
		    }
	    }
	    
	    var textMode = (flagVal & AbstractFileSystem.OPEN_TEXT) != 0; 
		var channel = (FileChannel)Files.newByteChannel(path, opts.toArray(new OpenOption[0])); // TODO options
		return new OpenFile() {
			private int lockFlags = -1;
			
			@Override
			public Optional<UnsignedInteger32> getAccessFlags() {
				return accessFlags;
			}

			@Override
			public void lock(long offset, long length, int lockFlags) throws IOException {
				throw new UnsupportedOperationException();
			}

			@Override
			public void unlock(long offset, long length) throws IOException {
				throw new UnsupportedOperationException();
			}

			@Override
			public int lockFlags() {
				return lockFlags;
			}

			@Override
			public void write(byte[] data, int off, int len) throws IOException, PermissionDeniedException {
				channel.write(ByteBuffer.wrap(data, off, len));
				
			}
			
			@Override
			public void seek(long longValue) throws IOException {
				channel.position(longValue);				
			}
			
			@Override
			public int read(byte[] buf, int start, int numBytesToRead) throws IOException, PermissionDeniedException {
				return channel.read(ByteBuffer.wrap(buf, start, numBytesToRead));
			}
			
			@Override
			public void processEvent(Event evt) {
				evt.addAttribute(EventCodes.ATTRIBUTE_ABSTRACT_FILE, NioFile.this);
				evt.addAttribute(EventCodes.ATTRIBUTE_ABSTRACT_FILE_RANDOM_ACCESS, channel);
			}
			
			@Override
			public boolean isTextMode() {
				return textMode;
			}
			
			@Override
			public byte[] getHandle() {
				return handle;
			}
			
			@Override
			public UnsignedInteger32 getFlags() {
				return flags;
			}
			
			@Override
			public long getFilePointer() throws IOException {
				return channel.position();
			}
			
			@Override
			public AbstractFile getFile() {
				return NioFile.this;
			}
			
			@Override
			public void close() throws IOException {
				channel.close();
			}
		};
	}

	protected SftpFileAttributes doGetAttributes() throws FileNotFoundException, IOException {

		try {

			Path file = path;

			var attr = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			var bldr = SftpFileAttributesBuilder.ofType(getFileType(attr), "UTF-8");

			try {

				bldr.withSize(new UnsignedInteger64(attr.size()));

				try {
					var posix = Files.readAttributes(file, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);

					bldr.withGroup(posix.group().getName());
					bldr.withUsername(posix.owner().getName());
					bldr.withLastAccessTime(posix.lastAccessTime());
					bldr.withLastModifiedTime(posix.lastModifiedTime());
					bldr.withPermissions(posix.permissions());

					// We return now as we have enough information
					return bldr.build();

				} catch (UnsupportedOperationException | IOException e) {
				}

				bldr.withLastAccessTime(attr.lastAccessTime());
				bldr.withLastModifiedTime(attr.lastModifiedTime());
				bldr.withCreateTime(attr.creationTime());

				try {
					var dos = Files.readAttributes(file, DosFileAttributes.class);

					var permsBldr = PosixPermissionsBuilder.create();
					permsBldr.withAllRead();
					if (!dos.isReadOnly()) {
						permsBldr.withAllWrite();
					}
					var filename = path.getFileName();
					if (filename != null && ( filename.toString().endsWith(".exe") || filename.toString().endsWith(".com") || filename.toString().endsWith(".cmd"))) {
						permsBldr.withAllExecute();
					}
					bldr.withPermissions(permsBldr.build());

				} catch (UnsupportedOperationException | IOException e) {
				}

			} catch (UnsupportedOperationException e) {
			}
			return bldr.build();
		} catch (IOException ioe) {
			throw translateException(ioe);
		}
	}

	@Override
	public void refresh() {
	}

	@Override
	public long lastModified() throws IOException, PermissionDeniedException {
		checkSandbox();
		try {
			return Files.getLastModifiedTime(path).toMillis();
		} catch (IOException ioe) {
			throw translateException(ioe);
		}
	}

	@Override
	public long length() throws IOException, PermissionDeniedException {
		checkSandbox();
		try {
			return Files.size(path);
		} catch (IOException ioe) {
			throw translateException(ioe);
		}
	}

	@Override
	public boolean isWritable() throws IOException, PermissionDeniedException {
		checkSandbox();
		return (Files.exists(path) && Files.isWritable(path))
				|| (!Files.exists(path) && (path.getParent() == null || (Files.isWritable(path.getParent()))));
	}

	@Override
	public boolean createNewFile() throws PermissionDeniedException, IOException {
		checkSandbox();
		try {
			Files.createFile(path);
			return true;
		} catch (IOException ioe) {
		}
		return false;
	}

	@Override
	public void truncate() throws PermissionDeniedException, IOException {
		checkSandbox();
		Files.deleteIfExists(path);
		Files.createFile(path);
	}

	@Override
	public void setAttributes(SftpFileAttributes attrs) throws IOException {
		try {
			checkSandbox();
		} catch (PermissionDeniedException pde) {
			throw new AccessDeniedException(path.toString(), null, pde.getMessage());
		}
		try {
			var basicView = Files.getFileAttributeView(path, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
			basicView.setTimes(
					attrs.lastModifiedTimeOr().orElse(null),
					attrs.lastAccessTimeOr().orElse(null),
					attrs.createTimeOr().orElse(null));
			
			if(attrs.hasSize() && attrs.size().longValue() != Files.size(path)) {
				try(var chan = Files.newByteChannel(path, StandardOpenOption.WRITE)) {
					chan.truncate(attrs.size().longValue());
				}
			}

			attrs.usernameOr().ifPresentOrElse(u -> {
				try {
					Files.setOwner(path, path.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(u));
				} catch (UnsupportedOperationException | IllegalArgumentException | IOException e) {
				}
			}, () -> attrs.uidOr().ifPresent(u -> {
				try {
					Files.setOwner(path, path.getFileSystem().getUserPrincipalLookupService()
							.lookupPrincipalByName(String.valueOf(u)));
				} catch (UnsupportedOperationException | IllegalArgumentException | IOException e) {
				}
			}));
			
			attrs.groupOr().ifPresentOrElse(g -> {
				try {
					Files.setAttribute(path, "posix:group", path.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByGroupName(g));
				} catch (UnsupportedOperationException | IllegalArgumentException | IOException e) {
				}
			}, () -> attrs.uidOr().ifPresent(g -> {
				try {
					Files.setAttribute(path, "posix:group", path.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByGroupName(String.valueOf(g)));
				} catch (UnsupportedOperationException | IllegalArgumentException | IOException e) {
				}
			}));
			
			var newPerms = attrs.permissions();
			if (!newPerms.equals(PosixPermissions.EMPTY)) {
				Set<PosixFilePermission> current = null;
				try {
					current = Files.getPosixFilePermissions(path);
				} catch (UnsupportedOperationException uoe) {
				}
				if (current != null) {
					if (!Objects.equals(current, newPerms.asPermissions()))
						Files.setPosixFilePermissions(path, newPerms.asPermissions());
				}
			}
		} catch (IOException ioe) {
			throw translateException(ioe);
		}
	}

	@Override
	public String getCanonicalPath() throws IOException, PermissionDeniedException {
		checkSandbox();
		try {
			return path.toRealPath().toString();
		} catch (IOException ioe) {
			throw translateException(ioe);
		}
	}

	@Override
	public boolean supportsRandomAccess() {
		return true;
	}

	@Override
	public AbstractFileRandomAccess openFile(boolean writeAccess) throws IOException, PermissionDeniedException {
		checkSandbox();
		var channel = createChannel(writeAccess);
		return new AbstractFileRandomAccess() {

			@Override
			public void write(byte[] buf, int off, int len) throws IOException {
				channel.write(ByteBuffer.wrap(buf, off, len));
			}

			@Override
			public void setLength(long length) throws IOException {
				channel.truncate(length);
			}

			@Override
			public void seek(long position) throws IOException {
				channel.position(position);
			}

			@Override
			public int read(byte[] buf, int off, int len) throws IOException {
				return channel.read(ByteBuffer.wrap(buf, off, len));
			}

			@Override
			public long getFilePointer() throws IOException {
				return channel.position();
			}

			@Override
			public void close() throws IOException {
				channel.close();
			}

			@Override
			public int read() throws IOException {
				byte[] tmp = new byte[1];
				int c = read(tmp, 0, 1);
				if(c == 1) {
					return tmp[0] & 0xFF;
				}
				return c;
			}
		};
	}

	private SeekableByteChannel createChannel(boolean writeAccess) throws IOException, PermissionDeniedException {
		checkSandbox();
		try {
			SeekableByteChannel channel = null;
			if (writeAccess)
				channel = Files.newByteChannel(path, StandardOpenOption.WRITE, StandardOpenOption.CREATE);
			else
				channel = Files.newByteChannel(path, StandardOpenOption.READ);
			return channel;
		} catch (IOException ioe) {
			throw translateException(ioe);
		}
	}

	@Override
	public OutputStream getOutputStream(boolean append) throws IOException, PermissionDeniedException {
		checkSandbox();
		try {
			if (append) {
				return Files.newOutputStream(path, StandardOpenOption.APPEND);
			} else {
				return Files.newOutputStream(path);
			}
		} catch (IOException ioe) {
			throw translateException(ioe);
		}
	}

	@Override
	public AbstractFile resolveFile(String child) throws IOException, PermissionDeniedException {
		checkSandbox();
		return new NioFile(path.resolve(child), fileFactory, home, sandbox);
	}

	@Override
	public AbstractFileFactory<NioFile> getFileFactory() {
		return fileFactory;
	}

	@Override
	public int hashCode() {
		return Objects.hash(path);
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj)
			return true;
		if (obj == null)
			return false;
		if (getClass() != obj.getClass())
			return false;
		NioFile other = (NioFile) obj;
		return Objects.equals(path, other.path);
	}

	@Override
	public String toString() {
		return path.toString();
	}

	@Override
	public FileVolume getVolume() throws IOException {
		try {
			checkSandbox();
		} catch (PermissionDeniedException pde) {
			throw new AccessDeniedException(path.toString(), null, pde.getMessage());
		}
		var nativeStore = path.getFileSystem().provider().getFileStore(path);
		return new FileVolume() {
			
			@Override
			public long userFreeInodes() {
				return freeInodes();
			}
			
			@Override
			public long userFreeBlocks() {
				try {
					return nativeStore.getUsableSpace() / blockSize();
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			}
			
			@Override
			public long underlyingBlockSize() {
				return blockSize();
			}
			
			@Override
			public long totalInodes() {
				return 0;
			}
			
			@Override
			public long maxFilenameLength() {
				/* TODO check other os */
				return 255;
			}
			
			@Override
			public long id() {
				if(((NioFileFactory)getFileFactory()).isSandboxed())
					return Integer.toUnsignedLong((((NioFileFactory)getFileFactory()).home().hashCode()));
				else
					return Integer.toUnsignedLong(nativeStore.name().hashCode());
			}
			
			@Override
			public long freeInodes() {
				return 0;
			}
			
			@Override
			public long freeBlocks() {
				try {
					return nativeStore.getUnallocatedSpace() / blockSize();
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			}
			
			@Override
			public long flags() {
				return nativeStore.isReadOnly() ? SSH_FXE_STATVFS_ST_RDONLY : 0;
			}
			
			@Override
			public long blocks() {
				try {
					return nativeStore.getTotalSpace() / blockSize();
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			}
			
			@Override
			public long blockSize() {
				try {
					return nativeStore.getBlockSize();
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			}
		};
	}

	private int getFileType(BasicFileAttributes attr) {
		if (attr.isSymbolicLink())
			return SftpFileAttributes.SSH_FILEXFER_TYPE_SYMLINK;
		if (attr.isOther())
			return SftpFileAttributes.SSH_FILEXFER_TYPE_SPECIAL;
		if (attr.isDirectory())
			return SftpFileAttributes.SSH_FILEXFER_TYPE_DIRECTORY;
		if (attr.isRegularFile())
			return SftpFileAttributes.SSH_FILEXFER_TYPE_REGULAR;

		return SftpFileAttributes.SSH_FILEXFER_TYPE_UNKNOWN;
	}

	private IOException translateException(IOException nfe) throws IOException {
		if (nfe instanceof NoSuchFileException) {
			return new FileNotFoundException(((NoSuchFileException) nfe).getFile());
		} else
			return nfe;
	}

}
