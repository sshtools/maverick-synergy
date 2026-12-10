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

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.sshtools.common.files.AbstractFile;
import com.sshtools.common.files.AbstractFileFactory;
import com.sshtools.common.files.VirtualMountProvider;
import com.sshtools.common.logger.Log;
import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.common.util.FileUtils;

public class VirtualFileFactory implements AbstractFileFactory<VirtualFile>, VirtualMountProvider {

	protected boolean cached = true;
	
	Map<String,VirtualFile> cache = new HashMap<>();
	List<VirtualMount> mounts = new ArrayList<VirtualMount>();
	Map<String,VirtualMountFile> mountCache = new HashMap<>();
	private VirtualMount defaultMount;
	
	public VirtualFileFactory(VirtualMountTemplate defaultMount,
			VirtualMountTemplate... additionalMounts) throws IOException, PermissionDeniedException {
		setupMounts(defaultMount, additionalMounts);
	}

	public VirtualMount getMount(String path) throws IOException {

		path = path.replace('\\', '/').trim();

		if (path.equals("") || path.equals(".") || path.startsWith("./")) {
			return defaultMount;
		}

		for (VirtualMount mount : mounts) {
			String mountPath = FileUtils.checkEndsWithSlash(mount.getMount());
			path = FileUtils.checkEndsWithSlash(path);
			if (path.startsWith(mountPath)) {
				return mount;
			}
		}
		throw new FileNotFoundException("No mount for " + path);
	}
	
	private void setupMounts(VirtualMountTemplate homeMount,
			VirtualMountTemplate... additionalMounts) throws IOException, PermissionDeniedException {
		
		if (homeMount != null) {
			defaultMount = new VirtualMount(homeMount, 
					this, homeMount.getActualFileFactory(), 
					true, false, homeMount.isCreateMountFolder(),
					homeMount.lastModified());
			if(defaultMount.isCreateMountFolder()) {
				defaultMount.getActualFileFactory().getFile("").createFolder();
			}
			mounts.add(defaultMount);
		}

		// Add any remaining templates
		for (VirtualMountTemplate m : additionalMounts) {
			VirtualMount vm = createMount(m,
					m.getActualFileFactory(),
					m.isCreateMountFolder(),
					m.lastModified());
			

			if(vm.isCreateMountFolder()) {
				vm.getActualFileFactory().getFile("").createFolder();
			}
			mounts.add(vm);
		}

		sort(mounts);
		
		rebuildMountCache();
	}
	
	private void rebuildMountCache() throws PermissionDeniedException, IOException {
		
		mountCache.clear();
		cache.clear();
		
		for(VirtualMount mount : mounts) {
			String mountPath = FileUtils.addTrailingSlash(mount.getMount());
			mountCache.put(mountPath, new VirtualMountFile(mountPath, mount, this, false));
			for(String parentPath : FileUtils.getParentPaths(mountPath)) {
				/**
				 * Only write parent paths if an existing path does not exist (should allow 
				 * for root mounts to be defined by a parent but overwritten by a concrete mount.
				 */
				if(!mountCache.containsKey(parentPath)) {
					mountCache.put(parentPath, new VirtualMountFile(
							isRoot(parentPath) ? parentPath : FileUtils.checkEndsWithNoSlash(parentPath), 
								getMount(parentPath), this, true));
				}
			}
		}
	}
	private void sort(List<VirtualMount> mounts) {
		Collections.sort(mounts, new Comparator<VirtualMount>() {

			@Override
			public int compare(VirtualMount o1, VirtualMount o2) {
				if(o1.isParentOf(o2)) {
					return 1;
				} else if(o1.isChildOf(o2)) {
					return -1;
				} else {
					return o2.getMount().compareTo(o1.getMount());
				}
			}
			
		});
		
		if(Log.isDebugEnabled()) {
			Log.debug("Sorting mounts by path and with child relationship preferred");
			for(VirtualMount m : mounts) {
				Log.debug("Mount {} on {}", m.getMount(), m.getRoot());
			}
		}
	}
	
	private VirtualMount createMount(VirtualMountTemplate template,
			AbstractFileFactory<?> actualFileFactory, boolean createMoundFolder, long lastModified) throws IOException,
			PermissionDeniedException {
		return new VirtualMount(template, this, actualFileFactory, createMoundFolder, lastModified);
	}
	
	public VirtualMount[] getMounts(String path) {
		if (path.equals("")) {
			return new VirtualMount[] { defaultMount };
		}

		path = FileUtils.addTrailingSlash(path);

		List<VirtualMount> matched = new ArrayList<VirtualMount>();
		for (VirtualMount m : mounts) {
			String mountPath = FileUtils.addTrailingSlash(m.getMount());
			if (path.startsWith(mountPath) || mountPath.startsWith(path)) {
				matched.add(m);
			}
		}		
		
		return matched.toArray(new VirtualMount[0]);
	}

	@Override
	public List<String> getVirtualMountPaths() {
		return mounts.stream().map(VirtualMount::getMount).distinct().sorted().toList();
	}

	private boolean isRoot(String path) {
		return path.equals("/");
	}
	
	public boolean isCached() {
		return cached;
	}

	public void setCached(boolean cached) {
		this.cached = cached;
	}

	private String canonicalisePath(String path) {
		String normalized = path.replace('\\', '/').trim();
		boolean absolute = normalized.startsWith("/");
		Deque<String> pathStack = new ArrayDeque<>();

		for (String segment : normalized.split("/")) {
			if (segment.isEmpty() || ".".equals(segment)) {
				continue;
			}
			if ("..".equals(segment)) {
				if (!pathStack.isEmpty()) {
					pathStack.removeLast();
				}
				continue;
			}
			pathStack.addLast(segment);
		}

		StringBuilder ret = new StringBuilder();
		if (absolute) {
			ret.append('/');
		} else {
			ret.append(FileUtils.addTrailingSlash(defaultMount.getMount()));
		}

		boolean first = true;
		for (String segment : pathStack) {
			if (!first && ret.length() > 0 && ret.charAt(ret.length() - 1) != '/') {
				ret.append('/');
			}
			ret.append(segment);
			first = false;
		}

		if (ret.length() == 0) {
			return "/";
		}
		return ret.toString();

	}
	
	public Map<String,VirtualFile> resolveChildren(VirtualFile parent) throws PermissionDeniedException, IOException {
		
		Map<String,VirtualFile> files = new HashMap<>();
		
		AbstractFile file = parent.resolveFile();

		/**
		 * This check is important because in some circumstances the mount might be a path
		 * within a mount that has no hard backing. For example when / and /public/foo are
		 * mounted, /public is not a real path and we don't want to generate errors because
		 * we have to list foo as a directory under /public.
		 */
		if(file.isDirectory()) {
			for(AbstractFile child : file.getChildren()) {
				files.put(child.getName(), new VirtualMappedFile(child, parent.getMount(), this));
			}
		}
		
		String currentPath = FileUtils.checkEndsWithSlash(parent.getAbsolutePath());
		for(VirtualMount m : getMounts(currentPath)) {
			
			String mountPath = FileUtils.checkEndsWithSlash(m.getMount());
			
			if(mountPath.startsWith(currentPath) && !mountPath.equals(currentPath)) {
				String childPath = FileUtils.checkEndsWithNoSlash(mountPath.substring(currentPath.length()));
				List<String> childPaths = FileUtils.getParentPaths(childPath);
				Collections.reverse(childPaths);
				boolean intermediate = false;
				if(intermediate = !childPaths.isEmpty()) {
					childPath = FileUtils.checkEndsWithNoSlash(childPaths.get(0));
				}
				files.put(childPath, new VirtualMountFile(currentPath + childPath, m, this, intermediate));
			}
		}
		
		return files;
		
	}

	public VirtualFile getFile(String path)
			throws PermissionDeniedException, IOException {

		String virtualPath;

		if (path.equals("")) {
			virtualPath = defaultMount.getMount();
			
		} else {
			virtualPath = canonicalisePath(path);
		}
		
		if (!virtualPath.equals("") && mountCache.size() > 0) {
			String mountPath = FileUtils.addTrailingSlash(virtualPath);
			VirtualFile mountFile = mountCache.get(mountPath);
			if(Objects.nonNull(mountFile)) {
				return mountFile;
			}
		}

		if (!virtualPath.equals("/")) {
			virtualPath = FileUtils.removeTrailingSlash(virtualPath);
		}

		VirtualMount m = getMount(virtualPath);
		AbstractFile actual = m.getActualFileFactory().getFile(relativeToMount(m, virtualPath));
		ensureWithinRoot(actual, m);
		VirtualMount governing = governingMount(actual, m);
		if (governing != m) {
			String root = canonicalPath(governing.getActualFileFactory().getFile(""));
			String candidate = canonicalPath(actual);
			actual = governing.getActualFileFactory().getFile(relativePath(root, candidate));
			m = governing;
		}

		VirtualFile cached = getCachedObject(virtualPath);
		if(Objects.nonNull(cached)) {
			return cached;
		}
		VirtualFile f = new VirtualMappedFile(actual, m, this);
		if (m.isCached()) {
			cacheObject(f);
		}
		return f;

	}

	private String relativeToMount(VirtualMount mount, String path) {
		String mountPath = FileUtils.addTrailingSlash(mount.getMount());
		String targetPath = FileUtils.addTrailingSlash(path);
		return targetPath.substring(Math.min(mountPath.length(), targetPath.length()))
				.replaceFirst("/+$", "");
	}

	private VirtualMount governingMount(AbstractFile actual, VirtualMount lexicalMount)
			throws IOException, PermissionDeniedException {
		String candidate = canonicalPath(actual);
		VirtualMount selected = null;
		String selectedRoot = null;
		int matchesAtSelectedDepth = 0;
		for (VirtualMount mount : mounts) {
			String root = canonicalPath(mount.getActualFileFactory().getFile(""));
			if (candidate.equals(root) || candidate.startsWith(withTrailingSlash(root))) {
				if (selected == null || root.length() > selectedRoot.length()) {
					selected = mount;
					selectedRoot = root;
					matchesAtSelectedDepth = 1;
				} else if (root.length() == selectedRoot.length()
						&& !mount.equals(selected)) {
					if (mount.equals(lexicalMount)) {
						selected = mount;
						matchesAtSelectedDepth = 1;
					} else if (!selected.equals(lexicalMount)) {
						matchesAtSelectedDepth++;
					}
				}
			}
		}
		if (matchesAtSelectedDepth > 1) {
			throw new PermissionDeniedException("The path maps ambiguously to multiple mounts");
		}
		if (selected == null) {
			throw new PermissionDeniedException("The path does not map to a configured mount");
		}
		return selected;
	}

	private void ensureWithinRoot(AbstractFile actual, VirtualMount mount)
			throws IOException, PermissionDeniedException {
		String root = canonicalPath(mount.getActualFileFactory().getFile(""));
		String candidate = canonicalPath(actual);
		if (!candidate.equals(root) && !candidate.startsWith(withTrailingSlash(root))) {
			throw new PermissionDeniedException("The resolved path crosses a mount boundary");
		}
	}

	private static String canonicalPath(AbstractFile file)
			throws IOException, PermissionDeniedException {
		try {
			return stripTrailingSlash(file.getCanonicalPath().replace('\\', '/'));
		} catch (IOException | PermissionDeniedException e) {
			AbstractFile parent = file.getParentFile();
			if (parent == null) {
				return stripTrailingSlash(file.getAbsolutePath().replace('\\', '/'));
			}
			return stripTrailingSlash(canonicalPath(parent) + "/" + file.getName());
		}
	}

	private static String relativePath(String root, String candidate) {
		if (candidate.equals(root)) {
			return "";
		}
		return candidate.substring(root.length()).replaceFirst("^/+", "");
	}

	private static String withTrailingSlash(String path) {
		return path.endsWith("/") ? path : path + "/";
	}

	private static String stripTrailingSlash(String path) {
		while (path.length() > 1 && path.endsWith("/")) {
			path = path.substring(0, path.length() - 1);
		}
		return path;
	}

	private void cacheObject(VirtualFile f) throws IOException, PermissionDeniedException {
		if(Objects.isNull(cache)) {
			cache = new HashMap<>();
		}
		
		cache.put(f.getAbsolutePath(), f);
	}

	protected VirtualFile getCachedObject(String virtualPath) {
		if(Objects.nonNull(cache)) {
			cache.get(virtualPath);
		}
		return null;
	}

	public VirtualFile getDefaultPath()
			throws PermissionDeniedException, IOException {
		return getFile("");
	}
	
	public void mount(VirtualMountTemplate template) throws IOException, PermissionDeniedException {
		mount(template, false);
	}
	
	public void mount(VirtualMountTemplate template, boolean unmount) throws IOException, PermissionDeniedException {
		mount(createMount(template, 
				template.getActualFileFactory(),
				template.isCreateMountFolder(),
				template.lastModified()), unmount);
	}
	
	private void mount(VirtualMount mount, boolean unmount) throws IOException,
			PermissionDeniedException {
		
		if(unmount && isMounted(mount.getMount())) {
			unmount(mount);
		}

		if(isMounted(mount.getMount())) {
			throw new IOException(mount.getMount() + " already mounted on " + getMount(mount.getMount()).getRoot());
		} 
		
		Log.info("Mounting " + mount.getMount() + " on " + mount.getRoot());
		
		// Add the mount
		mounts.add(mount);
		sort(mounts);
		rebuildMountCache();
		Log.info("Mounted " + mount.getMount() + " on " + mount.getRoot());

	}

	public void unmount(VirtualMount mount) throws IOException, PermissionDeniedException {
		Log.info("Unmounting " + mount.getMount() + " from " + mount.getRoot());
		VirtualMount mounted = null;
		for(VirtualMount m : mounts) {
			if(FileUtils.checkEndsWithSlash(m.getMount())
					.equals(FileUtils.checkEndsWithSlash(mount.getMount()))) {
				mounted = m;
			}
		}
		if(Objects.isNull(mounted)) {
			throw new IOException(String.format("Could not find mount %s", mount.getMount()));
		}
		mounts.remove(mounted);
		sort(mounts);
		rebuildMountCache();
	}

	public VirtualMount getDefaultMount() {
		return defaultMount;
	}

	public boolean isMounted(String path) {
		if (path.equals("")) {
			return true;
		}

		for (VirtualMount mount : mounts) {
			if (FileUtils.addTrailingSlash(mount.getMount()).equals(
					FileUtils.addTrailingSlash(path))) {
				return true;
			}
		}
		return false;
	}

}
