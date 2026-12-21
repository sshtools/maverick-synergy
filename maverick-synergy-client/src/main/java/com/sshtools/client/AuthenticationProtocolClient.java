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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import com.sshtools.common.events.Event;
import com.sshtools.common.events.EventCodes;
import com.sshtools.common.events.EventListener;
import com.sshtools.common.events.EventServiceImplementation;
import com.sshtools.common.logger.Log;
import com.sshtools.common.ssh.ExecutorOperationSupport;
import com.sshtools.common.ssh.SshException;
import com.sshtools.common.util.ByteArrayReader;
import com.sshtools.synergy.ssh.ConnectionProtocol;
import com.sshtools.synergy.ssh.ConnectionTaskWrapper;
import com.sshtools.synergy.ssh.Service;
import com.sshtools.synergy.ssh.TransportProtocol;

/**
 * Implements the client side of the SSH authentication protocol.
 */
public abstract class AuthenticationProtocolClient implements Service {

	protected enum Phase { IDLE, WAIT_METHOD_RESPONSE, COMPLETE }
	
	public final static int SSH_MSG_USERAUTH_REQUEST = 50;
	public final static int SSH_MSG_USERAUTH_FAILURE = 51;
	public final static int SSH_MSG_USERAUTH_SUCCESS = 52;
	public final static int SSH_MSG_USERAUTH_BANNER = 53;

	protected final TransportProtocolClient transport;
	protected final NoneAuthenticator noneAuthenticator = new NoneAuthenticator();
	protected final SshClientContext context;
	protected final String username;
	
	protected Set<String> supportedAuths = Collections.emptySet();
	protected Phase phase = Phase.IDLE;
	protected ClientAuthenticator currentAuthenticator;
	
	private final AtomicBoolean ready = new AtomicBoolean();
	private final CountDownLatch startup = new CountDownLatch(1);
	private int attempts;
	private final Date authenticationStarted = new Date();
	private final List<String> completedAuthentications = new ArrayList<>();
	protected final Set<String> failedAuthentications = new LinkedHashSet<>();

	protected AuthenticationProtocolClient(TransportProtocolClient transport,
			SshClientContext context, String username) {
		this.transport = transport;
		this.context = context;
		this.username = username;
		transport.getConnection().setUsername(username);

		transport.addTask(ExecutorOperationSupport.EVENTS, new ConnectionTaskWrapper(transport.getConnection(), new Runnable() {
			@Override
			public void run() {
				for (ClientStateListener stateListener : context.getStateListeners()) {
					stateListener.authenticationStarted(AuthenticationProtocolClient.this, transport.getConnection());
				}
			}
		}));

		transport.getConnection().addEventListener(new EventListener() {
			@Override
			public void processEvent(Event evt) {
				switch(evt.getId()) {
				case EventCodes.EVENT_DISCONNECTED:

					onDisconnect(transport);
					break;
				default:
					break;
				}
			}
		});
	}

	@Override
	public final boolean processMessage(byte[] msg) throws IOException, SshException {

		ByteArrayReader bar = new ByteArrayReader(msg);

		try {

			/**
			 * Try the authenticator first. It may want to handle
			 */
			if (currentAuthenticator != null) {
				if(currentAuthenticator.processMessage(bar)) {
					return true;
				}
				bar.reset();
			}

			bar.skip(1);

			switch (msg[0]) {
			case SSH_MSG_USERAUTH_SUCCESS:
				if (phase != Phase.WAIT_METHOD_RESPONSE || currentAuthenticator == null) {
					throw new SshException("Unexpected SSH_MSG_USERAUTH_SUCCESS",
							SshException.PROTOCOL_VIOLATION);
				}
				phase = Phase.COMPLETE;

				if(Log.isDebugEnabled()) {
					Log.debug("SSH_MSG_USERAUTH_SUCCESS received");
				}

				// Enable any compression deferred until post-authentication (e.g. zlib@openssh.com).
				// Must be done before starting the connection protocol so that incoming
				// server messages are decompressed and outgoing client messages are compressed.
				transport.enablePostAuthCompression();

				ConnectionProtocol<SshClientContext> con = new ConnectionProtocolClient(
						transport, username);
				stop();
				transport.setActiveService(con);
				con.start();


				synchronized(currentAuthenticator) {

					completedAuthentications.add(currentAuthenticator.getName());

					currentAuthenticator.success();


					EventServiceImplementation
							.getInstance()
							.fireEvent(
									new Event(
											this,
											EventCodes.EVENT_AUTHENTICATION_COMPLETE,
											true)
											.addAttribute(
													EventCodes.ATTRIBUTE_CONNECTION,
													transport.getConnection())
											.addAttribute(
													EventCodes.ATTRIBUTE_AUTHENTICATION_METHODS,
													completedAuthentications)
											.addAttribute(
													EventCodes.ATTRIBUTE_OPERATION_STARTED,
													authenticationStarted)
											.addAttribute(
													EventCodes.ATTRIBUTE_OPERATION_FINISHED,
													new Date()));

				}
				if(currentAuthenticator == noneAuthenticator) {
					signalReady();
				}
				return true;
			case SSH_MSG_USERAUTH_FAILURE:
				if (phase != Phase.WAIT_METHOD_RESPONSE || currentAuthenticator == null) {
					throw new SshException("Unexpected SSH_MSG_USERAUTH_FAILURE",
							SshException.PROTOCOL_VIOLATION);
				}

				String auths = bar.readString();
				final boolean partial = bar.readBoolean();

				if(Log.isDebugEnabled()) {
					Log.debug("SSH_MSG_USERAUTH_FAILURE received auths=" + auths);
				}
				failedAuthentications.add(currentAuthenticator.getName());

				StringTokenizer t = new StringTokenizer(auths, ",");
				supportedAuths = new HashSet<>();

				while(t.hasMoreTokens()) {
					supportedAuths.add(t.nextToken());
				}

				boolean initialProbe = currentAuthenticator == noneAuthenticator;
				synchronized(currentAuthenticator) {
					if(partial) {
						completedAuthentications.add(currentAuthenticator.getName());
						currentAuthenticator.success(true, auths.split(","));
					} else {
						currentAuthenticator.failure();
					}

					synchronized (AuthenticationProtocolClient.this) {
						this.currentAuthenticator = null;
					}

					onAuthFailure(partial);

				}

				// A connect listener can immediately start another authentication method.
				// Publish only after the probe is complete and its monitor has been released.
				if(initialProbe) {
					signalReady();
				}
				return true;
			case SSH_MSG_USERAUTH_BANNER:
				if (phase == Phase.COMPLETE) {
					throw new SshException("SSH_MSG_USERAUTH_BANNER received after authentication",
							SshException.PROTOCOL_VIOLATION);
				}

				String banner = bar.readString();
				if (context.getBannerDisplay() != null) {
					context.getBannerDisplay().displayBanner(banner);
				}

				if(Log.isDebugEnabled()) {
					Log.debug("SSH_MSG_USERAUTH_BANNER received");
					Log.debug(bar.readString());
				}

				return true;
			}

			return false;

		} finally {
			bar.close();
		}
	}

	@Override
	public final void stop() {
		if(Log.isDebugEnabled()) {
			Log.debug("Stopping Authentication Protocol");
		}
	}

	@Override
	public final String getName() {
		return "ssh-userauth";
	}

	@Override
	public final int getIdleTimeoutSeconds() {
		return transport.getContext().getIdleAuthenticationTimeoutSeconds();
	}

	@Override
	public final boolean idle() {
		transport.disconnect(TransportProtocol.BY_APPLICATION, "Idle unauthenticated connection");
		return true;
	}

	/**
	 * Get the actual supported authentication methods from the server. This is only available 
	 * after the first authentication attempt has been made and the server has responded with a list of supported methods,
	 * before that point the list will be empty.
	 * 
	 * @return supported authentication methods or empty if not yet known
	 */
	public final Set<String> getSupportedAuthentications() {
		return Collections.unmodifiableSet(supportedAuths);
	}

	/**
	 * Get the actual completed authentication methods.
	 * 
	 * @return completed authentication methods
	 */
	public final Set<String> getCompletedAuthentications() {
		return completedAuthentications.stream().collect(Collectors.toSet());
	}

	@Override
	public final String getIdleLog() {
		return String.format("%d authentication attempts made", attempts);
	}
	
	/** Publish a usable authentication service once, independently of method discovery. */
	protected final void signalReady() {
		if(!transport.getDisconnectFuture().isDone() && ready.compareAndSet(false, true)) {
			startup.countDown();
			transport.getConnectFuture().connected(transport, transport.getConnection());
		}
	}

	protected void checkReady() throws IOException {
		try {
			if(!startup.await(30, TimeUnit.SECONDS)) {
				throw new IOException("Timeout waiting for authentication protocol to start");
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new java.io.InterruptedIOException("Authentication startup interrupted");
		}
		if(!ready.get() || transport.getDisconnectFuture().isDone()) {
			throw new IOException("SSH client has been disconnected!");
		}
	}

	protected final void onDisconnect(TransportProtocolClient transport) {
		startup.countDown();
		synchronized (AuthenticationProtocolClient.this) {
			if(Objects.nonNull(currentAuthenticator)) {
				if(!currentAuthenticator.isDone()) {
					currentAuthenticator.failure();
				}
				currentAuthenticator = null;
				onClientDisconnect(transport);
			}
		}

		if(!transport.getConnection().getAuthenticatedFuture().isDone()) {
			transport.getConnection().getAuthenticatedFuture().done(false);
		}
	}
	
	protected void onClientDisconnect(TransportProtocolClient transport) {
	}

	protected void onAuthFailure(final boolean partial) throws IOException, SshException {
	}

}
