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

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.ServiceLoader;

import com.sshtools.common.auth.AuthenticationMechanismFactory;
import com.sshtools.common.auth.Authenticator;
import com.sshtools.common.command.ExecutableCommand.ExecutableCommandFactory;
import com.sshtools.common.files.AbstractFileFactory;
import com.sshtools.common.files.direct.NioFileFactory.NioFileFactoryBuilder;
import com.sshtools.common.forwarding.ForwardingPolicy;
import com.sshtools.common.logger.Log;
import com.sshtools.common.permissions.IPPolicy;
import com.sshtools.common.permissions.PermissionDeniedException;
import com.sshtools.common.policy.FileFactory;
import com.sshtools.common.policy.FileSystemPolicy;
import com.sshtools.common.publickey.InvalidPassphraseException;
import com.sshtools.common.publickey.SshKeyPairGenerator;
import com.sshtools.common.publickey.SshKeyUtils;
import com.sshtools.common.scp.ScpCommand;
import com.sshtools.common.ssh.AbstractRequestFuture;
import com.sshtools.common.ssh.SecurityLevel;
import com.sshtools.common.ssh.SshConnection;
import com.sshtools.common.ssh.SshException;
import com.sshtools.common.ssh.components.SshKeyPair;
import com.sshtools.common.ssh.components.jce.JCEComponentManager;
import com.sshtools.synergy.nio.ConnectRequestFuture;
import com.sshtools.synergy.nio.ProtocolContext;
import com.sshtools.synergy.nio.ProtocolContextFactory;
import com.sshtools.synergy.nio.SshEngine;
import com.sshtools.synergy.nio.SshEngineContext;
import com.sshtools.synergy.nio.SshEngineListenerAdapter;
import com.sshtools.synergy.ssh.ChannelFactory;
import com.sshtools.synergy.ssh.GlobalRequestHandler;

public abstract class AbstractSshServer implements Closeable {

	SshEngine engine = new SshEngine();
	InetAddress addressToBind;
	int port;
	boolean enableScp;
	ServerShutdownFuture shutdownFuture = new ServerShutdownFuture();
	List<Object> defaultPolicies = new ArrayList<>();
	Collection<SshKeyPair> hostKeys = new ArrayList<>();
	Collection<SshKeyPair> futureHostKeys = new ArrayList<>();
	Collection<Authenticator> providers = new ArrayList<>();
	Collection<Authenticator> defaultProviders = 
			Collections.unmodifiableCollection(
					Arrays.asList(new NoOpPasswordAuthenticator(),
							new NoOpPublicKeyAuthenticator()));
	
	protected FileFactory fileFactory = new FileFactory() {
		@Override
		public AbstractFileFactory<?> getFileFactory(SshConnection con) throws IOException, PermissionDeniedException {
			return NioFileFactoryBuilder.create().withHome(new File("HOME")).build();
		}	
	};
	
	ForwardingPolicy forwardingPolicy = new ForwardingPolicy();
	
	ChannelFactory<SshServerContext> channelFactory; 
	List<GlobalRequestHandler<SshServerContext>> globalRequestHandlers = new ArrayList<>();
	File confFolder = new File(".");
	IPPolicy ipPolicy = new IPPolicy();
	SecurityLevel securityLevel = SecurityLevel.STRONG;
	
	protected AbstractSshServer() {
	}
	
	public AbstractSshServer(int port) throws UnknownHostException {
		this("::", port);
	}
	
	public AbstractSshServer(String addressToBind, int port) throws UnknownHostException {
		this(InetAddress.getByName(addressToBind), port);
	}
	
	public AbstractSshServer(InetAddress addressToBind, int port) {
		this.addressToBind = addressToBind;
		this.port = port;
		JCEComponentManager.getDefaultInstance();
	}
	
	public ProtocolContextFactory<?> getDefaultContextFactory() {
		return new ProtocolContextFactory<SshServerContext>() {
			@Override
			public SshServerContext createContext(SshEngineContext daemonContext, SocketChannel sc) throws IOException, SshException {
				return AbstractSshServer.this.createServerContext(daemonContext, sc);
			}
		};
	}
	
	public void setConfigFolder(File confFolder) {
		this.confFolder = confFolder;
	}
	
	public void start() throws IOException {
		start(false);
	}
	
	public void setSecurityLevel(SecurityLevel securityLevel) {
		this.securityLevel = securityLevel;
	}
	
	public SecurityLevel getSecurityLevel() {
		return securityLevel;
	}
	
	public void addInterface(String addressToBind, int portToBind) throws IOException {
		engine.getContext().addListeningInterface(addressToBind, portToBind, getDefaultContextFactory(), true);
	}
	
	public void addInterface(String addressToBind, int portToBind, ProtocolContextFactory<?> contextFactory) throws IOException {
		engine.getContext().addListeningInterface(addressToBind, portToBind, contextFactory, true);
	}
	
	public void removeInterface(String addressToBind, int portToBind) throws UnknownHostException {
		engine.getContext().removeListeningInterface(addressToBind, portToBind);
	}
	
	public void addGlobalRequestHandler(GlobalRequestHandler<SshServerContext> handler) {
		globalRequestHandlers.add(handler);
	}
	
	public void start(boolean requireListeningInterface) throws IOException {
		
		beforeStart();
		
		engine.setStartupRequiresListeningInterfaces(requireListeningInterface);
		
		if(!engine.startup()) {
			throw new IOException("Server failed to start");
		}
		if(!Objects.isNull(addressToBind)) {
			this.port = engine.getContext().addListeningInterface(addressToBind, port, getDefaultContextFactory(), true).getActualPort();
		} else if(engine.getContext().getListeningInterfaces().length > 0){
			this.port = engine.getContext().getListeningInterfaces()[0].getActualPort();
		}
		
		if(Log.isInfoEnabled()) {
			Log.info("Listening on port {}", this.port);
		}

		engine.addListener(new SshEngineListenerAdapter() {

			@Override
			public void shutdown(SshEngine engine) {
				shutdownFuture.stop();
			}
			
		});
		afterStart();
	}
	
	public boolean isRunning() {
		return engine.isStarted();
	}
	
	public void stop() {
		engine.shutdownNow(false, 0L);
		engine.getContext().removeInterfaces();
	}
	
	public void stop(boolean graceful, long timeout) {
		engine.shutdownNow(graceful, timeout);
	}

	/**
	 * Open an in-memory virtual SSH connection from the given client context to
	 * this server.  No OS socket is created; both sides are wired together
	 * through a pair of {@link com.sshtools.synergy.nio.VirtualSelectableChannel}s.
	 * <p>
	 * The server must already be started before calling this method.
	 *
	 * @param clientCtx the client-side protocol context (typically an
	 *                  {@code SshClientContext} obtained from the SSH client API)
	 * @return a {@link ConnectRequestFuture} that completes once the SSH handshake
	 *         succeeds (or fails)
	 * @throws IOException   if the virtual thread pool or context cannot be created
	 * @throws SshException  if the protocol engine cannot be initialised
	 */
	public ConnectRequestFuture acceptVirtualConnection(ProtocolContext clientCtx)
			throws IOException, SshException {
		SshServerContext serverCtx = createServerContext(engine.getContext(), null);
		return engine.connectVirtual(clientCtx, serverCtx);
	}
	
	public void addHostKeys(Collection<SshKeyPair> hostKeys) {
		this.hostKeys.addAll(hostKeys);
	}
	
	public void addHostKeys(SshKeyPair... hostKeys) {
		addHostKeys(Arrays.asList(hostKeys));
	}
	
	public void addHostKey(SshKeyPair key) {
		this.hostKeys.add(key);
	}

	public void addFutureHostKeys(Collection<SshKeyPair> futureHostKeys) {
		this.futureHostKeys.addAll(futureHostKeys);
	}

	public void addFutureHostKeys(SshKeyPair... futureHostKeys) {
		addFutureHostKeys(Arrays.asList(futureHostKeys));
	}

	public void addFutureHostKey(SshKeyPair key) {
		this.futureHostKeys.add(key);
	}
	
	public void addAuthenticator(Authenticator provider) {
		providers.add(provider);
	}
	
	@Deprecated(since="3.2.0", forRemoval=true)
	public void setFileFactory(FileFactory fileFactory) {
		this.fileFactory = fileFactory;
	}
	
	@Deprecated(since="3.2.0", forRemoval=true)
	public FileFactory getFileFactory() {
		return fileFactory;
	}
	
	public void setChannelFactory(ChannelFactory<SshServerContext> channelFactory) {
		this.channelFactory = channelFactory;
	}
	
	public IPPolicy getIPPolicy() {
		return ipPolicy;
	}
	
	public void setIPPolicy(IPPolicy ipPolicy) {
		this.ipPolicy = ipPolicy;
	}
	
	public void enableSCP() {
		enableScp = true;
	}
	
	public void disableSCP() {
		enableScp = false;
	}
	
	public int getPort() {
		return port;
	}
	
	public void setPort(int port) {
		this.port = port;
	}

	protected void beforeStart() {
		
	}
	
	protected void afterStart() {
		
	}
	
	public AbstractRequestFuture getShutdownFuture() {
		return shutdownFuture;
	}
		
	protected void configureHostKeys(SshServerContext sshContext, SocketChannel sc) throws IOException, SshException {
		
		if(!hostKeys.isEmpty()) {
			sshContext.addHostKeys(hostKeys);
		} else {
			loadOrGenerateHostKey(sshContext, new File(confFolder, "ssh_host_rsa"), SshKeyPairGenerator.SSH2_RSA, 2048);
			
			try {
				loadOrGenerateHostKey(sshContext, SshKeyUtils.getRSAPrivateKeyWithSHA256Signature(new File(confFolder, "ssh_host_rsa"), null));
			} catch (InvalidPassphraseException e) {
			}
			
			try {
				loadOrGenerateHostKey(sshContext, SshKeyUtils.getRSAPrivateKeyWithSHA512Signature(new File(confFolder, "ssh_host_rsa"), null));
			} catch (InvalidPassphraseException e) {
			}
			
			loadOrGenerateHostKey(sshContext, new File(confFolder, "ssh_host_ecdsa_256"), SshKeyPairGenerator.ECDSA, 256);
			loadOrGenerateHostKey(sshContext, new File(confFolder, "ssh_host_ecdsa_384"), SshKeyPairGenerator.ECDSA, 384);
			loadOrGenerateHostKey(sshContext, new File(confFolder, "ssh_host_ecdsa_521"), SshKeyPairGenerator.ECDSA, 521);
			loadOrGenerateHostKey(sshContext, new File(confFolder, "ssh_host_ed25519"), SshKeyPairGenerator.ED25519, 0);
			
			if(hostKeys.isEmpty()) {
				throw new IOException("There are no host keys available");
			}
		}

		if(!futureHostKeys.isEmpty()) {
			sshContext.addFutureHostKeys(futureHostKeys);
		}
	}
	
	public Collection<SshKeyPair> getHostKeys() {
		return hostKeys;
	}

	public Collection<SshKeyPair> getFutureHostKeys() {
		return futureHostKeys;
	}
	
	private void loadOrGenerateHostKey(SshServerContext context, File file, String type, int bitlength) {
		try {
			hostKeys.add(context.loadOrGenerateHostKey(file, type, bitlength));
		} catch (IOException | InvalidPassphraseException | SshException e) {
			Log.warn("Could not generate or load host key for algorithm {}: {}", type, e.getMessage());
		}
	}
	
	private void loadOrGenerateHostKey(SshServerContext context, SshKeyPair pair) throws IOException {
		
		context.addHostKey(pair);
		hostKeys.add(pair);
		
	}
	
	protected void configureFilesystem(SshServerContext sshContext, SocketChannel sc) throws IOException, SshException {
		
		if(sshContext.getPolicy(FileSystemPolicy.class).getFileFactory() == null) {
			sshContext.getPolicy(FileSystemPolicy.class).setFileFactory(getFileFactory());
		}
		if(enableScp) {
			sshContext.getChannelFactory().supportedCommands().add(new ScpCommand.ScpCommandFactory());
		}
		for(var cf : ServiceLoader.load(ExecutableCommandFactory.class)) {
			sshContext.getChannelFactory().supportedCommands().add(cf);
		}
	}
	
	@SuppressWarnings("unchecked")
	protected void configureAuthentication(SshServerContext sshContext, SocketChannel sc) throws IOException, SshException {
		if(providers.isEmpty()) {
			sshContext.getPolicy(AuthenticationMechanismFactory.class).addProviders(defaultProviders);
		} else {
			sshContext.getPolicy(AuthenticationMechanismFactory.class).addProviders(providers);
		}
	}
	
	protected ChannelFactory<SshServerContext> getChannelFactory() {
		return channelFactory;
	}
	
	protected void configureChannels(SshServerContext sshContext, SocketChannel sc) throws IOException, SshException {
		
		if(Objects.nonNull(getChannelFactory())) {
			sshContext.setChannelFactory(getChannelFactory());
		}
	}
	
	protected void configureForwarding(SshServerContext sshContext, SocketChannel sc) throws IOException, SshException {
		boolean explicitlyConfigured = defaultPolicies.stream()
				.anyMatch(ForwardingPolicy.class::isInstance);
		if (!explicitlyConfigured) {
			sshContext.setPolicy(ForwardingPolicy.class, forwardingPolicy);
		}
	}

	public SshServerContext createServerContext(SshEngineContext daemonContext, SocketChannel sc)
			throws IOException, SshException {
		
		SshServerContext sshContext = new SshServerContext(daemonContext.getEngine(), securityLevel);
		configure(sshContext, sc);
		return sshContext;
		
	}
	
	public void configure(SshServerContext sshContext, SocketChannel sc) throws IOException, SshException {
		
		sshContext.setPolicy(IPPolicy.class, ipPolicy);
		
		for(Object policy : defaultPolicies) {
			sshContext.setPolicy(policy.getClass(), policy);
		}
		
		for(GlobalRequestHandler<SshServerContext> globalRequestHandler : globalRequestHandlers) {
			sshContext.addGlobalRequestHandler(globalRequestHandler);
		}
		
		configureHostKeys(sshContext, sc);

		configureAuthentication(sshContext, sc);
		
		configureChannels(sshContext, sc);
		
		configureFilesystem(sshContext, sc);

		configureForwarding(sshContext, sc);

	}

	public SshEngine getEngine() {
		return engine;
	}
	
	@Override
	public void close() {
		engine.shutdownNow(false, 0);
	}

	class ServerShutdownFuture extends AbstractRequestFuture {
		public void stop() {
			done(true);
		}
	}

	public ForwardingPolicy getForwardingPolicy() {
		return forwardingPolicy;
	}
	
	public void setDefaultPolicies(Object...policies) {
		defaultPolicies.addAll(Arrays.asList(policies));
	}
}
