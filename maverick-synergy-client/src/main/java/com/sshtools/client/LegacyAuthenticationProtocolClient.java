package com.sshtools.client;

/*-
 * #%L
 * Client API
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
import java.util.Collection;
import java.util.LinkedList;

import com.sshtools.common.logger.Log;
import com.sshtools.common.ssh.ExecutorOperationSupport;
import com.sshtools.common.ssh.SshException;
import com.sshtools.synergy.ssh.ConnectionTaskWrapper;

/**
 * Implements the client side of the SSH authentication protocol.
 */
public class LegacyAuthenticationProtocolClient extends AuthenticationProtocolClient {

	private LinkedList<ClientAuthenticator> authenticators = new LinkedList<>();
	
	public LegacyAuthenticationProtocolClient(TransportProtocolClient transport,
			SshClientContext context, String username) {
		super(transport, context, username);
	}

	public void start() throws SshException {

		if(Log.isDebugEnabled()) {
			Log.debug("Starting Authentication Protocol");
		}

		try {
			boolean skipProbe = context.isSkipNoneAuthentication();
			synchronized (this) {
				if(!skipProbe) {
					addAuthentication(noneAuthenticator, false);
				}
				if(!context.getAuthenticators().isEmpty()) {
					for (ClientAuthenticator ca : context.getAuthenticators()) {
						addAuthentication(ca, false);
					}
				}
			}
			if(skipProbe) {
				signalReady();
			}
		} catch (IOException e) {
			Log.error("Failed to start authentication", e);
			transport.disconnected();
		}

	}
	
	public synchronized boolean doNextAuthentication() throws IOException, SshException {
		if (currentAuthenticator != null) {
			// should never happen
			throw new IllegalStateException("Authentication in progress!");
		}

		if(!authenticators.isEmpty()) {
			
			currentAuthenticator = authenticators.removeFirst();
			phase = Phase.WAIT_METHOD_RESPONSE;
			
			if(Log.isDebugEnabled()) {
				Log.debug("Starting {} authentication", currentAuthenticator.getName());
			}
			currentAuthenticator.authenticate(transport, username);
			if(currentAuthenticator.isDone() && !currentAuthenticator.isSuccess()) {
				currentAuthenticator = null;
			}
			return true;
		} 
		
		return false;
	}

	public void addAuthentication(Collection<ClientAuthenticator> auths) throws IOException, SshException {
		if(auths.isEmpty()) return;
		checkReady();
		synchronized(this) {
			for(ClientAuthenticator auth : auths) {
				addAuthentication(auth, false);
			}
		}
	}
	
	public void addAuthentication(ClientAuthenticator authenticator) throws IOException, SshException {
		addAuthentication(authenticator, true);
	}

	private void addAuthentication(ClientAuthenticator authenticator, boolean checkReady) throws IOException, SshException {
		
		if (checkReady) {
			checkReady();
		}
		
		synchronized(this) {
			if(Log.isDebugEnabled()) {
				Log.debug("Adding {} authentication", authenticator.getName());
			}
			
//			boolean start = authenticators.isEmpty();
			boolean start = currentAuthenticator == null;
			
			if(authenticator instanceof PasswordAuthenticator) {
				if(supportedAuths != null && supportedAuths.contains("keyboard-interactive") &&
						(!supportedAuths.contains("password") || context.getPreferKeyboardInteractiveOverPassword())) {
					
					if(Log.isDebugEnabled()) {
						Log.debug("We prefer keyboard-interactive over password so injecting keyboard-interactive authenticator");
					}

					authenticators.addLast(new KeyboardInteractiveAuthenticator(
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
					
					if(supportedAuths.contains("password")) {
						authenticators.addLast(authenticator);
					}
				}
				else {
					authenticators.addLast(authenticator);
				}
				
			} else {
				authenticators.addLast(authenticator);
			}
	
			if(start) {
				doNextAuthentication();
			}
		}
		
	}

	@Override
	protected void onClientDisconnect(TransportProtocolClient transport) {
		authenticators.clear();
	}

	@Override
	protected void onAuthFailure(boolean partial) throws IOException, SshException {
		if(!doNextAuthentication()) {
			transport.addTask(ExecutorOperationSupport.EVENTS, new ConnectionTaskWrapper(transport.getConnection(), new Runnable() {
				public void run() {
					for (ClientStateListener stateListener : context.getStateListeners()) {
						stateListener.authenticate(LegacyAuthenticationProtocolClient.this, transport.getConnection(), supportedAuths, partial);
					}
				}
			}));
		}
	}

}
