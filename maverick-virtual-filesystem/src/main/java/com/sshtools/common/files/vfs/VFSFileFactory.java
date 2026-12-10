package com.sshtools.common.files.vfs;

/*-
 * #%L
 * Virtual File System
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

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import org.apache.commons.vfs2.FileObject;
import org.apache.commons.vfs2.FileSystemException;
import org.apache.commons.vfs2.FileSystemManager;
import org.apache.commons.vfs2.FileSystemOptions;
import org.apache.commons.vfs2.VFS;

import com.sshtools.common.events.Event;
import com.sshtools.common.files.AbstractFileFactory;
import com.sshtools.common.logger.Log;
import com.sshtools.common.permissions.PermissionDeniedException;

public class VFSFileFactory implements AbstractFileFactory<VFSFile> {
	
	private FileSystemOptions opts;
	private FileObject defaultPath;
	private boolean useURI = true;
	private FileSystemManager manager;

	public VFSFileFactory() throws FileNotFoundException {
		this((FileSystemManager) null);
	}
	
	public VFSFileFactory(String defaultDirectory) throws FileNotFoundException {
		this((FileSystemManager) null, defaultDirectory);
	}

	public VFSFileFactory(FileSystemOptions opts) throws FileNotFoundException {
		this((FileSystemManager) null, opts, null);
	}

	public VFSFileFactory(FileSystemOptions opts, String defaultDirectory) throws FileNotFoundException {
		this((FileSystemManager) null, opts, defaultDirectory);
	}

	public VFSFileFactory(FileSystemManager manager) throws FileNotFoundException {
		this(manager, new FileSystemOptions(), null);
	}

	public VFSFileFactory(FileSystemManager manager, String defaultDirectory) throws FileNotFoundException {
		this(manager, new FileSystemOptions(), defaultDirectory);
	}

	public VFSFileFactory(FileSystemManager manager, FileSystemOptions opts) throws FileNotFoundException {
		this(manager, opts, null);
	}

	public VFSFileFactory(FileSystemManager manager, FileSystemOptions opts, String defaultDirectory)
			throws FileNotFoundException {
		this.opts = opts;
		try {
			if (manager == null) {
				manager = VFS.getManager();
			}
		} catch (FileSystemException fse) {
			throw new FileNotFoundException("Could not obtain VFS manager.");
		}
		this.manager = manager;
		String root = defaultDirectory == null
				? System.getProperty("maverick.vfsDefaultPath", new File(".").getAbsolutePath())
				: defaultDirectory;
		try {
			defaultPath = manager.resolveFile(root, opts);
		} catch (FileSystemException e) {
			if(Log.isDebugEnabled()) {
				Log.debug("Unable to determine default path", e);
			}
			throw new FileNotFoundException(
					"Unable to determine a default path. Pass a AbstractFileHomeFactory instance into this constructor of VFSFileFactory");
		}
	}

	public FileSystemManager getFileSystemManager() {
		return manager;
	}

	public boolean isReturnURIForPath() {
		return useURI;
	}

	public void setReturnURIForPath(boolean useURI) {
		this.useURI = useURI;
	}

	public VFSFile getFile(String parent, String path) throws PermissionDeniedException, IOException {
		String relativeParent = validateRelativePath(parent);
		String relativePath = validateRelativePath(path);
		String combined = relativeParent.isEmpty() ? relativePath
				: relativePath.isEmpty() ? relativeParent : relativeParent + "/" + relativePath;
		return getFile(combined);
	}

	public VFSFile getFile(String path) throws PermissionDeniedException, IOException {
		try {
			String relative = validateRelativePath(path);
			FileObject obj = relative.isEmpty() ? defaultPath : defaultPath.resolveFile(relative);
			checkContained(obj);
			return new VFSFile(obj, this);
		} catch (FileSystemException e) {
			if(Log.isDebugEnabled()) {
				Log.debug("Unable to resolve file " + path, e);
			}
			throw new FileNotFoundException("Path " + path + " was not found");
		}
	}

	FileObject resolveFile(FileObject base, String child)
			throws PermissionDeniedException, IOException {
		checkContained(base);
		String relative = validateRelativePath(child);
		FileObject resolved = relative.isEmpty() ? base : base.resolveFile(relative);
		checkContained(resolved);
		return resolved;
	}

	FileObject getParent(FileObject file) throws PermissionDeniedException, IOException {
		checkContained(file);
		if (canonicalIdentity(file).equals(canonicalIdentity(defaultPath))) {
			return null;
		}
		FileObject parent = file.getParent();
		if (parent == null) {
			return null;
		}
		checkContained(parent);
		return parent;
	}

	private String validateRelativePath(String path) throws PermissionDeniedException {
		if (path == null) {
			throw new PermissionDeniedException("A relative path is required");
		}
		boolean encoded = path.indexOf('%') >= 0;
		String decoded = repeatedlyDecode(path);
		decoded = decoded.replace('\\', '/').trim();
		if (decoded.startsWith("/") || decoded.matches("^[A-Za-z][A-Za-z0-9+.-]*:.*")
				|| decoded.matches("^[A-Za-z]:.*")) {
			throw new PermissionDeniedException("Absolute and backend URI paths are not permitted");
		}
		for (String element : decoded.split("/", -1)) {
			if (encoded && "..".equals(element)) {
				throw new PermissionDeniedException("Path traversal is not permitted");
			}
		}
		if (decoded.indexOf('\0') >= 0 || decoded.chars().anyMatch(c -> c < 0x20 && c != '\t')) {
			throw new PermissionDeniedException("Invalid path");
		}
		return decoded;
	}

	private String repeatedlyDecode(String path) throws PermissionDeniedException {
		String decoded = path;
		for (int i = 0; i < 8 && decoded.indexOf('%') >= 0; i++) {
			try {
				String next = URLDecoder.decode(decoded.replace("+", "%2B"), StandardCharsets.UTF_8);
				if (next.equals(decoded)) {
					break;
				}
				decoded = next;
			} catch (IllegalArgumentException e) {
				throw new PermissionDeniedException("Malformed encoded path");
			}
		}
		if (decoded.indexOf('%') >= 0) {
			throw new PermissionDeniedException("Excessively encoded path");
		}
		return decoded;
	}

	private void checkContained(FileObject candidate) throws IOException, PermissionDeniedException {
		String root = canonicalIdentity(defaultPath);
		String resolved = canonicalIdentity(candidate);
		if (!sameOrigin(root, resolved) || !(resolved.equals(root) || resolved.startsWith(withSlash(root)))) {
			throw new PermissionDeniedException("Path resolves outside the configured VFS root");
		}
	}

	private String canonicalIdentity(FileObject file) throws IOException {
		String raw = file.getName().getURI();
		URI uri = URI.create(raw).normalize();
		if ("file".equalsIgnoreCase(uri.getScheme())) {
			File local = new File(uri);
			if (!local.exists()) {
				File parent = local.getParentFile();
				return (parent == null ? local : new File(parent.getCanonicalFile(), local.getName()))
						.getCanonicalPath().replace('\\', '/');
			}
			return local.getCanonicalFile().getPath().replace('\\', '/');
		}
		return uri.toString();
	}

	private boolean sameOrigin(String left, String right) {
		try {
			URI a = URI.create(left);
			URI b = URI.create(right);
			if (a.getScheme() != null || b.getScheme() != null) {
				return java.util.Objects.equals(a.getScheme(), b.getScheme())
						&& java.util.Objects.equals(a.getRawAuthority(), b.getRawAuthority());
			}
		} catch (IllegalArgumentException ignored) {
		}
		return true;
	}

	private String withSlash(String path) {
		return path.endsWith("/") ? path : path + "/";
	}

	public Event populateEvent(Event evt) {
		return evt;
	}

	public void setDefaultPath(String path) throws FileNotFoundException {
		try {
			defaultPath = manager.resolveFile(path, opts);
		} catch (FileSystemException e) {
			if(Log.isDebugEnabled()) {
				Log.debug("Unable to set default path", e);
			}
			throw new FileNotFoundException(
					"Unable to determine a default path. Set AbstractFileHomeFactory instance on VFSFileFactory");
		}
	}

	public VFSFile getDefaultPath() throws PermissionDeniedException, IOException {
		checkContained(defaultPath);
		return new VFSFile(defaultPath, this);
	}
}
