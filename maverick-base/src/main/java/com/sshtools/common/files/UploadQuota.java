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

import com.sshtools.common.ssh.SshConnection;

public final class UploadQuota {

	private static final String PROPERTY = "uploadQuota";

	private UploadQuota() {
	}

	public static boolean reserve(SshConnection connection, long limit, long amount) {
		if (amount < 0 || limit < 0) {
			return false;
		}
		synchronized (connection) {
			long used = used(connection);
			if (amount > limit - used) {
				return false;
			}
			connection.setProperty(PROPERTY, used + amount);
			return true;
		}
	}

	public static void rollback(SshConnection connection, long amount) {
		if (amount <= 0) {
			return;
		}
		synchronized (connection) {
			long used = used(connection);
			connection.setProperty(PROPERTY, Math.max(0, used - amount));
		}
	}

	public static long used(SshConnection connection) {
		Object value = connection.getProperty(PROPERTY);
		return value instanceof Long ? Math.max(0L, (Long) value) : 0L;
	}
}
