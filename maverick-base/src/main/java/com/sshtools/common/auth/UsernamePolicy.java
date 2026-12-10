package com.sshtools.common.auth;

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

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * Conservative username syntax used before a username is interpolated into a
 * filesystem path.
 */
public final class UsernamePolicy {

	private static final int MAX_LENGTH = 128;
	private static final Pattern VALID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

	private UsernamePolicy() {
	}

	public static boolean isValid(String username) {
		return username != null
				&& username.length() <= MAX_LENGTH
				&& !".".equals(username)
				&& !"..".equals(username)
				&& VALID.matcher(username).matches();
	}

	public static String requireValid(String username) throws IOException {
		if (!isValid(username)) {
			throw new IOException("Invalid username");
		}
		return username;
	}
}
