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

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public class RegexSftpFileFilter implements SftpFileFilter {

	Pattern p;

	public RegexSftpFileFilter(String filter) {
		if (filter == null || filter.isEmpty()
				|| filter.length() > SftpLimits.MAX_FILTER_PATTERN_LENGTH) {
			throw new IllegalArgumentException("Regex filter length is outside the supported range");
		}
		int quantifiers = 0;
		boolean escaped = false;
		boolean inClass = false;
		char previous = 0;
		for (int idx = 0; idx < filter.length(); idx++) {
			char current = filter.charAt(idx);
			if (escaped) {
				if (Character.isDigit(current)) {
					throw new IllegalArgumentException("Regex back-references are not supported");
				}
				escaped = false;
				previous = current;
				continue;
			}
			if (current == '\\') {
				escaped = true;
				continue;
			}
			if (current == '[') {
				inClass = true;
			} else if (current == ']') {
				inClass = false;
			}
			if (!inClass && (current == '(' || current == ')' || current == '|')) {
				throw new IllegalArgumentException("Regex groups and alternation are not supported");
			}
			if (!inClass && (current == '*' || current == '+' || current == '?' || current == '{')) {
				quantifiers++;
				if (quantifiers > 1 || previous == '*' || previous == '+'
						|| previous == '?' || previous == '}') {
					throw new IllegalArgumentException("Regex contains potentially ambiguous repetition");
				}
				if (current == '{') {
					int close = filter.indexOf('}', idx + 1);
					if (close < 0) {
						throw new IllegalArgumentException("Incomplete regex repetition");
					}
					for (String bound : filter.substring(idx + 1, close).split(",", -1)) {
						if (!bound.isEmpty()
								&& Long.parseLong(bound) > SftpLimits.MAX_FILTER_NAME_LENGTH) {
							throw new IllegalArgumentException("Regex repetition is too large");
						}
					}
				}
			}
			previous = current;
		}
		if (escaped || inClass) {
			throw new IllegalArgumentException("Incomplete regex filter");
		}
		try {
			this.p = Pattern.compile(filter);
		} catch (PatternSyntaxException e) {
			throw new IllegalArgumentException("Invalid regex filter", e);
		}
	}

	@Override
	public boolean matches(String name) {
		if (name == null || name.length() > SftpLimits.MAX_FILTER_NAME_LENGTH) {
			return false;
		}
		return p.matcher(name).matches();
	}

}
