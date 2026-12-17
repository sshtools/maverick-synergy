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
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;

import com.sshtools.common.config.AdaptiveConfiguration;
import com.sshtools.common.knownhosts.HostKeyVerification;
import com.sshtools.common.knownhosts.NoOpKnownHosts;
import com.sshtools.common.logger.Log;
import com.sshtools.common.ssh.SecurityLevel;
import com.sshtools.common.ssh.SshException;
import com.sshtools.common.ssh.components.ComponentFactory;
import com.sshtools.common.ssh.components.ComponentManager;
import com.sshtools.common.ssh.components.jce.JCEComponentManager;
import com.sshtools.synergy.nio.ConnectRequestFuture;
import com.sshtools.synergy.nio.DefaultSocketConnectionFactory;
import com.sshtools.synergy.nio.ProtocolEngine;
import com.sshtools.synergy.nio.SocketConnectionFactory;
import com.sshtools.synergy.nio.SshEngine;
import com.sshtools.synergy.nio.SshEngineContext;
import com.sshtools.synergy.ssh.ChannelFactory;
import com.sshtools.synergy.ssh.ConnectionManager;
import com.sshtools.synergy.ssh.ForwardingFactory;
import com.sshtools.synergy.ssh.ForwardingManager;
import com.sshtools.synergy.ssh.GlobalRequestHandler;
import com.sshtools.synergy.ssh.RemoteForwardRequestHandler;
import com.sshtools.synergy.ssh.SshContext;
import com.sshtools.synergy.ssh.components.SshKeyExchange;

/**
 * Holds the configuration for an SSH connection.
 */
public class SshClientContext extends SshContext {
	
	@Deprecated
	List<ClientAuthenticator> authenticators = new ArrayList<ClientAuthenticator>();

	BannerDisplay bannerDisplay;

	String username;

	protected TransportProtocolClient transport;
	
	Collection<ClientStateListener> stateListeners = new ArrayList<ClientStateListener>();
	
	int subsystemCacheSize = 65535 * 10;
	int kexes = 0;
	
	ChannelFactory<SshClientContext> channelFactory = new DefaultClientChannelFactory();
	
	Map<String, GlobalRequestHandler<SshClientContext>> globalRequestHandlers = Collections
			.synchronizedMap(new HashMap<String, GlobalRequestHandler<SshClientContext>>());

	SocketConnectionFactory socketConnectionFactory = new DefaultSocketConnectionFactory();
	LegacyAuthenticationProtocolClient authenticationClient; 
	
	private HostKeyVerification hkv = new NoOpKnownHosts();
	
	ForwardingManager<SshClientContext> forwardingManager;
	ConnectionManager<SshClientContext> connectionManager;
	
	static ConnectionManager<SshClientContext> defaultConnectionManager 
				= new ConnectionManager<SshClientContext>("client");
	
	private boolean preferKeyboardInteractiveOverPassword = true;

	private AuthenticationService authenticationService;

	private boolean useAuthenticationService;

	private boolean useLegacyAuthentication;
	private boolean skipNoneAuthentication;
	
	private static ComponentFactory<SshKeyExchange<SshClientContext>> verifiedKeyExchanges;
	
	public SshClientContext() throws IOException, SshException {
		this(SecurityLevel.WEAK);
	}
	
	public SshClientContext(SshEngine daemon, ComponentManager componentManager, SecurityLevel securityLevel) throws IOException, SshException {
		super(componentManager, securityLevel);
		this.daemon = daemon;

		forwardingManager = new ForwardingManager<>();
		ServiceLoader.load(ClientForwardingFactory.class).forEach(forwardingManager::addForwardingFactory);
		ServiceLoader.load(RemoteForwardRequestHandler.class).forEach(forwardingManager::addRemoteForwardRequestHandler);

		configureContext(AdaptiveConfiguration.getConfiguration(getConfigName()));
	}
	
	public SshClientContext(SshEngine daemon) throws IOException, SshException {
		this(daemon, ComponentManager.getDefaultInstance(), SecurityLevel.WEAK);
	}
	
	public SshClientContext(SshEngine daemon, SecurityLevel securityLevel) throws IOException, SshException {
		this(daemon, ComponentManager.getDefaultInstance(), securityLevel);
	}
	
	public SshClientContext(SecurityLevel securityLevel) throws IOException, SshException {
		this(SshEngine.getDefaultInstance(), securityLevel);
	}

	public ProtocolEngine createEngine(ConnectRequestFuture connectFuture) throws IOException, SshException {
		return transport = new TransportProtocolClient(this, connectFuture);
	}
	
	public final SshEngine getEngine() {
		return daemon;
	}
	
	/**
	 * Set the username for this connection.
	 * @param username
	 */
	public SshClientContext setUsername(String username) {
		this.username = username;
		return this;
	}
	
	/**
	 * Get the username of this connection.
	 * @return
	 */
	public String getUsername() {
		return username;
	}

	public SshClientContext addStateListener(ClientStateListener stateListener) {
		this.stateListeners.add(stateListener);
		return this;
	}

	public Collection<ClientStateListener> getStateListeners() {
		return stateListeners;
	}
	
	/**
	 * Get the forwarding manager. If a customer forwarding manager has not been set,
	 * the default will be created (and cached) using all {@link ForwardingFactory} and
	 * {@link RemoteForwardRequestHandler} implementations that have declared themselves
	 * available via {@link ServiceLoader}.
	 * <p>
	 * This behaviour has changed from version 3.1.0, which used to return a static
	 * default instance. However, forwarding managers are not immutable, and it was too easy
	 * to accidentally affect global behaviour.
	 * 
	 * @return  forwarding manager
	 */
	@Override
	public ForwardingManager<SshClientContext> getForwardingManager() {
		return forwardingManager;
	}
	
	public SshClientContext setForwardingManager(ForwardingManager<SshClientContext> forwardingManager) {
		this.forwardingManager = forwardingManager;
		return this;
	}
	
	public void keysExchanged(boolean first) {
		kexes++;
		if(first) {
			if(useAuthenticationService) {
				getAuthenticationService();
			}
			else {
				getAuthenticationClient();
			}
		}
	}

	/**
	 * Deprecated. There should be no need to access the authentication client 
	 * directly. Use {@link SshClientBuilder#addAuthenticators(ClientAuthenticator...))} instead
	 * or {@link SshClient#authenticate(ClientAuthenticator)} and variants to perform authentication.
	 * Once this method is called the deprecated {@link LegacyAuthenticationProtocolClient} will be created 
	 * and started and used for all authentication requests.
	 * 
	 * @return authentication client, or null if no keys have been exchanged
	 */
	@Deprecated(since="3.2.2", forRemoval=true)
	public LegacyAuthenticationProtocolClient getAuthenticationClient() {
		if(kexes == 0) {
			return null;
		}
		useLegacyAuthentication();
		if(authenticationService != null) {
			throw new IllegalStateException("Cannot get deprecated authentication client after the new authentication service has been created");
		}
		if(authenticationClient == null) {
			transport.startService(authenticationClient = new LegacyAuthenticationProtocolClient(
					transport,
					SshClientContext.this,
					username));
		}
		return authenticationClient;
	}
	
	AuthenticationService getAuthenticationService() {
		if(kexes == 0) {
			throw new IllegalStateException("Cannot get authentication service until after the first key exchange has completed");
		}
		useAuthenticationService();
		if(authenticationClient != null) {
			throw new IllegalStateException("Cannot get authentication service after the deprecated authentication client has been created");
		}
		if(authenticationService == null) {
			transport.startService(authenticationService = new AuthenticationService(
					transport,
					SshClientContext.this,
					username));
		}
		return authenticationService;
	}
	
	@SuppressWarnings("unchecked")
	protected synchronized void configureKeyExchanges() {
		
		synchronized (kexLock) {
			if(Objects.nonNull(verifiedKeyExchanges)) {
				keyExchanges = (ComponentFactory<SshKeyExchange<? extends SshContext>>)verifiedKeyExchanges.clone();
				return;
			}
			
			if(Log.isInfoEnabled()) {
				Log.info("Initializing client key exchanges");
			}
			
			verifiedKeyExchanges = new ComponentFactory<SshKeyExchange<SshClientContext>>(componentManager);
			for(var kex : ServiceLoader.load(SshKeyExchangeClientFactory.class, 
					JCEComponentManager.getDefaultInstance().getClassLoader())) {
				if(testClientKeyExchangeAlgorithm(kex))
					verifiedKeyExchanges.add(kex);
			}
			
			keyExchanges = (ComponentFactory<SshKeyExchange<? extends SshContext>>)verifiedKeyExchanges.clone();
		}
	}

	public boolean testClientKeyExchangeAlgorithm(SshKeyExchangeClientFactory<? extends SshKeyExchangeClient> cls) {
		var name  = cls.getKeys() [0];
		
		SshKeyExchange<? extends SshContext> c = null;
		try {

			c = cls.create();

			if (!JCEComponentManager.getDefaultInstance().supportedDigests().contains(c.getHashAlgorithm()))
				throw new Exception("Hash algorithm " + c.getHashAlgorithm() + " is not supported");

			c.test();
			
		} catch (Exception e) {
			if(Log.isInfoEnabled())
				Log.info("   " + name + " (client) will not be supported: " + e.getMessage());
			return false;
		} catch (Throwable e) {
			// a null pointer exception will be caught at the end of the keyex
			// call when transport.sendmessage is called, at this point the
			// algorithm has not thrown an exception so we ignore this excpected
			// exception.
		}

		if(Log.isInfoEnabled())
			Log.info("   " + name + " (client) will be supported using JCE Provider "
					+ c.getProvider());

		return true;
	}

	public String getSupportedPublicKeys() {
		return listPublicKeys(supportedPublicKeys().toArray());
	}

	@Override
	public ComponentFactory<SshKeyExchange<?>> supportedKeyExchanges() {
		return keyExchanges;
	}

	@Override
	public String getPreferredPublicKey() {
		return prefPublicKey;
	}
	

	public void setPreferredPublicKey(String prefPublicKey) {
		this.prefPublicKey = prefPublicKey;
	}

	@Override
	public ConnectionManager<SshClientContext> getConnectionManager() {
		return connectionManager == null ? defaultConnectionManager : connectionManager;
	}

	public SshClientContext setConnectionManager(
			ConnectionManager<SshClientContext> connectionManager) {
		this.connectionManager = connectionManager;
		return this;
	}

	@Deprecated
	public SshClientContext addAuthenticator(ClientAuthenticator auth) {
		authenticators.add(auth);
		return this;
	}

	@Deprecated
	public List<ClientAuthenticator> getAuthenticators() {
		return authenticators;
	}

	public BannerDisplay getBannerDisplay() {
		return bannerDisplay;
	}

	public SshClientContext setBannerDisplay(BannerDisplay bannerDisplay) {
		this.bannerDisplay = bannerDisplay;
		return this;
	}

	public int getSubsystemCacheSize() {
		return subsystemCacheSize;
	}
	
	public SshClientContext setSubsystemCacheSize(int subsystemCacheSize) {
		this.subsystemCacheSize = subsystemCacheSize;
		return this;
	}

	@Override
	public ChannelFactory<SshClientContext> getChannelFactory() {
		return channelFactory;
	}

	public void setChannelFactory(ChannelFactory<SshClientContext> channelFactory) {
		this.channelFactory = channelFactory;
	}

	@Override
	public SshEngineContext getDaemonContext() {
		return daemon.getContext();
	}

	public SshClientContext addGlobalRequestHandler(GlobalRequestHandler<SshClientContext> handler) {
		for (int i = 0; i < handler.supportedRequests().length; i++) {
			globalRequestHandlers.put(handler.supportedRequests()[i], handler);
		}
		return this;
	}

	@Override
	public GlobalRequestHandler<SshClientContext> getGlobalRequestHandler(String name) {
		return globalRequestHandlers.get(name);
	}

	@Override
	public SocketConnectionFactory getSocketConnectionFactory() {
		return socketConnectionFactory;
	}

	public HostKeyVerification getHostKeyVerification() {
		return hkv;
	}

	public SshClientContext setHostKeyVerification(HostKeyVerification  hkv) {
		this.hkv = Objects.requireNonNull(hkv, "HostKeyVerification must not be null");
		return this;
	}

//	public AbstractRequestFuture authenticate(Connection<?> con, PasswordAuthenticator authenticator) throws IOException, SshException {
//
//		if(transport==null) {
//			throw new IllegalStateException("You cannot call authenticate until the connection has been established");
//		}
//		
//		if(!(transport.getActiveService() instanceof LegacyAuthenticationProtocolClient)) {
//			throw new IllegalStateException("You cannot call authenticate until the connection has been established");
//		}
//		
//		((LegacyAuthenticationProtocolClient) transport.getActiveService()).addAuthentication(authenticator);
//		return authenticator;
//	}

	/** @return whether the initial SSH "none" authentication probe is disabled */
	public boolean isSkipNoneAuthentication() {
		return skipNoneAuthentication;
	}

	/**
	 * Set before connecting to start directly with the first configured method.
	 * By default the client sends "none" to discover supported methods and allow
	 * servers that require no authentication to accept the connection.
	 * @param skip true to omit the probe and start with an unknown method list
	 */
	public void setSkipNoneAuthentication(boolean skip) {
		skipNoneAuthentication = skip;
	}

	public boolean getPreferKeyboardInteractiveOverPassword() {
		return preferKeyboardInteractiveOverPassword;
	}

	public void setPreferKeyboardInteractiveOverPassword(boolean preferKeyboardInteractiveOverPassword) {
		this.preferKeyboardInteractiveOverPassword = preferKeyboardInteractiveOverPassword;
	}

	/**
	 * Applies settings from the given {@link AdaptiveConfiguration} to this context,
	 * using the current context field values as defaults wherever the configuration
	 * does not specify an override. Called automatically during construction.
	 */
	public void configureContext(AdaptiveConfiguration config) throws IOException, SshException {
		// Software version / ident string
		setSoftwareVersionComments(
				config.getProperty(AdaptiveConfiguration.SOFTWARE_VERSION, getSoftwareVersionComments()));

		// Idle / keep-alive
		setIdleConnectionTimeoutSeconds(
				config.getInt(AdaptiveConfiguration.IDLE_CONNECTION_TIMEOUT, getIdleConnectionTimeoutSeconds()));
		setIdleAuthenticationTimeoutSeconds(
				config.getInt(AdaptiveConfiguration.IDLE_AUTHENTICATION_TIMEOUT, getIdleAuthenticationTimeoutSeconds()));
		setKeepAliveInterval(
				config.getInt(AdaptiveConfiguration.KEEP_ALIVE_INTERVAL, getKeepAliveInterval()));
		setKeepAliveDataMaxLength(
				config.getInt(AdaptiveConfiguration.KEEP_ALIVE_DATA_MAX_LENGTH, getKeepAliveDataMaxLength()));
		setSendIgnorePacketOnIdle(
				config.getBoolean(AdaptiveConfiguration.SEND_IGNORE_ON_IDLE, isSendIgnorePacketOnIdle()));

		// Transport / packet
		setMaximumPacketLength(
				config.getInt(AdaptiveConfiguration.MAX_PACKET_LENGTH, getMaximumPacketLength()));

		// Rekey thresholds
		setKeyExchangeTransferLimit(
				config.getLong(AdaptiveConfiguration.MAX_NUM_BYTES_BEFORE_REKEY, getKeyExchangeTransferLimit()));
		setKeyExchangePacketLimit(
				config.getInt(AdaptiveConfiguration.MAX_NUM_PACKETS_BEFORE_REKEY, (int) getKeyExchangePacketLimit()));

		// DH group sizes (SshClientContext uses parent SshContext fields directly)
		setMinDHGroupExchangeKeySize(
				config.getInt(AdaptiveConfiguration.MIN_DH_GROUP_SIZE, getMinDHGroupExchangeKeySize()));
		setPreferredDHGroupExchangeKeySize(
				config.getInt(AdaptiveConfiguration.PREFERRED_DH_GROUP_SIZE, getPreferredDHGroupExchangeKeySize()));
		setMaxDHGroupExchangeKeySize(
				config.getInt(AdaptiveConfiguration.MAX_DH_GROUP_SIZE, getMaxDHGroupExchangeKeySize()));

		// Session / channel
		setChannelLimit(
				config.getInt(AdaptiveConfiguration.CHANNEL_LIMIT, getChannelLimit()));

		// Signature options
		setSHA1SignaturesSupported(
				config.getBoolean(AdaptiveConfiguration.SHA1_SIGNATURES_SUPPORTED, isSHA1SignaturesSupported()));

		// Compression
		setCompressionLevel(
				config.getInt(AdaptiveConfiguration.COMPRESSION_LEVEL, getCompressionLevel()));

		// Algorithm preference order (absent = keep context defaults)
		String ciphers = config.getProperty(AdaptiveConfiguration.CIPHERS, null);
		if (ciphers != null) {
			var arr = ciphers.split("\\s*,\\s*");
			setPreferredCipherCS(arr);
			setPreferredCipherSC(arr);
		}
		String macs = config.getProperty(AdaptiveConfiguration.MACS, null);
		if (macs != null) {
			var arr = macs.split("\\s*,\\s*");
			setPreferredMacCS(arr);
			setPreferredMacSC(arr);
		}
		String kex = config.getProperty(AdaptiveConfiguration.KEY_EXCHANGE, null);
		if (kex != null) {
			setPreferredKeyExchange(kex.split("\\s*,\\s*"));
		}
		String compressions = config.getProperty(AdaptiveConfiguration.COMPRESSION, null);
		if (compressions != null) {
			String first = compressions.split("\\s*,\\s*")[0];
			setPreferredCompressionCS(first);
			setPreferredCompressionSC(first);
		}

		// Client-specific
		setPreferKeyboardInteractiveOverPassword(
				config.getBoolean(AdaptiveConfiguration.PREFER_KEYBOARD_INTERACTIVE, getPreferKeyboardInteractiveOverPassword()));
	}

	@Override
	protected String getConfigName() {
		return System.getProperty("maverick.configName", "ssh.cfg");
	}

	void useAuthenticationService() {
		if(useLegacyAuthentication) {
			throw new IllegalStateException("Cannot use the new authentication service after the deprecated authentication client has been created");
		}
		useAuthenticationService = true;
	}
	
	void useLegacyAuthentication() {
		if(useAuthenticationService) {
			throw new IllegalStateException("Cannot use the deprecated authentication client after the new authentication service has been created");
		}
		useLegacyAuthentication = true;
	}

}
