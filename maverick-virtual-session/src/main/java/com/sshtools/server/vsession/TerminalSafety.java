package com.sshtools.server.vsession;

/*-
 * #%L
 * Virtual Sessions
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

import java.util.Objects;

public final class TerminalSafety {
	public static final int MIN_DIMENSION = 1;
	public static final int MAX_DIMENSION = 4096;
	public static final int DEFAULT_COLUMNS = 80;
	public static final int DEFAULT_ROWS = 25;

	private TerminalSafety() {
	}

	public static int dimension(int value, int defaultValue) {
		return value <= 0
				? clamp(defaultValue)
				: clamp(value);
	}

	public static int dimension(Object value, int defaultValue) {
		if (value instanceof Number) {
			return dimension(((Number) value).intValue(), defaultValue);
		}
		if (value instanceof String) {
			try {
				return dimension(Integer.parseInt((String) value), defaultValue);
			} catch (NumberFormatException e) {
				return clamp(defaultValue);
			}
		}
		return clamp(defaultValue);
	}

	public static int clamp(int value) {
		return Math.max(MIN_DIMENSION, Math.min(MAX_DIMENSION, value));
	}

	public static String display(String value) {
		return display(value, 128);
	}

	public static String display(String value, int maximumLength) {
		if (Objects.isNull(value) || value.isEmpty()) {
			return "<unknown>";
		}
		StringBuilder safe = new StringBuilder(Math.min(value.length(), maximumLength));
		for (int offset = 0; offset < value.length() && safe.length() < maximumLength;) {
			int cp = value.codePointAt(offset);
			int type = Character.getType(cp);
			safe.appendCodePoint(Character.isISOControl(cp)
					|| type == Character.FORMAT
					|| type == Character.LINE_SEPARATOR
					|| type == Character.PARAGRAPH_SEPARATOR
					|| type == Character.SURROGATE
					|| type == Character.UNASSIGNED ? '?' : cp);
			offset += Character.charCount(cp);
		}
		if (value.codePointCount(0, value.length()) > maximumLength) {
			safe.append('…');
		}
		return safe.toString();
	}
}
