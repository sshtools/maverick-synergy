package com.sshtools.server;

/*-
 * #%L
 * Server API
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
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import com.sshtools.common.auth.AbstractAuthenticationProtocol;
import com.sshtools.common.auth.AuthenticationMechanism;
import com.sshtools.common.auth.AuthenticationMechanismFactory;
import com.sshtools.common.auth.KeyboardInteractiveAuthentication;
import com.sshtools.common.auth.RequiredAuthenticationStrategy;
import com.sshtools.common.events.Event;
import com.sshtools.common.events.EventCodes;
import com.sshtools.common.events.EventServiceImplementation;
import com.sshtools.common.auth.UsernamePolicy;
import com.sshtools.common.logger.Log;
import com.sshtools.common.permissions.IPPolicy;
import com.sshtools.common.policy.AuthenticationPolicy;
import com.sshtools.common.ssh.ExecutorOperationSupport;
import com.sshtools.common.ssh.SshException;
import com.sshtools.common.ssh.UnsupportedChannelException;
import com.sshtools.common.sshd.SshMessage;
import com.sshtools.common.util.ByteArrayReader;
import com.sshtools.synergy.ssh.Connection;
import com.sshtools.synergy.ssh.ConnectionProtocol;
import com.sshtools.synergy.ssh.Service;
import com.sshtools.synergy.ssh.SshContext;
import com.sshtools.synergy.ssh.TransportProtocol;

/**
 * This class implements the SSH Authentication Protocol. The only required
 * interaction with this class would be if you were creating an
 * {@link AuthenticationMechanism}. In this scenario you would simply call
 * either {@link completedAuthentication()} or {@link failedAuthentication()} to
 * inform the protocol that your authentication either completed or failed.
 * 
 * 
 */
public class AuthenticationProtocolServer extends ExecutorOperationSupport<SshContext> 
	implements Service, AbstractAuthenticationProtocol<SshServerContext> {

	TransportProtocolServer transport;
	boolean authInProgress = false;
	int failed = 0;
	AuthenticationMechanism currentAuthentication;
	String currentMethod;
	String username;
	String service;
	private String authenticationService;
	List<String> completedAuthentications = new ArrayList<String>();
	Map<String, Object> authenticationParameters = new ConcurrentHashMap<String, Object>(8, 0.9f, 1);
	Date authenticationStarted = new Date();
	Date methodStarted;
	String[] requiredAuthentications = null;
	boolean authenticated = false;
	boolean firstAttempt = true;
	private enum Phase { IDLE, METHOD_IN_PROGRESS, AUTHENTICATED }
	private Phase phase = Phase.IDLE;
	
	/** The name of this service "ssh-userauth" */
	static final String SERVICE_NAME = "ssh-userauth";

	/**
	 * Construct the protocol using the given transport
	 * 
	 * @param transport
	 * @throws IOException
	 */
	public AuthenticationProtocolServer(TransportProtocolServer transport) {
		super("authentication-protocol");
		this.transport = transport;
	}

	public SshServerContext getContext() {
		return transport.getContext();
	}
	
	/**
	 * Called by the {@link TransportProtocol} when the service stops.
	 */
	public synchronized void stop() {
		if (transport != null) {
			if(Log.isDebugEnabled()) {
				Log.debug("Stopping authentication protocol");
			}
		}
	}

	/**
	 * Called by the {@link TransportProtocol} when the service starts. Here we
	 * check for an authentication banner and send if configured.
	 */
	public void start() {
		
		/**
		 * Send a banner message if we have one configured
		 */
		transport.getSshContext().getPolicy(AuthenticationPolicy.class).bannerMessage().ifPresent(msg -> {
			transport.postMessage(new SshMessage() {
				public boolean writeMessageIntoBuffer(ByteBuffer buf) {
					buf.put((byte) SSH_MSG_USERAUTH_BANNER);
					byte[] tmp = msg.get().getBytes();
					buf.putInt(tmp.length);
					buf.put(tmp);
					buf.putInt(0);
					return true;
				}

				public void messageSent(Long sequenceNo) {
					if(Log.isDebugEnabled()) {
						Log.debug("Sent SSH_MSG_USERAUTH_BANNER");
					}
				}
			});
		});

	}

	/**
	 * Process an SSH message.
	 * 
	 * @param msg
	 *            the message to process
	 * @return <tt>true</tt> if the message was processed, otherwise
	 *         <tt>false</tt>
	 * @throws IOException
	 */
	public boolean processMessage(byte[] msg) throws IOException {

		if (phase == Phase.AUTHENTICATED) {
			transport.disconnect(TransportProtocol.PROTOCOL_ERROR,
					"User authentication message received after authentication completed");
			return true;
		}

		if (phase == Phase.METHOD_IN_PROGRESS) {
			if (msg[0] == SSH_MSG_USERAUTH_REQUEST) {
				transport.disconnect(TransportProtocol.PROTOCOL_ERROR,
						"Duplicate user authentication request while a method is in progress");
				return true;
			}
			if (currentAuthentication == null || !currentAuthentication.processMessage(msg)) {
				transport.disconnect(TransportProtocol.PROTOCOL_ERROR,
						"Unexpected authentication method message " + (msg[0] & 0xff));
			}
			return true;
		}

		switch (msg[0]) {
		case SSH_MSG_USERAUTH_REQUEST:

			phase = Phase.METHOD_IN_PROGRESS;
			/** We have an authentication request **/
			processRequest(msg);
			return true;
		default:
			return false;
		}

	}

	private boolean disconnectOnUsernameSwitch(byte[] msg) throws IOException {
		try (ByteArrayReader bar = new ByteArrayReader(msg)) {
			bar.skip(1);
			String requestedUsername = bar.readString();
			String requestedService = bar.readString();
			String currentUsername = transport.getConnection().getUsername();
			if (currentUsername != null && !Objects.equals(currentUsername, requestedUsername)) {
				if (Log.isWarnEnabled()) {
					Log.warn("Change of username or service not allowed: {} to {}", currentUsername, requestedUsername);
				}
				if (authenticationService != null && !Objects.equals(authenticationService, requestedService)) {
					transport.disconnect(TransportProtocol.PROTOCOL_ERROR,
							"Service change during authentication requires reconnect");
					return true;
				}
				transport.disconnect(TransportProtocol.ILLEGAL_USER_NAME,
						"Username change during authentication requires reconnect");
				return true;
			}
			return false;
		}
	}

	public Object getParameter(String name) {
		return authenticationParameters.get(name);
	}

	public void setParameter(String name, Object value) {
		authenticationParameters.put(name, value);
	}

	/**
	 * Process an authentication message.
	 * 
	 * @param msg
	 * @throws IOException
	 */
	@SuppressWarnings("unchecked")
	void processRequest(byte[] msg) throws IOException {
		ByteArrayReader bar = new ByteArrayReader(msg);

		try {
			bar.skip(1);
			String requestedUsername = bar.readString();
			String requestedService = bar.readString();
			validateAuthenticationField("username", requestedUsername, 1024);
			if (!UsernamePolicy.isValid(requestedUsername)) {
				transport.disconnect(TransportProtocol.ILLEGAL_USER_NAME, "Invalid username");
				return;
			}
			validateAuthenticationField("service", requestedService, 256);
			if (authenticationService != null && !Objects.equals(authenticationService, requestedService)) {
				transport.disconnect(TransportProtocol.PROTOCOL_ERROR,
						"Service change during authentication requires reconnect");
				return;
			}

			boolean canConnect = true;
			Connection<SshServerContext> con = transport.getConnection();
			String currentUsername = con.getUsername();
			if (currentUsername != null && !Objects.equals(currentUsername, requestedUsername)) {
				if (Log.isWarnEnabled()) {
					Log.warn("Username changed during authentication from {} to {}; disconnecting per RFC", currentUsername, username);
				}
				transport.disconnect(TransportProtocol.ILLEGAL_USER_NAME,
						"Username change during authentication requires reconnect");
				return;
			}
			username = requestedUsername;
			service = requestedService;
			authenticationService = requestedService;
			con.setUsername(username);			
			
			if(firstAttempt) {
				EventServiceImplementation.getInstance().fireEvent(
						new Event(
								this,
								EventCodes.EVENT_AUTHENTICATION_STARTED,
								true)
								.addAttribute(
										EventCodes.ATTRIBUTE_CONNECTION,
										transport.getConnection())
								.addAttribute(
										EventCodes.ATTRIBUTE_ATTEMPTED_USERNAME,
										username)
								.addAttribute(
										EventCodes.ATTRIBUTE_OPERATION_STARTED,
										authenticationStarted)
								.addAttribute(
										EventCodes.ATTRIBUTE_OPERATION_FINISHED,
										new Date()));
				
				firstAttempt = false;
			}
			
			methodStarted = new Date();
			currentMethod = bar.readString();
			validateAuthenticationField("authentication method", currentMethod, 256);
			
			EventServiceImplementation.getInstance().fireEvent(
					new Event(
							this,
							EventCodes.EVENT_USERAUTH_STARTED,
							true)
							.addAttribute(
									EventCodes.ATTRIBUTE_CONNECTION,
									transport.getConnection())
							.addAttribute(
									EventCodes.ATTRIBUTE_ATTEMPTED_USERNAME,
									username)
							.addAttribute(
									EventCodes.ATTRIBUTE_AUTHENTICATION_METHOD,
									currentMethod)
							.addAttribute(
									EventCodes.ATTRIBUTE_OPERATION_STARTED,
									methodStarted)
							.addAttribute(
									EventCodes.ATTRIBUTE_OPERATION_FINISHED,
									new Date()));
			
			if(requiredAuthentications == null
					|| transport.getSshContext().getPolicy(AuthenticationPolicy.class).getRequiredAuthenticationStrategy()
						==RequiredAuthenticationStrategy.ONCE_PER_AUTHENTICATION_ATTEMPT) {
				requiredAuthentications = transport
						.getSshContext()
						.getPolicy(AuthenticationMechanismFactory.class)
						.getRequiredMechanisms(con);
			}

			if(Log.isDebugEnabled()) {
				Log.debug("Client is attempting " + currentMethod
						+ " authentication");
			}

			byte[] request = null;
			if (bar.available() > 0) {
				request = new byte[bar.available()];
				bar.read(request);
			}

			if (canConnect
					&& transport.getContext().getPolicy(AuthenticationMechanismFactory.class)
							.isSupportedMechanism(currentMethod)
					&& service.equals(ConnectionProtocol.SERVICE_NAME)) {
				try {
					
					
					// New way
					currentAuthentication = transport
							.getContext()
							.getPolicy(AuthenticationMechanismFactory.class)
							.createInstance(currentMethod, transport, this, con);

					authInProgress = true;
					currentAuthentication.startRequest(username, request);
					return;

				} catch (UnsupportedChannelException ex) {
					if (!currentMethod
							.equals(AuthenticationMechanismFactory.NONE)) {
						if(Log.isErrorEnabled())
							Log.error("Failed to initialize " + currentMethod
									+ " authentication mechanism", ex);
					}
				}
			}

			// If we reach this far we have a failure
			failedAuthentication();
		} finally {
			bar.close();
		}

	}

	private static void validateAuthenticationField(String name, String value, int maximum)
			throws IOException {
		if (value == null || value.length() > maximum) {
			throw new IOException(name + " exceeds maximum length " + maximum);
		}
	}

	/**
	 * Each successful completion of an authentication method should call this
	 * method. The state of the authentication is then determined and if
	 * completed the SSH_MSG_USERAUTH_SUCCESS message is sent, if a further
	 * authentication is required, SSH_MSG_USERAUTH_FAILURE is sent with the
	 * partial value set to <tt>true</tt>.
	 * 
	 * @throws IOException
	 */
	public synchronized void completedAuthentication() {
		if (phase != Phase.METHOD_IN_PROGRESS || currentAuthentication == null) {
			transport.disconnect(TransportProtocol.PROTOCOL_ERROR,
					"Unexpected authentication completion");
			return;
		}

		if(transport==null || !transport.isConnected()) {
			if(Log.isDebugEnabled()) {
				Log.debug("Transport is no longer connected!");
			}
			return;
		}
		
		if (currentAuthentication instanceof KeyboardInteractiveAuthentication) {
			if (((KeyboardInteractiveAuthentication<?>) currentAuthentication).getSelectedProvider().getName().equals("password")) {
				completedAuthentications.add("password");
			}
		}

		completedAuthentications.add(currentAuthentication.getMethod());

		if(Boolean.getBoolean("maverick.flagIPonSuccess")) {
			getContext().getPolicy(IPPolicy.class).flagAddress(transport.getConnection().getRemoteIPAddress());
		}
		
		boolean completed = true;

		for (int i = 0; i < requiredAuthentications.length; i++) {
			completed &= completedAuthentications
					.contains(requiredAuthentications[i]);
		}

		if (completed) {

			authenticated = true;
			phase = Phase.AUTHENTICATED;
			authInProgress = false;
			
			// Send our success message and when sent start the Connection
			// Protocol
			transport.postMessage(new SshMessage() {
				public boolean writeMessageIntoBuffer(ByteBuffer buf) {
					buf.put((byte) SSH_MSG_USERAUTH_SUCCESS);
					return true;
				}

				public void messageSent(Long sequenceNo) throws SshException {
					// Start the new service
					if(Log.isDebugEnabled()) {
						Log.debug("Sent SSH_MSG_USERAUTH_SUCCESS method="
								+ currentMethod
								+ " completed="
								+ createList(completedAuthentications
										.toArray(new String[0])) + " required="
								+ createList(requiredAuthentications));
					}

					// This is actually a success but further authentications
					// are required
					EventServiceImplementation
							.getInstance()
							.fireEvent(
									new Event(
											this,
											EventCodes.EVENT_USERAUTH_SUCCESS,
											true)
											.addAttribute(
													EventCodes.ATTRIBUTE_CONNECTION,
													transport.getConnection())
											.addAttribute(
													EventCodes.ATTRIBUTE_ATTEMPTED_USERNAME,
													username)
											.addAttribute(
													EventCodes.ATTRIBUTE_AUTHENTICATION_METHOD,
													currentMethod)
											.addAttribute(
													EventCodes.ATTRIBUTE_OPERATION_STARTED,
													methodStarted)
											.addAttribute(
													EventCodes.ATTRIBUTE_OPERATION_FINISHED,
													new Date()));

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

					for(ServerConnectionStateListener listener : getContext().getStateListeners()) {
						listener.authenticationComplete(transport.getConnection());
					}

					// Enable any compression deferred until post-authentication (e.g. zlib@openssh.com).
					// Done after firing auth events so that event listeners observe the state
					// transition before the transport switches to compressed mode, and before
					// starting the connection protocol so that subsequent server-to-client
					// messages are compressed.
					transport.enablePostAuthCompression();

					// This should be the last thing we do as this will set
					// transport to null
					transport.startService(new ConnectionProtocolServer(transport, username));
				}
			});

			
		} else {
			failedAuthentication(true, true);
		}

	}

	/**
	 * Inform the protocol that the current authentication should be discarded.
	 * This will result in no failure message being sent to the client.
	 * 
	 */
	public void discardAuthentication() {
		phase = Phase.IDLE;
		authInProgress = false;
	}

	/**
	 * A failed authentication attempt should call this method.
	 * 
	 * @throws IOException
	 */
	public synchronized void failedAuthentication() {
		failedAuthentication(false, false);
	}

	public synchronized void failedAuthentication(final boolean partial, boolean ignoreFailed)  {

		if(transport==null || !transport.isConnected()) {
			if(Log.isDebugEnabled()) {
				Log.debug("Transport is no longer connected!");
			}
			return;
		}
		
		String[] supported;
		
		supported = transport.getContext().getAuthenticationMechanismFactory().getSupportedMechanisms();

		if(Boolean.getBoolean("maverick.oldMethodsToContinue")) {
			
			failedAuthentication(partial, ignoreFailed, supported);
			
		} else {
			ArrayList<String> tmp = new ArrayList<String>();
			for (int i = 0; i < supported.length; i++) {
				if (!completedAuthentications.contains(supported[i])) {
					tmp.add(supported[i]);
				}
			}
	
			failedAuthentication(partial, ignoreFailed,
					(String[]) tmp.toArray(new String[0]));
		}
	}

	/**
	 * Called by the completeAuthentication method if a partial authentication
	 * success occurred.
	 * 
	 * @param partial
	 *            the authentication succeeded but another authentication is
	 *            required
	 * @param ignoreFailed
	 *            don't count this as a failed authentication
	 * @throws IOException
	 */
	private synchronized void failedAuthentication(final boolean partial,
			final boolean ignoreFailed, final String[] methodsToContinue) {

		if (phase != Phase.METHOD_IN_PROGRESS) {
			transport.disconnect(TransportProtocol.PROTOCOL_ERROR,
					"Unexpected authentication failure");
			return;
		}

	
		final String[] methods;
		if (methodsToContinue == null || methodsToContinue.length == 0) {
			
			methods = transport.getContext().getPolicy(AuthenticationMechanismFactory.class).getSupportedMechanisms();
		} else {
			methods = methodsToContinue;
		}

		fireFailureEvent(partial, ignoreFailed, methodsToContinue);

		if (!currentMethod.equals("none") && !partial) {

			if (!ignoreFailed) {
				failed++;
				getContext().getPolicy(IPPolicy.class).flagAddress(transport.getConnection().getRemoteIPAddress());
			}

			if (failed >= transport.getSshContext().getPolicy(AuthenticationPolicy.class).getMaxAuthentications()) {
				
				transport.disconnect(TransportProtocol.BY_APPLICATION,
						"Too many bad authentication attempts!");
				return;
			}
		}

		authInProgress = false;
		phase = Phase.IDLE;
		
		transport.postMessage(new SshMessage() {
			public boolean writeMessageIntoBuffer(ByteBuffer buf) {
				buf.put((byte) SSH_MSG_USERAUTH_FAILURE);

				String list = createList(methods);

				buf.putInt(list.length());
				buf.put(list.getBytes());
				buf.put((byte) (partial ? 1 : 0));
				return true;
			}

			public void messageSent(Long sequenceNo) {

				if(Log.isDebugEnabled()) {
					Log.debug("Sent SSH_MSG_USERAUTH_FAILURE method="
							+ currentMethod + " availableMethods="
							+ createList(methodsToContinue) + " partial="
							+ partial + " required="
							+ createList(requiredAuthentications));
				}
			}
		});


		
	}

	private void fireFailureEvent(boolean partial, boolean ignoreFailed,
			String[] methodsToContinue) {
		if (!currentMethod.equals("none")) {
			if (!partial) {
				if (!ignoreFailed) {
					EventServiceImplementation
							.getInstance()
							.fireEvent(
									new Event(
											this,
											EventCodes.EVENT_USERAUTH_FAILURE,
											true)
											.addAttribute(
													EventCodes.ATTRIBUTE_CONNECTION,
													transport.getConnection())
											.addAttribute(
													EventCodes.ATTRIBUTE_ATTEMPTED_USERNAME,
													username)
											.addAttribute(
													EventCodes.ATTRIBUTE_AUTHENTICATION_METHODS,
													createList(methodsToContinue))
											.addAttribute(
													EventCodes.ATTRIBUTE_AUTHENTICATION_METHOD,
													currentMethod));
				}

			} else {
				EventServiceImplementation
						.getInstance()
						.fireEvent(
								new Event(this,
										EventCodes.EVENT_USERAUTH_SUCCESS,
										true)
										.addAttribute(
												EventCodes.ATTRIBUTE_CONNECTION,
												transport.getConnection())
										.addAttribute(
												EventCodes.ATTRIBUTE_ATTEMPTED_USERNAME,
												username)
										.addAttribute(
												EventCodes.ATTRIBUTE_AUTHENTICATION_METHODS,
												createList(methodsToContinue))
										.addAttribute(
												EventCodes.ATTRIBUTE_AUTHENTICATION_METHOD,
												currentMethod));
			}
		}
	}

	private String createList(String[] methods) {

		String list = "";
		for (int i = 0; i < methods.length; i++) {
			list += ((i > 0) ? "," : "") + methods[i];
		}
		return list;
	}

	@Override
	public int getIdleTimeoutSeconds() {
		return transport.getContext().getIdleAuthenticationTimeoutSeconds();
	}
	
	@Override
	public boolean idle() {
		transport.disconnect(TransportProtocol.BY_APPLICATION, "Idle unauthenticated connection");
		return true;
	}

	public String getName() {
		return "ssh-userauth";
	}

	public boolean canContinue() {
		return failed <= getContext().getPolicy(AuthenticationPolicy.class).getMaxAuthentications();
	}
	
	public void markFailed() {
		failed++;
	}

	@Override
	public String getIdleLog() {
		return String.format("%d failed authentication attempts", failed);
	}
}
