package com.sshtools.server.vsession.commands.admin;

/*-
 * #%L
 * Virtual Sessions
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

import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.common.shell.ShellPolicy;
import com.sshtools.common.shell.ShellPolicy.ShellPermission;
import com.sshtools.common.ssh.SshConnection;
import com.sshtools.server.vsession.ShellCommand;
import com.sshtools.server.vsession.TerminalSafety;
import com.sshtools.server.vsession.VirtualConsole;

public class Connections extends ShellCommand {

	public Connections() {
		super("con", ShellCommand.SUBSYSTEM_SYSTEM, "con", "Show active connections");
	}

	public void run(String[] args, VirtualConsole process)
			throws IOException, PermissionDeniedException {
		SshConnection current = process.getConnection();
		if (!current.isAuthenticated()
				|| !process.getContext().getPolicy(ShellPolicy.class)
						.check(current, ShellPermission.ADMINISTRATIVE)) {
			throw new PermissionDeniedException("Permission denied");
		}
		process.println(String.format("%s %16s %s", "UUID", "IP Address", "Username"));
		for(SshConnection c : current.getConnectionManager().getAllConnections()) {
			if (c.isAuthenticated()) {
				process.println(String.format("%s %16s %s",
						TerminalSafety.display(c.getUUID()),
						TerminalSafety.display(c.getRemoteIPAddress(), 64),
						TerminalSafety.display(c.getUsername(), 64)));
			}
		}
	}

}
