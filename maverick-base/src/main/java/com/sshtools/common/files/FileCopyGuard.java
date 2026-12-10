package com.sshtools.common.files;

/*-
 * #%L
 * Base API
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

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;

import com.sshtools.common.permissions.PermissionDeniedException;

public final class FileCopyGuard {

	static final int MAX_DEPTH = 128;
	static final int MAX_ENTRIES = 100_000;
	private static final ThreadLocal<CopyState> STATE = new ThreadLocal<>();

	private FileCopyGuard() {
	}

	private static final class CopyState {
		int depth;
		int entries;
	}

	public static boolean enter(AbstractFile source, AbstractFile destination)
			throws IOException, PermissionDeniedException {
		CopyState state = STATE.get();
		boolean root = state == null;
		if (root) {
			state = new CopyState();
			STATE.set(state);
		}

		try {
			if (source.isDirectory()) {
				String sourcePath = canonicalIdentity(source);
				String destinationPath = canonicalIdentity(destination);
				if (destinationPath.equals(sourcePath)
						|| destinationPath.startsWith(ensureTrailingSlash(sourcePath))) {
					throw new IOException("A directory cannot be copied into itself or one of its descendants");
				}
			}

			if (state.depth + 1 > MAX_DEPTH || state.entries + 1 > MAX_ENTRIES) {
				throw new IOException("Recursive copy exceeds the supported work limit");
			}
			state.depth++;
			state.entries++;
			return root;
		} catch (IOException | PermissionDeniedException | RuntimeException e) {
			if (root) {
				STATE.remove();
			}
			throw e;
		}
	}

	public static void exit(boolean root) {
		CopyState state = STATE.get();
		if (state == null) {
			return;
		}
		state.depth--;
		if (root || state.depth == 0) {
			STATE.remove();
		}
	}

	private static String canonicalIdentity(AbstractFile file)
			throws IOException, PermissionDeniedException {
		try {
			return normalizeIdentity(file.getCanonicalPath());
		} catch (IOException | PermissionDeniedException e) {
			AbstractFile parent = file.getParentFile();
			if (parent == null) {
				return normalizeIdentity(file.getAbsolutePath());
			}
			return normalizeIdentity(canonicalIdentity(parent) + "/" + file.getName());
		}
	}

	private static String normalizeIdentity(String path) {
		String normalized = path.replace('\\', '/');
		try {
			URI uri = URI.create(normalized);
			if (uri.getScheme() != null && uri.getScheme().equalsIgnoreCase("file")) {
				normalized = new File(uri).getCanonicalPath().replace('\\', '/');
			} else {
				normalized = uri.normalize().toString();
			}
		} catch (Exception e) {
			normalized = Path.of(normalized).toAbsolutePath().normalize().toString().replace('\\', '/');
		}
		while (normalized.length() > 1 && normalized.endsWith("/")) {
			normalized = normalized.substring(0, normalized.length() - 1);
		}
		return normalized;
	}

	private static String ensureTrailingSlash(String path) {
		return path.endsWith("/") ? path : path + "/";
	}
}
