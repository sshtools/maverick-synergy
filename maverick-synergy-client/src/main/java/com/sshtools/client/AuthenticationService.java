package com.sshtools.client;

/*-
 * #%L
 * Client API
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
import java.util.Objects;

import com.sshtools.common.logger.Log;
import com.sshtools.common.ssh.ExecutorOperationSupport;
import com.sshtools.common.ssh.SshException;
import com.sshtools.synergy.ssh.ConnectionTaskWrapper;

public class AuthenticationService extends AuthenticationProtocolClient {
	
	public record AuthenticationResult(boolean success, boolean partial, String[] completedAuthentications, String[] supportedAuthentications) {
		public AuthenticationResult {
			Objects.requireNonNull(completedAuthentications, "completedAuthentications cannot be null");
			Objects.requireNonNull(supportedAuthentications, "supportedAuthentications cannot be null");
		}
	}
	
	private boolean failed = false;
	private boolean partialFailure = false;
	
	public AuthenticationService(TransportProtocolClient transport, SshClientContext context, String username) {
		super(transport, context, username);
	}
	

	public boolean authenticate(ClientAuthenticator authenticator) throws IOException, SshException {
		
		// The probe response needs this monitor to release the authentication slot.
		if(authenticator != noneAuthenticator) {
			checkReady();
		}
		synchronized(this) {
			if(authenticator.equals(currentAuthenticator)) {
				throw new IllegalStateException("Authentication already in progress");
			}
			
			
			if(Log.isDebugEnabled()) {
				Log.debug("Adding {} authentication", authenticator.getName());
			}
			
			if(authenticator instanceof PasswordAuthenticator) {
				if(supportedAuths != null && supportedAuths.contains("keyboard-interactive") &&
						(!supportedAuths.contains("password") || context.getPreferKeyboardInteractiveOverPassword())) {
					
					if(Log.isDebugEnabled()) {
						Log.debug("We prefer keyboard-interactive over password so injecting keyboard-interactive authenticator");
					}

					authenticate(new KeyboardInteractiveAuthenticator(
							new PasswordOverKeyboardInteractiveCallback(
									((PasswordAuthenticator) authenticator))) {
						@Override
						public synchronized void done(boolean success) {
							if(success || (!success && !supportedAuths.contains("password"))) {
								((PasswordAuthenticator)authenticator).done(success);
							}
							super.done(success);
						}
					});
					
					return true;
				}
				
			} 
			
			currentAuthenticator = authenticator;
			phase = Phase.WAIT_METHOD_RESPONSE;
			
			if(Log.isDebugEnabled()) {
				Log.debug("Starting {} authentication", currentAuthenticator.getName());
			}
	
		}

		currentAuthenticator.authenticate(transport, username);
		
		return false;
		
	}
	
	@Override
	protected void onClientDisconnect(TransportProtocolClient transport) {
		if(failed) {
			transport.addTask(ExecutorOperationSupport.EVENTS, new ConnectionTaskWrapper(transport.getConnection(), new Runnable() {
				public void run() {
					for (ClientStateListener stateListener : context.getStateListeners()) {
						stateListener.authenticate(AuthenticationService.this, transport.getConnection(), supportedAuths, partialFailure);
					}
				}
			}));
		}
	}
	
	@Override
	protected void onAuthFailure(boolean partial) throws IOException, SshException {
		failed = true;
		partialFailure = partial;
	}

	@Override
	public void start() throws SshException {
		try {
			if(context.isSkipNoneAuthentication()) {
				signalReady();
			} else {
				authenticate(noneAuthenticator);
			}
		} catch (IOException e) {
			throw new SshException(e);
		}
	}

}
