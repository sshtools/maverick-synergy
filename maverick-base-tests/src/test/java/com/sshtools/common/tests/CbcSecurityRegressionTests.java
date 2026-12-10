package com.sshtools.common.tests;

/*-
 * #%L
 * Base API Tests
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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import java.io.IOException;

import org.junit.Test;

import com.sshtools.common.ssh.components.jce.AES128Cbc;
import com.sshtools.common.ssh.components.jce.AES192Cbc;
import com.sshtools.common.ssh.components.jce.AES256Cbc;
import com.sshtools.common.ssh.components.jce.BlowfishCbc;
import com.sshtools.common.ssh.components.jce.TripleDesCbc;

public class CbcSecurityRegressionTests {

	@Test
	public void weakUnauthenticatedCbcCiphersAreNotEnabledByDefault() {
		assertFalse(new AES128Cbc.AES128CbcFactory().isEnabledByDefault());
		assertFalse(new AES192Cbc.AES192CbcFactory().isEnabledByDefault());
		assertFalse(new AES256Cbc.AES256CbcFactory().isEnabledByDefault());
		assertFalse(new TripleDesCbc.TripleDesCbcFactory().isEnabledByDefault());
		assertFalse(new BlowfishCbc.BlowfishCbcFactory().isEnabledByDefault());
	}

	@Test
	public void cbcTransformRejectsPartialOrShortBlocks() throws Exception {
		AES128Cbc cipher = new AES128Cbc();
		assertThrows(IOException.class,
				() -> cipher.transform(new byte[15], 0, new byte[15], 0, 15));
		assertThrows(IOException.class,
				() -> cipher.transform(new byte[8], 0, new byte[8], 0, 8));
	}
}
