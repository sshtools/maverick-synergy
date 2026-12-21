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
import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import com.sshtools.common.logger.Log;
import com.sshtools.common.ssh.ExecutorOperationSupport;
import com.sshtools.common.ssh.SshException;
import com.sshtools.synergy.ssh.ConnectionTaskWrapper;

public class AuthenticationService extends AuthenticationProtocolClient {
	
	public record AuthenticationResult(
			/**
			 * Whether the authentication was successful or not. It may be partially successful if more authentication is required.
			 */
			boolean success, 
			/**
			 * When success is <code>true</code>, the partial flag indicates that the authentication was successful but more authentication is required. When success is <code>false</code>, the partial flag indicates that the authentication failed but more authentication is required.
			 */
			boolean partial, 
			/**
			 * Which authentication methods were completed successfully. This is the list of authentication methods that were used successfully.
			 */
			String[] completedAuthentications, 
			/**
			 * When a failure occurs, this is the list of authentication methods supported by the server. When a success occurs, this is the list of authentication methods that were supported by the server but not used.
			 */
			String[] supportedAuthentications, 
			/**
			 * When <code>true</code>, the status (whatever it is) was the result of
			 * incorrect credentials. When <code>false</code>, the status was the 
			 * result of some other failure (e.g. rejection of the authentication method by the server).
			 */
			boolean credentialsResult
			) {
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
	

	/**
	 * Authentication method that will authenticate using the given authenticator
	 * and wait for the result.
	 * 
	 * @param authenticator authenticator to use
	 * @param timeout timeout for the authentication to complete
	 * @return result
	 * @throws IOException
	 * @throws SshException
	 * @throws InterruptedException
	 */
	public AuthenticationResult authenticate(ClientAuthenticator authenticator, Duration timeout) throws IOException, SshException, InterruptedException {
		return doAuthenticate(authenticator, timeout, new AtomicBoolean(true));
		
	}


	private AuthenticationResult doAuthenticate(ClientAuthenticator authenticator, Duration timeout,
			AtomicBoolean credentialsFailure)
			throws IOException, SshException, InterruptedException, InterruptedIOException {
		if(authenticator instanceof PasswordAuthenticator pwauth &&
			supportedAuths != null && 
			supportedAuths.contains("keyboard-interactive") &&
			!failedAuthentications.contains("keyboard-interactive") &&
			(!supportedAuths.contains("password") || context.getPreferKeyboardInteractiveOverPassword())) {
				
			if(Log.isDebugEnabled()) {
				Log.debug("We prefer keyboard-interactive over password so injecting keyboard-interactive authenticator");
			}

			return doAuthenticate(new KeyboardInteractiveAuthenticator(new PasswordOverKeyboardInteractiveCallback(pwauth)) {
				@Override
				public synchronized void done(boolean success) {
					if(!isPrompted() && !success) {
						credentialsFailure.set(false);
					}
					
					if(success || (!success && !supportedAuths.contains("password"))) {
						pwauth.done(success);
					}
					super.done(success);
				}
			}, timeout, credentialsFailure);
				
		} 
		
		boolean retryOnFailure = false;
		if(!getSupportedAuthentications().isEmpty() && !getSupportedAuthentications().contains(authenticator.getName())) {
			return new AuthenticationResult(false, authenticator.isMoreAuthenticationRequired(), getCompletedAuthentications().toArray(new String[0]), getSupportedAuthentications().toArray(new String[0]), true);
		}
		// The probe response needs this monitor to release the authentication slot.
		if(authenticator != noneAuthenticator) {
			checkReady();
		}
		
		do {
			try {
				
				requestAuth(authenticator);
				
				authenticator.waitFor(timeout);
				if(Log.isDebugEnabled()) {
					Log.debug("Authentication {}", authenticator.isCancelled() ? "was cancelled" : authenticator.isSuccess() ? "succeeded" : "failed");
				}
				if(authenticator.isCancelled())
					throw new SshException("Authentication cancelled.", SshException.CANCELLED_CONNECTION);
				
			} catch (InterruptedException e) {
				if(transport.isConnected())
					throw new InterruptedIOException("Authentication interrupted.");
				else {
					throw new IOException("Authentication timeout.");
				}
			}
			if(authenticator.isDone() && authenticator.isSuccess()) {
				return new AuthenticationResult(true, authenticator.isMoreAuthenticationRequired(), getCompletedAuthentications().toArray(new String[0]), getSupportedAuthentications().toArray(new String[0]), credentialsFailure.get());
			}
		} while(retryOnFailure);
		
		return new AuthenticationResult(false, authenticator.isMoreAuthenticationRequired(), getCompletedAuthentications().toArray(new String[0]), getSupportedAuthentications().toArray(new String[0]), credentialsFailure.get());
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
				requestAuth(noneAuthenticator);
			}
		} catch (IOException e) {
			throw new SshException(e);
		}
	}



	private void requestAuth(ClientAuthenticator authenticator)
			throws IOException, SshException {
		
		if(Log.isDebugEnabled()) {
			Log.debug("Adding {} authentication", authenticator.getName());
		}
		
		synchronized(this) {
			if(authenticator.equals(currentAuthenticator)) {
				throw new IllegalStateException("Authentication already in progress");
			}
			
			currentAuthenticator = authenticator;
			phase = Phase.WAIT_METHOD_RESPONSE;
			
			if(Log.isDebugEnabled()) {
				Log.debug("Starting {} authentication", currentAuthenticator.getName());
			}
	
		}

		currentAuthenticator.authenticate(transport, username);
	}
}
