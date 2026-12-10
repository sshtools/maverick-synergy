package com.sshtools.server.vsession.commands.fs;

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
import java.util.List;

import com.sshtools.common.files.VirtualMountProvider;
import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.server.vsession.ShellCommand;
import com.sshtools.server.vsession.TerminalSafety;
import com.sshtools.server.vsession.VirtualConsole;

public class Disks extends ShellCommand {
	public Disks() {
		super("disks", SUBSYSTEM_FILESYSTEM, "disks [mount ...]", "List virtual file-system mounts");
	}

	public void run(String[] args, VirtualConsole process) throws IOException, PermissionDeniedException {
		if (!(process.getFileFactory() instanceof VirtualMountProvider)) {
			throw new PermissionDeniedException("Disk information is unavailable for this file system");
		}
		List<String> mounts = ((VirtualMountProvider) process.getFileFactory()).getVirtualMountPaths();
		for (int i = args.length == 1 ? 0 : 1; i < (args.length == 1 ? mounts.size() : args.length); i++) {
			String requested = args.length == 1 ? mounts.get(i) : args[i];
			if (!mounts.contains(requested)) {
				throw new PermissionDeniedException("Not a virtual mount: " + TerminalSafety.display(requested, 64));
			}
			process.println(TerminalSafety.display(requested, 512));
		}
	}
}
