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
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;

import com.sshtools.common.config.AdaptiveConfiguration;
import com.sshtools.common.events.Event;
import com.sshtools.common.events.EventCodes;
import com.sshtools.common.events.EventServiceImplementation;
import com.sshtools.common.logger.Log;
import com.sshtools.common.permissions.IPPolicy;
import com.sshtools.common.ssh.SshException;
import com.sshtools.common.ssh.components.SshKeyPair;
import com.sshtools.common.sshd.AbstractServerTransport;
import com.sshtools.common.sshd.SshMessage;
import com.sshtools.common.util.ByteArrayReader;
import com.sshtools.common.util.ByteArrayWriter;
import com.sshtools.synergy.nio.ConnectRequestFuture;
import com.sshtools.synergy.nio.SocketConnection;
import com.sshtools.synergy.ssh.ConnectionStateListener;
import com.sshtools.synergy.ssh.ConnectionTaskWrapper;
import com.sshtools.synergy.ssh.Service;
import com.sshtools.synergy.ssh.SshContext;
import com.sshtools.synergy.ssh.TransportProtocol;
import com.sshtools.synergy.ssh.components.SshKeyExchange;

public final class TransportProtocolServer extends TransportProtocol<SshServerContext> implements AbstractServerTransport<SshServerContext> {

	int disconnectReason;
	String disconnectText;
	boolean denyConnection = false;
	private boolean serviceRequested;
	private boolean negotiationLineReceived;
	private boolean proxyDirectiveReceived;
	
	public TransportProtocolServer(SshServerContext sshContext, ConnectRequestFuture connectFuture) throws IOException, SshException {
		super(sshContext, connectFuture);
	}
	
	public SshServerContext getContext() {
		return sshContext;
	}
	
	private void processProxyProtocol(String tmp) throws IOException {
		if (negotiationLineReceived || proxyDirectiveReceived) {
			throw new IOException("PROXY protocol directive must be the first and only PROXY line");
		}
		
		LoadBalancerPolicy policy = getContext().getPolicy(LoadBalancerPolicy.class);
		
		if(!policy.isProxyProtocolEnabled()) {
			throw new IOException("Received PROXY protocol directive but the current policy does not support it");
		}
		
		if(policy.isRestrictedAccess()) {
			String remoteAddress = ((InetSocketAddress)socketConnection.getRemoteAddress()).getAddress().getHostAddress();
			if(!policy.isSupportedIPAddress(remoteAddress)) {
				throw new IOException(String.format("Received PROXY protocol string from unsupported IP address %s", remoteAddress));
			}
			if(Log.isDebugEnabled()) {
				Log.debug("PROXY protocol directive enabled by remote IP adresss {}", remoteAddress);
			}
		}
		
		ProxyDirective directive;
		try {
			directive = parseProxyProtocolLine(tmp);
		} catch (IOException e) {
			throw new IOException("Invalid PROXY protocol directive", e);
		}

		if(!policy.getIPPolicy().checkConnection(directive.sourceAddress, directive.targetAddress)) {
			throw new IOException(String.format("IP addresss is not allowed by Load Balancer IP Policy remoteAddress=%s localAddress=%s", 
					directive.sourceAddress,
					directive.targetAddress));
		}
		con.setRemoteAddress(new InetSocketAddress(directive.sourceAddress, directive.sourcePort));
		con.setLocalAddress(new InetSocketAddress(directive.targetAddress, directive.targetPort));
		proxyDirectiveReceived = true;
	}

	@Override
	protected void processNegotiationString(String value) throws IOException {
		boolean startsProxy = value.startsWith("PROXY");
		if(startsProxy) {
			processProxyProtocol(value);
		} else if (!negotiationLineReceived) {
			negotiationLineReceived = true;
		}
		if (startsProxy) {
			negotiationLineReceived = true;
		}
	}

	static ProxyDirective parseProxyProtocolLine(String value) throws IOException {
		String[] elements = value.split(" ", -1);
		if (elements.length != 6 || !"PROXY".equals(elements[0]) ||
				!("TCP4".equals(elements[1]) || "TCP6".equals(elements[1]))) {
			throw new IOException("Malformed PROXY TCP4/TCP6 directive");
		}
		boolean ipv4 = "TCP4".equals(elements[1]);
		if (!isLiteralAddress(elements[2], ipv4) || !isLiteralAddress(elements[3], ipv4)) {
			throw new IOException("PROXY address does not match its declared family");
		}
		int sourcePort = parseProxyPort(elements[4]);
		int targetPort = parseProxyPort(elements[5]);
		return new ProxyDirective(InetAddress.getByName(elements[2]), sourcePort,
				InetAddress.getByName(elements[3]), targetPort);
	}

	private static boolean isLiteralAddress(String value, boolean ipv4) {
		for (char c : value.toCharArray()) {
			if (ipv4 ? !(Character.isDigit(c) || c == '.') :
					!(Character.digit(c, 16) >= 0 || c == ':' || c == '.')) {
				return false;
			}
		}
		try {
			InetAddress address = InetAddress.getByName(value);
			return ipv4 ? address instanceof Inet4Address : address instanceof Inet6Address;
		} catch (IOException e) {
			return false;
		}
	}

	private static int parseProxyPort(String value) throws IOException {
		if (value.isEmpty() || !value.chars().allMatch(Character::isDigit)) {
			throw new IOException("Invalid PROXY port");
		}
		try {
			int port = Integer.parseInt(value);
			if (port < 0 || port > 65535) {
				throw new IOException("PROXY port out of range");
			}
			return port;
		} catch (NumberFormatException e) {
			throw new IOException("PROXY port out of range", e);
		}
	}

	static final class ProxyDirective {
		final InetAddress sourceAddress;
		final int sourcePort;
		final InetAddress targetAddress;
		final int targetPort;

		ProxyDirective(InetAddress sourceAddress, int sourcePort,
				InetAddress targetAddress, int targetPort) {
			this.sourceAddress = sourceAddress;
			this.sourcePort = sourcePort;
			this.targetAddress = targetAddress;
			this.targetPort = targetPort;
		}
	}
	
	@Override
	protected boolean canConnect(SocketConnection connection) {

		boolean canConnect = sshContext.getPolicy(IPPolicy.class).checkConnection(
				((InetSocketAddress)connection.getRemoteAddress()).getAddress(),
				((InetSocketAddress)connection.getLocalAddress()).getAddress());

		if(Log.isDebugEnabled()) {
			Log.debug("IP policy has " + (canConnect ? "authorized" : "denied") + " access to "
					+ ((InetSocketAddress) connection.getRemoteAddress()).getAddress());
		}

		if (!canConnect) {
			return false;
		}
		synchronized (lock) {

			Integer numberOfConnections = sshContext.getConnectionManager().getNumberOfConnections();

			if (sshContext.getEngine().getContext().getMaximumConnections() > -1) {

				if (numberOfConnections.intValue() >= sshContext.getEngine().getContext().getMaximumConnections()) {
					denyConnection = true;
					disconnectText = sshContext.getEngine().getContext().getTooManyConnectionsText();
					disconnectReason = TransportProtocol.TOO_MANY_CONNECTIONS;

					if (!sshContext.isEnsureGracefulDisconnect()) {
						fireTooManyConnectionsDisconnectEvent(numberOfConnections);
						if(Log.isDebugEnabled())
							Log.debug("Denying connection.. too many users currently online");
						connection.closeConnection();
						return false;
					}

					/**
					 * Fix disconnect event when using getAllowedDeniedKEX() ==
					 * true
					 */
					sessionIdentifier = new byte[] {};
				}
			}
		}

		return true;
	}

	@Override
	protected void initializeKeyExchange(SshKeyExchange<SshServerContext> keyExchange, boolean firstPacketFollows,
			boolean useFirstPacket) throws IOException, SshException {

		SshKeyPair pair = getContext().getHostKey(publicKey);
		hostKey = pair.getPublicKey();
		keyExchange.init(this, remoteIdentification.toString().trim(), localIdentification.trim(), remotekex, localkex,
				pair.getPrivateKey(), pair.getPublicKey(), firstPacketFollows, useFirstPacket);

	}
	
	protected void onKeyExchangeInit() throws SshException {
		
		if(getContext().isForceServerPreferences()) {
			/**
			 * Reconfigure before sending kex init to ensure we only
			 * support the strongest algorithms of the client
			 */
			getContext().supportedKeyExchanges().removeAllBut(
					getContext().supportedKeyExchanges().selectStrongestComponent(getRemoteKeyExchanges()));
			getContext().supportedPublicKeys().removeAllBut(
					getContext().supportedPublicKeys().selectStrongestComponent(getRemotePublicKeys()));
			
			String strongestCipherCS = getContext().supportedCiphersCS().selectStrongestComponent(getRemoteCiphersCS());
			String strongestCipherSC = getContext().supportedCiphersSC().selectStrongestComponent(getRemoteCiphersSC());

			getContext().supportedCiphersCS().removeAllBut(strongestCipherCS);
			getContext().supportedCiphersSC().removeAllBut(strongestCipherSC);
			
			if (!usesIntegratedMac(strongestCipherCS, true)) {
				getContext().supportedMacsCS().removeAllBut(
						getContext().supportedMacsCS().selectStrongestComponent(getRemoteMacsCS()));
			}
			if (!usesIntegratedMac(strongestCipherSC, false)) {
				getContext().supportedMacsSC().removeAllBut(
						getContext().supportedMacsSC().selectStrongestComponent(getRemoteMacsSC()));
			}
		}
	}
	
	protected void onKeyExchangeComplete() {
		if(hasExtensionCapability && enableExtensionCapability) {
			sendExtensionInfo();
		}
	}
	
	private void sendExtensionInfo() {

		if(config.getBoolean(AdaptiveConfiguration.DISABLE_EXTENSION_INFO, false, con.getRemoteIPAddress(), AdaptiveConfiguration.getIdent(con.getRemoteIdentification()))) {
			return;
		}
	
		final ByteArrayWriter msg = new ByteArrayWriter();
		
		try {
			msg.writeInt(1);
			msg.writeString("server-sig-algs");
			if(getContext().isSHA1SignaturesSupported()) {
				msg.writeString(getContext().supportedPublicKeys().list(""));
			} else {
				msg.writeString(getContext().supportedPublicKeys().list("", SshContext.PUBLIC_KEY_SSHRSA));
			}
			
			postMessage(new SshMessage() {
				public boolean writeMessageIntoBuffer(ByteBuffer buf) {
					buf.put((byte) TransportProtocol.SSH_MSG_EXT_INFO);
					buf.put(msg.toByteArray());
					return true;
				}

				public void messageSent(Long sequenceNo) {

					if (Log.isDebugEnabled()) {
						Log.debug("Sent SSH_MSG_EXT_INFO");
					}	
				}
			});
		} catch (IOException e) {
			throw new IllegalStateException(e.getMessage(), e);
		} finally {
			try {
				msg.close();
			} catch (IOException e) {
			}
		}
	}

	protected void keyExchangeInitialized() {
		if (denyConnection) {
			fireTooManyConnectionsDisconnectEvent(sshContext.getConnectionManager().getNumberOfConnections());
			disconnect(disconnectReason, disconnectText);
		}
	}

	@Override
	protected boolean canSendKeyExchangeInit() {
		return !getContext().isForceServerPreferences();
	}
	
	@Override
	protected void onNewKeysReceived() {
		generateNewKeysServerIn();
	}

	@Override
	protected boolean processTransportMessage(int msgId, byte[] msg) throws IOException {

		switch (msg[0]) {
		case SSH_MSG_SERVICE_REQUEST: {
			if(Log.isDebugEnabled())
				Log.debug("Processing SSH_MSG_SERVICE_REQUEST");
			startService(msg);
			return true;
		}
		default: {
			return false;
		}
		}
	}

	/**
	 * Request that the remote server starts a transport protocol service.
	 * 
	 * @param servicename
	 * @throws IOException
	 */
	void startService(byte[] msg) throws IOException {
		if (serviceRequested || activeService != null) {
			disconnect(PROTOCOL_ERROR,
					"Duplicate or out-of-sequence SSH_MSG_SERVICE_REQUEST");
			return;
		}
		serviceRequested = true;

		ByteArrayReader bar = new ByteArrayReader(msg);

		try {
			bar.skip(1);

			final String servicename = bar.readString();

			// Do we allow this service?
			if (servicename.equals("ssh-userauth")) {

				// Set the current service to the authentication protocol
				activeService = new AuthenticationProtocolServer(this);

				final byte[] serviceNameBytes = getBytes(servicename, CHARSET_ENCODING);
				// Inform the client that we have accepted the service
				postMessage(new SshMessage() {

					public boolean writeMessageIntoBuffer(ByteBuffer buf) {
						buf.put((byte) SSH_MSG_SERVICE_ACCEPT);
						buf.putInt(serviceNameBytes.length);
						buf.put(serviceNameBytes);
						return true;
					}

					public void messageSent(Long sequenceNo) throws SshException {
						if(Log.isDebugEnabled())
							Log.debug("Sent SSH_MSG_SERVICE_ACCEPT");
						activeService.start();
					}
				});

			} else {
				disconnect(SERVICE_NOT_AVAILABLE, servicename + " is not a valid service.");
			}
		} finally {
			bar.close();
		}

	}

	void startService(Service activeService) throws SshException {

		if (this.activeService == null) {
			throw new SshException("Connection protocol started before authentication service",
					SshException.PROTOCOL_VIOLATION);
		}
		this.activeService.stop();
		this.activeService = activeService;
		activeService.start();

	}

	@Override
	protected void onNewKeysSent() {
		generateNewKeysServerOut();
	}

	@Override
	protected void disconnected() {
		for (ConnectionStateListener stateListener : getContext().getStateListeners()) {
			stateListener.disconnected(getContext().getConnectionManager().getConnectionById(getUUID()));
		}
	}

	@Override
	protected void onConnected() {
		this.con = getContext().getConnectionManager().registerTransport(this, getContext());
		getConnectFuture().connected(this, con);
		addTask(EVENTS, new ConnectionTaskWrapper(getConnection(), new Runnable() {
			public void run() {
				for(ServerConnectionStateListener listener : getContext().getStateListeners()) {
					listener.connected(con);
				}
			}
		}));
	}

	@Override
	protected void onDisconnected() {
		getContext().getConnectionManager().unregisterTransport(this);
	}

	private void fireTooManyConnectionsDisconnectEvent(Integer numberOfConnections) {
		EventServiceImplementation.getInstance()
				.fireEvent((new Event(this, EventCodes.EVENT_REACHED_CONNECTION_LIMIT, false))
						.addAttribute(EventCodes.ATTRIBUTE_CONNECTION, con).addAttribute(
								EventCodes.ATTRIBUTE_NUMBER_OF_CONNECTIONS,
								String.valueOf(numberOfConnections.intValue())));

	}
	
	public String getName() {
		return "transport-server";
	}
	
//	@Override
//	protected SocketAddress getConnectionAddress() {
//		return getRemoteAddress();
//	}

	@Override
	public void startService(com.sshtools.common.sshd.Service<SshServerContext> service) {
		
	}

	@Override
	protected String getExtensionNegotiationString() {
		return "ext-info-s";
	}

	@Override
	protected boolean isExtensionNegotiationSupported() {
		return false;
	}

	@Override
	protected boolean isServerMode() {
		return true;
	}

}
