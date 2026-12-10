package com.sshtools.common.sftp;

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

import java.nio.file.FileSystems;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;

public class GlobSftpFileFilter implements SftpFileFilter {

	PathMatcher matcher;
	
	public GlobSftpFileFilter(String filter) {
		if (filter == null || filter.isEmpty()
				|| filter.length() > SftpLimits.MAX_FILTER_PATTERN_LENGTH
				|| filter.indexOf('{') >= 0 || filter.indexOf('}') >= 0) {
			throw new IllegalArgumentException("Glob filter is outside the supported range");
		}
		int stars = 0;
		for (int idx = 0; idx < filter.length(); idx++) {
			if (filter.charAt(idx) == '*' && ++stars > 1) {
				throw new IllegalArgumentException("Glob contains potentially ambiguous repetition");
			}
		}
		matcher = FileSystems.getDefault().getPathMatcher("glob:" + filter);
	}

	@Override
	public boolean matches(String name) {
		if (name == null || name.length() > SftpLimits.MAX_FILTER_NAME_LENGTH) {
			return false;
		}
		return matcher.matches(Paths.get(name));
	}

}
