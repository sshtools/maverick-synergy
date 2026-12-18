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

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.io.UnsupportedEncodingException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.channels.UnresolvedAddressException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.sshtools.client.AuthenticationService.AuthenticationResult;
import com.sshtools.client.PasswordAuthenticator.PasswordPrompt;
import com.sshtools.client.tasks.CommandTask;
import com.sshtools.client.tasks.CommandTask.CommandTaskBuilder;
import com.sshtools.client.tasks.DownloadFileTask.DownloadFileTaskBuilder;
import com.sshtools.client.tasks.Task;
import com.sshtools.client.tasks.UploadFileTask.UploadFileTaskBuilder;
import com.sshtools.common.auth.PasswordAuthentication;
import com.sshtools.common.events.Event;
import com.sshtools.common.events.EventCodes;
import com.sshtools.common.events.EventListener;
import com.sshtools.common.forwarding.ForwardingHandle;
import com.sshtools.common.forwarding.ForwardingPolicy;
import com.sshtools.common.forwarding.ForwardingRequest;
import com.sshtools.common.knownhosts.KnownHostsFile;
import com.sshtools.common.logger.Log;
import com.sshtools.common.logger.Log.Level;
import com.sshtools.common.permissions.Permissions;
import com.sshtools.common.permissions.UnauthorizedException;
import com.sshtools.common.ssh.Channel;
import com.sshtools.common.ssh.ChannelEventListener;
import com.sshtools.common.ssh.SshConnection;
import com.sshtools.common.ssh.SshException;
import com.sshtools.common.ssh.SshKeyFingerprint;
import com.sshtools.common.ssh.components.SshKeyPair;
import com.sshtools.common.ssh.components.SshPublicKey;
import com.sshtools.synergy.nio.ConnectRequestFuture;
import com.sshtools.synergy.ssh.Connection;

public class SshClient implements Closeable {

	public static final String GUEST_USERNAME = "guest";
	public static final long DEFAULT_CONNECT_TIMEOUT = 30000L;
	public static final long DEFAULT_AUTHENTICATION_TIMEOUT = 60000L;

	@FunctionalInterface
	public interface OnConfiguration {
		void accept(SshClientContext ctx) throws IOException, SshException;
	}

	public final static class PreConnectedSshClientBuilder {
		
		private final SshConnection con;
		private boolean closeOnDisconnect = true;

		private PreConnectedSshClientBuilder(SshConnection con) {
			this.con = con;
		}
		
		/**
		 * Set whether to close the {@link SshConnection} when this client
		 * disconnects.
		 * 
		 * @param close on disconnect
		 * @return this for chaining
		 */
		public PreConnectedSshClientBuilder withoutCloseOnDisconnect() {
			this.closeOnDisconnect = false;
			return this;
		}

		/**
		 * Build a new {@link SshClientBuilder} set.
		 * 
		 * @return permissions
		 */
		public SshClient build() {
			return new SshClient(con, closeOnDisconnect);
		}
	}

	public final static class SshClientBuilder {
		private Optional<SshClientContext> sshContext = Optional.empty();
		private Optional<String> hostname = Optional.empty();
		private Optional<Integer> port  = Optional.empty();
		private Optional<String> username = Optional.empty();
		private Optional<Duration> connectTimeout = Optional.empty();
		private Optional<Duration> authenticationTimeout = Optional.empty();
		private Set<ClientAuthenticator> authenticators = new LinkedHashSet<>();
		private Optional<Supplier<Optional<ClientAuthenticator>>> authenticatorSupplier = Optional.empty();
		private Set<SshKeyPair> identities = new LinkedHashSet<>();
		private Optional<OnConfiguration> onConfigure = Optional.empty();
		private Optional<ClientStateListener> stateListener = Optional.empty();
		private Optional<EventListener> eventListener = Optional.empty();
		private Set<Permissions> policies = new HashSet<>(); 
		private boolean forceLegacyAuthenticationClient = false;
		
		/**
		 * Force the use of the legacy {@link LegacyAuthenticationProtocolClient} instead of
		 * the new {@link AuthenticationService}. 
		 */
		public SshClientBuilder forceLegacyAuthenticationClient() {
			this.forceLegacyAuthenticationClient = true;
			return this;
		}
		
		/**
		 * Set a {@link Consumer} that receives a {@link SshClientContext} when the connection
		 * is ready for configuration. You may use this to configure socket options and other
		 * advanced settings.
		 * 
		 * @param onConfigure callback invoked on configuration
		 */
		public SshClientBuilder onConfigure(OnConfiguration onConfigure) {
			this.onConfigure = Optional.of(onConfigure);
			return this;
		}
		
		/**
		 * Set the policies that should be attached to this connection. Any existing 
		 * policies in this builder will be cleared.
		 * 
		 * @param policies policies
		 * @return this for chaining
		 */
		public SshClientBuilder withPolicies(Permissions... policies) {
			return withPolicies(Set.of(policies));
		}
		
		/**
		 * Set the policies that should be attached to this connection. Any existing 
		 * policies in this builder will be cleared.
		 * 
		 * @param policies policies
		 * @return this for chaining
		 */
		public SshClientBuilder withPolicies(Collection<Permissions> policies) {
			this.policies.clear();
			return addPolicies(policies);
		}
		
		/**
		 * Add policies that should be attached to this connection. 
		 * 
		 * @param policies policies
		 * @return this for chaining
		 */
		public SshClientBuilder addPolicies(Permissions... policies) {
			return addPolicies(Set.of(policies));
		}
		
		/**
		 * Add policies that should be attached to this connection.
		 * 
		 * @param policies policies
		 * @return this for chaining
		 */
		public SshClientBuilder addPolicies(Collection<Permissions> policies) {
			this.policies.addAll(policies);
			return this;
		}
		
		/**
		 * Set a private key file to use for authentication. Internally, this adds a {@link PrivateKeyFileAuthenticator}.
		 * 
		 * @param file private key file
		 * @return this for chaining
		 * @throws UncheckedIOException on any I/O error or parsing of key
		 */
		public SshClientBuilder withPrivateKeyFile(Path file) {
			try {
				return addAuthenticators(new PrivateKeyFileAuthenticator(file));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
		
		/**
		 * Set multiple private keys from a Path collection.
		 * @param paths
		 * @return
		 */
		public SshClientBuilder withPrivateKeyPaths(Collection<Path> paths) {
			for(Path path : paths) {
				withPrivateKeyFile(path);
			}
			return this;
		}
		
		/**
		 * Set multiple private keys from a Path collection.
		 * 
		 * @param paths
		 * @param prompt
		 */
		public SshClientBuilder withPrivateKeyPaths(Collection<Path> paths, PassphrasePrompt prompt) {
			for(Path path : paths) {
				withPrivateKeyFile(path, prompt);
			}
			return this;
		}
		
		/**
		 * Set a private key file to use for authentication. Internally, this adds a {@link PrivateKeyFileAuthenticator}.
		 * 
		 * @param file private key file
		 * @return this for chaining
		 * @throws UncheckedIOException on any I/O error or parsing of key
		 */
		public SshClientBuilder withPrivateKeyFile(File file) {
			try {
				return addAuthenticators(new PrivateKeyFileAuthenticator(file));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
		
		/**
		 * Set a private key file to use for authentication. Internally, this adds a {@link PrivateKeyFileAuthenticator}.
		 * Additionally sets the {@link PassphrasePrompt} for a callback to retrieve the keys passphrase if it is encrypted.
		 * @param file
		 * @param prompt
		 * @return
		 */
		public SshClientBuilder withPrivateKeyFile(File file, PassphrasePrompt prompt) {
			try {
				return addAuthenticators(new PrivateKeyFileAuthenticator(file, prompt));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
		
		/**
		 * Set a private key file to use for authentication. Internally, this adds a {@link PrivateKeyFileAuthenticator}.
		 * Additionally sets the {@link PassphrasePrompt} for a callback to retrieve the keys passphrase if it is encrypted.
		 * @param path
		 * @param prompt
		 * @return
		 */
		public SshClientBuilder withPrivateKeyFile(Path path, PassphrasePrompt prompt) {
			try {
				return addAuthenticators(new PrivateKeyFileAuthenticator(path, prompt));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
		
		/**
		 * Set multiple private keys from a Path collection.
		 * @param files
		 * @return
		 */
		public SshClientBuilder withPrivateKeyFiles(Collection<File> files) {
			for(File file : files) {
				withPrivateKeyFile(file);
			}
			return this;
		}
		
		/**
		 * Set a private key file to use for authentication. Internally, this adds a {@link PrivateKeyFileAuthenticator}.
		 * Additionally sets the {@link PassphrasePrompt} for a callback to retrieve the keys passphrase if it is encrypted.
		 * 
		 * @param files
		 * @param prompt
		 * @return
		 */
		public SshClientBuilder withPrivateKeyFiles(Collection<File> files, PassphrasePrompt prompt) {
			for(File file : files) {
				withPrivateKeyFile(file, prompt);
			}
			return this;
		}
		
		/**
		 * Set the password to use for authentication. Internally, this adds a {@link PasswordAuthentication}.
		 * 
		 * @param password password
		 * @return this for chaining
		 */
		public SshClientBuilder withPassword(char[] password) {
			return withPassword(password == null ? null : new String(password));
		}
		
		/**
		 * Set the password to use for authentication. Internally, this adds a {@link PasswordAuthentication}.
		 * 
		 * @param password password
		 * @return this for chaining
		 */
		public SshClientBuilder withPassword(String password) {
			return withPassword(Optional.ofNullable(password));
		}
		
		/**
		 * Set the password to use for authentication. Internally, this adds a {@link PasswordAuthentication}.
		 * 
		 * @param password password
		 * @return this for chaining
		 */
		public SshClientBuilder withPassword(Optional<String> password) {
			return withPasswordPrompt(() -> password.orElse(null));
		}
		
		/**
		 * Set the password prompt to use for authentication. Internally, this adds a {@link PasswordAuthentication}.
		 * 
		 * @param prompt password prompt
		 * @return this for chaining
		 */
		public SshClientBuilder withPasswordPrompt(PasswordPrompt prompt) {
			return addAuthenticators(PasswordAuthenticator.of(prompt));
		}
		
		/**
		 * Add on more identities (key pairs) to use for authentication. 
		 * 
		 * @param identities identities
		 * @return this for chaining
		 */
		public SshClientBuilder addIdentities(SshKeyPair... identities) {
			return addIdentities(Arrays.asList(identities));
		}
		
		/**
		 * Add a key pair to use for authentication. 
		 * 
		 * @param keyPair key pair
		 */
		public SshClientBuilder addIdentities(Collection<SshKeyPair> identities) {
			this.identities.addAll(identities);
			return this;
		}
		
		/**
		 * Set one more identities (key pairs) to use for authentication. Any existing
		 * built identities will be replaced. 
		 * 
		 * @param identities identities
		 * @return this for chaining
		 */
		public SshClientBuilder withIdentities(SshKeyPair... identities) {
			this.identities.clear();
			return addIdentities(identities);
		}
		
		/**
		 * Add a key pair to use for authentication. 
		 * 
		 * @param keyPair key pair
		 */
		public SshClientBuilder withIdentities(Collection<SshKeyPair> identities) {
			this.identities.clear();	
			return addIdentities(identities);
		}
		
		/**
		 * Add a {@link Supplier} that will be called to provide an {@link Optional}
		 * {@link ClientAuthenticator} when the client is ready to authenticate. This
		 * allows for dynamic authentication based on the server's supported
		 * authentication methods. This will override any built authenticators and will
		 * be called once per authentication attempt until the client is authenticated
		 * or disconnected. If the supplier returns an empty optional, then no
		 * further authentication will be attempted.
		 * 
		 * @param supplier supplier that returns an optional authenticator
		 * @return this for chaining
		 */
		public SshClientBuilder withAuthenticatorSupplier(Supplier<Optional<ClientAuthenticator>> supplier) {
			this.authenticatorSupplier = Optional.of(supplier);
			return this;
		}
		
		/**
		 * Add one or more {@link ClientAuthenticator} instances that will be presented
		 * to the server one at a time. This will be used by convenience methods such
		 * as {@link #withPassword(String)} and TODO XXXXXXXXX
		 * 
		 * @param authenticators authenticators
		 * @return this for chaining
		 */
		public SshClientBuilder addAuthenticators(ClientAuthenticator... authenticators) {
			return addAuthenticators(Arrays.asList(authenticators));
		}
		
		/**
		 * Add one or more {@link ClientAuthenticator} instances that will be presented
		 * to the server one at a time. This will be used by convenience methods such
		 * as {@link #withPassword(String)} and TODO XXXXXXXXX
		 * 
		 * @param authenticators authenticators
		 * @return this for chaining
		 */
		public SshClientBuilder addAuthenticators(Collection<ClientAuthenticator> authenticators) {
			this.authenticators.addAll(authenticators);
			return this;
		}
		
		/**
		 * Set the list of one or more {@link ClientAuthenticator} instances that will be presented
		 * to the server one at a time. This will replace any other built authenticators. 
		 * 
		 * @param authenticators authenticators
		 * @return this for chaining
		 */
		public SshClientBuilder withAuthenticators(ClientAuthenticator... authenticators) {
			return withAuthenticators(Arrays.asList(authenticators));
		}
		
		/**
		 * Set the list of one or more {@link ClientAuthenticator} instances that will be presented
		 * to the server one at a time. This will replace any other built authenticators.
		 * 
		 * @param authenticators authenticators
		 * @return this for chaining
		 */
		public SshClientBuilder withAuthenticators(Collection<ClientAuthenticator> authenticators) {
			this.authenticators.clear();
			return addAuthenticators(authenticators);
		}
		
		public SshClientBuilder withListener(ClientStateListener listener) {
			this.stateListener = Optional.of(listener);
			return this;
		}
		
		/**
		 * Set the connection timeout in milliseconds.
		 * 
		 * @param connectionTimeout connection timeout
		 * @return this for chaining
		 */
		public SshClientBuilder withConnectTimeout(long connectTimeout) {
			return withConnectTimeout(Duration.ofMillis(connectTimeout));
		}
		
		/**
		 * Set the connection timeout.
		 * 
		 * @param milliseconds connection timeout
		 * @return this for chaining
		 */
		public SshClientBuilder withConnectTimeout(Duration connectTimeout) {
			this.connectTimeout = Optional.of(connectTimeout);
			return this;
		}
		
		/**
		 * Set the authentication timeout in milliseconds.
		 * 
		 * @param authenticationTimeout authentication timeout
		 * @return this for chaining
		 */
		public SshClientBuilder withAuthenticationTimeout(long authenticationTimeout) {
			return withAuthenticationTimeout(Duration.ofMillis(authenticationTimeout));
		}
		
		/**
		 * Set the authentication timeout.
		 * 
		 * @param milliseconds authentication timeout
		 * @return this for chaining
		 */
		public SshClientBuilder withAuthenticationTimeout(Duration authenticationTimeout) {
			this.authenticationTimeout = Optional.of(authenticationTimeout);
			return this;
		}
		
		/**
		 * Set the username to use for authentication. If not provided, <strong>guest</strong> will be used. A blank
		 * or null string will be treated as if the password was not provided. 
		 * 
		 *  @param username username
		 *  @return this for chaining
		 */
		public SshClientBuilder withUsername(String username) {
			return withUsername("".equals(username) ? Optional.empty() : Optional.ofNullable(username));
		}
		
		/**
		 * Set the username to use for authentication as currently local in local user, 
		 * what is returned by <code>System.getProperty("user.name");</code>. 
		 * 
		 *  @return this for chaining
		 */
		public SshClientBuilder withCurrentUsername(String username) {
			return withUsername(System.getProperty("user.name"));
		}

		/**
		 * Set the username to use for authentication. If not provided, <strong>guest</strong> will be used.
		 * 
		 *  @param username username
		 *  @return this for chaining
		 */
		public SshClientBuilder withUsername(Optional<String> username) {
			this.username = username;
			return this;
		}
		
		/**
		 * Set the port to use. If not provided, the default of <code>22</code> will be used.
		 * 
		 *  @param port port
		 *  @return this for chaining
		 */
		public SshClientBuilder withPort(int port) {
			return withPort(Optional.of(port));
		}
		
		/**
		 * Set the port to use. If not provided, the default of <code>22</code> will be used.
		 * 
		 *  @param port port
		 *  @return this for chaining
		 */
		public SshClientBuilder withPort(Optional<Integer> port) {
			this.port = port;
			return this;
		}
		
		/**
		 * Set the <strong>host</strong> to use. May result in name resolution as internally {@link InetAddress#getHostName()}
		 * will be used resolve the address to string. 
		 * 
		 * @param address address
		 * @return this for chaining
		 */
		public SshClientBuilder withHost(InetAddress address) {
			return withHostname(address.getHostName());
		}
		
		/**
		 * Set the <strong>hostname</strong> and optionally the <strong>port</strong> to
		 * use from a string. This must be either a valid hostname or IP address, and
		 * may optionally have the port suffix. For IPv4 and DNS hostnames, this will be
		 * <code>address:1234</code> for example. If it is an IPv6 address, then the
		 * notation will be <code>[...address...]:1234</code>. If not provided,
		 * <code>localhost</code> will be used.
		 * 
		 * @param hostSpec host specifier string
		 * 
		 * @return this for chaining
		 * @see #withHost(InetAddress)
		 * @see #withHostname(String)
		 */
		public SshClientBuilder withHost(String hostSpec) {
			var lastSep = hostSpec.lastIndexOf(':');
			if (hostSpec.startsWith("[")) {
				var end = hostSpec.lastIndexOf(']');
				if (end == -1) {
					throw new IllegalArgumentException("Address introduced as IPv6 is invalid.");
				}
				withHostname(hostSpec.substring(1, end));
			} else {
				if (lastSep == -1) {
					withHostname(hostSpec);
				} else {
					withHostname(hostSpec.substring(0, lastSep));
				}
			}
			if (lastSep != -1) {
				withPort(Integer.parseInt(hostSpec.substring(lastSep + 1)));
			}
			return this;
		}
		
		/**
		 * Set the <strong>hostname</strong> to use. This must be either a valid hostname or IP address.
		 * If not provided, <code>localhost</code> will be used.
		 * 
		 * @param host hostname
		 * @return this for chaining
		 * @see #withHost(String)
		 * @see #withHost(InetAddress)
		 */
		public SshClientBuilder withHostname(String hostname) {
			this.hostname = Optional.of(hostname);
			return this;
		}
		
		/**
		 * Set the <strong>host</strong> and <strong>port</code> to use from the provided address. 
		 * May result in name resolution as internally {@link InetAddress#getHostName()}
		 * will be used resolve the address to string. 
		 * 
		 * @param address address
		 * @return this for chaining
		 */
		public SshClientBuilder withTarget(InetSocketAddress address) {
			return withHostname(address.getHostName()).withPort(address.getPort());
		}
		
		/**
		 * Set the <strong>hostname</strong> and <strong>port</code> to use from the provided address. 
		 * 
		 * @param hostname hostname
		 * @param port port
		 * @return this for chaining
		 */
		public SshClientBuilder withTarget(String hostname, int port) {
			return withHostname(hostname).withPort(port);
		}
		
		/**
		 * Set the {@link SshClientContext} to use. If not provided, a default implementation will
		 * be used.
		 * 
		 * @param SshClientContext sshContext
		 * @return this for chaining
		 */
		public SshClientBuilder withSshContext(SshClientContext context) {
			this.sshContext = Optional.of(context);
			return this;
		}

		/**
		 * Configure host key verification against the default user known_hosts file.
		 *
		 * @return this for chaining
		 */
		public SshClientBuilder withKnownHosts() {
			return withKnownHosts(KnownHostsFile.defaultKnownHostsFile());
		}

		/**
		 * Configure host key verification against a specific known_hosts file.
		 *
		 * @param file known_hosts file
		 * @return this for chaining
		 */
		public SshClientBuilder withKnownHosts(File file) {
			return withKnownHosts(file.toPath());
		}

		/**
		 * Configure host key verification against a specific known_hosts path.
		 *
		 * @param path known_hosts path
		 * @return this for chaining
		 */
		public SshClientBuilder withKnownHosts(Path path) {
			try {
				SshClientContext context;
				if (sshContext.isPresent()) {
					context = sshContext.get();
				} else {
					context = new SshClientContext();
				}
				context.setHostKeyVerification(new KnownHostsFile(path));
				return withSshContext(context);
			} catch (IOException | SshException e) {
				throw new IllegalStateException("Failed to load known_hosts from " + path, e);
			}
		}
		
		/**
		 * Create a new {@link SshClientBuilder}
		 * 
		 * @return builder
		 */
		public static SshClientBuilder create() {
			return new SshClientBuilder();
		}
		
		/**
		 * Create a new {@link SshClientBuilder} using an existing connection. 
		 * 
		 * @return builder
		 */
		public static PreConnectedSshClientBuilder create(SshConnection connection) {
			return new PreConnectedSshClientBuilder(connection);
		}
		
		private SshClientBuilder() {
		}

		/**
		 * Build a new {@link SshClientBuilder} set.
		 * 
		 * @return permissions
		 * @throws SshException 
		 * @throws IOException 
		 */
		public SshClient build() throws IOException, SshException {
			return new SshClient(this);
		}

		public SshClientBuilder withEventListener(EventListener eventListener) {
			this.eventListener = Optional.of(eventListener);
			return this;
		}
	}

	private final SshClientContext sshContext;
	private final String hostname;
	private final int port;
	private final boolean closeConnection;
	private final Optional<OnConfiguration> onConfigure;
	private final String[] remotePublicKeys; 
	private final Connection<SshClientContext> con;
	private final Optional<Duration> authenticationTimeout;
	
	@SuppressWarnings("deprecation")
	private SshClient(SshClientBuilder builder) throws IOException, SshException {
		this.sshContext = builder.sshContext.isPresent() ? builder.sshContext.get() :new SshClientContext();
		
		if(!builder.authenticatorSupplier.isEmpty() || !builder.authenticators.isEmpty() || !builder.identities.isEmpty()) {
			if(!sshContext.getAuthenticators().isEmpty())
				throw new IllegalStateException("You cannot provide authenticators or identities if the SshClientContext already has authenticators set.");
			sshContext.useAuthenticationService();
		}
		else if(builder.forceLegacyAuthenticationClient || !sshContext.getAuthenticators().isEmpty()) {
			sshContext.useLegacyAuthentication();
		}
		else {
			/* Now the default unless the user has explicitly add authenticators to the context
			 * using deprecated methods.
			 */
			sshContext.useAuthenticationService();
		}
			
		this.hostname = builder.hostname.orElse("localhost");
		this.port = builder.port.orElse(22);
		this.closeConnection = true;
		this.onConfigure = builder.onConfigure;
		this.authenticationTimeout = builder.authenticationTimeout;
		
		sshContext.setUsername(builder.username.orElseGet(() -> GUEST_USERNAME));
		builder.policies.forEach(pol -> sshContext.setPolicy(pol.type(), pol));
		
		if(builder.stateListener.isPresent()) {
			sshContext.addStateListener(builder.stateListener.get());
		}
		
		if(builder.eventListener.isPresent()) {
			sshContext.setEventListener(builder.eventListener.get());
		}
		
		var keys = new ArrayList<String>();
		con = doConnect(hostname, port, sshContext, builder.connectTimeout.map(Duration::toMillis).orElse(DEFAULT_CONNECT_TIMEOUT), keys);
		remotePublicKeys = keys.toArray(new String[0]); 

		if(builder.authenticatorSupplier.isPresent()) {
			while(!isAuthenticated()) {
				var auth = builder.authenticatorSupplier.get().get();
				if(auth.isEmpty())
					break;
				authenticate(auth.get());
			}
			if(!isAuthenticated()) {
				close();
				throw new IOException("Authentication failed");
			}
		}
		else if(!builder.authenticators.isEmpty() || !builder.identities.isEmpty()) {
			
			var auths = new ArrayList<>(builder.authenticators);
			
			if(!builder.identities.isEmpty()) {
				auths.add(0, new KeyPairAuthenticator(builder.identities.toArray(new SshKeyPair[0])));
			}
	
			while(!isAuthenticated() && !auths.isEmpty()) {
				authenticate(auths.remove(0));
			}
			
			if(!isAuthenticated()) {
				close();
				throw new IOException("Authentication failed");
			}
		}
	}
	
	@SuppressWarnings("unchecked")
	private SshClient(SshConnection con, boolean closeConnection) {
		/* TODO This is not great. Would like to remove this cast, but 
		 * this classes uses a number of specialised methods that the 
		 * MockConnection does not implement. Really, you cannot use a
		 * mock connection with this class fully.
		 */
		this.con = (Connection<SshClientContext>) con;
		this.closeConnection = closeConnection;
		this.onConfigure = Optional.empty();
		this.sshContext = (SshClientContext) con.getContext();
		this.hostname = con.getRemoteIPAddress();
		this.port = con.getRemotePort();
		this.remotePublicKeys = con.getRemotePublicKeys();
		this.authenticationTimeout = Optional.empty();
	}
	
	@SuppressWarnings("unchecked")
	protected final Connection<SshClientContext> doConnect(String hostname, int port, SshClientContext sshContext, long connectTimeout, List<String> keys) throws SshException, IOException {
		if(onConfigure.isPresent())
			onConfigure.get().accept(sshContext);
		try {
			ConnectRequestFuture future = sshContext.getEngine().connect(hostname, port, sshContext, connectTimeout);
			future.waitFor(connectTimeout);
			if(!future.isSuccess()) {
				var lastErr = future.getLastError();
				if(lastErr != null) {
					if(lastErr instanceof IOException)
						throw (IOException)lastErr;
					else if(lastErr instanceof SshException)
						throw (SshException)lastErr;
				}
				throw new IOException(String.format("Failed to connect to %s:%d", hostname, port));
			}
			var con = (Connection<SshClientContext>) future.getConnection();
			con.addEventListener(new EventListener() {
				@Override
				public void processEvent(Event evt) {
					switch(evt.getId()) {
					case EventCodes.EVENT_KEY_EXCHANGE_INIT:
						keys.addAll(Arrays.asList(((String) evt.getAttribute(EventCodes.ATTRIBUTE_REMOTE_PUBLICKEYS)).split(",")));
						break;
					case EventCodes.EVENT_DISCONNECTED:
						disconnect();
						break;
					default:
						break;
					}
				}
			});
			if(!sshContext.getAuthenticators().isEmpty()) {
				con.getAuthenticatedFuture().waitForever();
				if(!con.getAuthenticatedFuture().isSuccess()) {
					close();
					throw new IOException(
							String.format("Failed to authenticate user %s at %s:%d", sshContext.getUsername(), hostname, port));
				}
			}
			return con;
		}
		catch(UnresolvedAddressException uae) {
			UnknownHostException uhe = new UnknownHostException(hostname);
			uhe.initCause(uae);
			throw uhe;
		}
	}

	public synchronized Task addTask(Task task) throws IOException {
		if(con==null) {
			throw new IOException("Client is no longer connected!");
		}
		con.addTask(task);
		return task;
	}

	@Override
	public void close() throws IOException {
		if(closeConnection) {
			con.disconnect();
		}
	}
	
	public SshClientContext getContext() {
		return con.getContext();
	}

	public Connection<SshClientContext> getConnection() {
		return con;
	}
	
	public ForwardingPolicy getForwardingPolicy() {
		return con.getContext().getForwardingPolicy();
	}
	
	public ForwardingHandle bindLocal(ForwardingRequest request) throws UnauthorizedException, SshException {
		ConnectionProtocolClient client = (ConnectionProtocolClient) con.getConnectionProtocol();
		return client.bindLocal(request);
	}
	
	public ForwardingHandle bindRemote(ForwardingRequest request) throws UnauthorizedException, SshException {
		ConnectionProtocolClient client = (ConnectionProtocolClient) con.getConnectionProtocol();
		return client.bindRemote(request);
	}
	
	@Deprecated(forRemoval = true, since = "3.2.0")
	public int startLocalForwarding(String addressToBind, String destinationHost) throws UnauthorizedException, SshException {
		return startLocalForwarding(addressToBind, 0, destinationHost, 0);
	}

	@Deprecated(forRemoval = true, since = "3.2.0")
	public int startLocalForwarding(String addressToBind, int portToBind, String destinationHost, int destinationPort) throws UnauthorizedException, SshException {
		ConnectionProtocolClient client = (ConnectionProtocolClient) con.getConnectionProtocol();
		return client.startLocalForwarding(addressToBind, portToBind, destinationHost, destinationPort);
	}

	@Deprecated(forRemoval = true, since = "3.2.0")
	public void stopLocalForwarding(String addressToBind, int portToBind) {
		ConnectionProtocolClient client = (ConnectionProtocolClient) con.getConnectionProtocol();
		client.stopLocalForwarding(addressToBind, portToBind);
	}

	/**
	 * Stop all local forwards. 
	 * 
	 * @throws SshException
	 * @deprecated use {@link #closeAllLocal()}.
	 */
	@Deprecated(forRemoval = true, since = "3.2.0")
	public void stopLocalForwarding() {
		ConnectionProtocolClient client = (ConnectionProtocolClient) con.getConnectionProtocol();
		client.stopLocalForwarding();
	}

	@Deprecated(forRemoval = true, since = "3.2.0")
	public int startRemoteForwarding(String addressToBind, int portToBind, String destinationHost, int destinationPort) throws SshException {
		ConnectionProtocolClient client = (ConnectionProtocolClient) con.getConnectionProtocol();
		return client.startRemoteForwarding(addressToBind, portToBind, destinationHost, destinationPort);
	}

	@Deprecated(forRemoval = true, since = "3.2.0")
	public int startRemoteForwarding(String addressToBind, String destinationHost) throws SshException {
		return startRemoteForwarding(addressToBind, 0, destinationHost, 0);
	}

	@Deprecated(forRemoval = true, since = "3.2.0")
	public void stopRemoteForwarding(String addressToBind, int portToBind) throws SshException {
		ConnectionProtocolClient client = (ConnectionProtocolClient) con.getConnectionProtocol();
		client.stopRemoteForwarding(addressToBind, portToBind);
	}

	/**
	 * Stop all remote forwards. 
	 * 
	 * @throws SshException
	 * @deprecated use {@link #closeAllRemote()}.
	 */
	@Deprecated(forRemoval = true, since = "3.2.0")
	public void stopRemoteForwarding() throws SshException {
		ConnectionProtocolClient client = (ConnectionProtocolClient) con.getConnectionProtocol();
		client.stopRemoteForwarding();
	}

	public void closeAllRemote() throws IOException {
		ConnectionProtocolClient client = (ConnectionProtocolClient) con.getConnectionProtocol();
		client.closeAllRemote();
	}

	public void closeAllLocal() throws IOException {
		ConnectionProtocolClient client = (ConnectionProtocolClient) con.getConnectionProtocol();
		client.closeAllLocal();
	}

	public boolean isConnected() {
		return !con.isDisconnected();
	}

	public void disconnect() {
		if(isConnected() && closeConnection) {
			con.disconnect();
		}
	}
	
	protected <T extends Task> T doTask(T task, long timeout) throws IOException {
		addTask(task);
		if(timeout > 0) {
			task.waitFor(timeout);
		} else {
			task.waitForever();
		}
		if(!task.isDone()) {
			throw new IOException("Task did not complete before the specified timeout");
		}
		if(!task.isSuccess()) {
			if(!Objects.isNull(task.getLastError())) {
				if(task.getLastError() instanceof IOException) {
					throw (IOException)task.getLastError();
				}
				else {
					throw new IOException(task.getLastError().getMessage(), task.getLastError());
				}
			} else {
				throw new IOException("Task did not succeed but did not report an error");
			}
			
		}
		return task;
	}
	
	public File getFile(String path) throws IOException {
		return getFile(path, 0);
	}
	
	public File getFile(String path, long timeout) throws IOException {
		return doTask(DownloadFileTaskBuilder.create().withConnection(getConnection()).withRemotePath(path).build(), timeout).getDownloadedFile();
	}
	
	public void getFile(String path, File destination) throws IOException {
		getFile(path, destination, 0L);
	}
	
	public void getFile(String path, File destination, long timeout) throws IOException {
		doTask(DownloadFileTaskBuilder.create().withConnection(getConnection()).withRemotePath(path).withLocalFile(destination).build(), timeout);
	}

	public void putFile(File file) throws IOException {
		putFile(file, file.getName(), 0);
	}
	
	public void putFile(File file, String path) throws IOException {
		putFile(file, path, 0);
	}
	
	public void putFile(File file, String path, long timeout) throws IOException {
		doTask(UploadFileTaskBuilder.create().withConnection(getConnection()).withLocalFile(file).withRemotePath(path).build(), timeout);
	}

	public String executeCommand(String cmd) throws IOException {
		return executeCommand(cmd, 0, "UTF-8");
	}
	
	public String executeCommand(String cmd, long timeout) throws IOException {
		return executeCommand(cmd, timeout, "UTF-8");
	}
	
	public String executeCommand(String cmd, String charset) throws IOException {
		return executeCommand(cmd, 0, charset);
	}
	
	public String executeCommand(String cmd, long timeout, String charset) throws IOException {

		StringBuffer buffer = new StringBuffer();
		executeCommandWithResult(cmd, buffer, timeout, charset);
		return buffer.toString();
	}

	public int executeCommandWithResult(String cmd, StringBuffer buffer) throws IOException {
		return executeCommandWithResult(cmd, buffer, 0L);
	}
	
	public int executeCommandWithResult(String cmd) throws IOException {
		return executeCommandWithResult(cmd, new StringBuffer(), 0L);
	}
	
	public int executeCommandWithResult(String cmd, StringBuffer buffer, long timeout) throws IOException {
		return executeCommandWithResult(cmd, buffer, timeout, "UTF-8");
	}
	
	public int executeCommandWithResult(String cmd, StringBuffer buffer, String charset) throws IOException {
		return executeCommandWithResult(cmd, buffer, 0L, charset);
	}
	
	public int executeCommandWithResult(String cmd, StringBuffer buffer, long timeout, String charset) throws IOException {
		
		InteractiveOutputListener listener = new InteractiveOutputListener(buffer);
		CommandTask task = CommandTaskBuilder.create().
				withCommand(cmd).
				withClient(this).
				withEncoding(charset).
				onBeforeExecute((t, session) -> session.addEventListener(listener)).
				onTask((t, session) -> {
					try {
						while(session.getInputStream().read() > -1);
					} catch (IOException e) {
						throw new IllegalStateException(e.getMessage(), e);				
					}	
				}).
				build();
		
		doTask(task, timeout);
		return task.getExitCode();
	}
	
	class InteractiveOutputListener implements ChannelEventListener {

		StringBuffer output;
		
		InteractiveOutputListener(StringBuffer output) {
			this.output = output;
		}
		
		@Override
		public void onChannelDataIn(Channel channel, ByteBuffer buffer) {
			recordOutput(buffer);
		}

		@Override
		public void onChannelExtendedData(Channel channel, ByteBuffer buffer, int type) {
			recordOutput(buffer);
		}
		
		private synchronized void recordOutput(ByteBuffer buffer) {
			byte[] tmp = new byte[buffer.remaining()];
			buffer.get(tmp);
			try {
				output.append(new String(tmp, "UTF-8"));
			} catch (UnsupportedEncodingException e) {
				throw new IllegalStateException(e.getMessage(), e);
			}
		}

	}
	
	/**
	 * Get the actual supported authentication methods from the server. This is only available 
	 * after the first authentication attempt has been made and the server has responded with a list of supported methods,
	 * before that point the list will be <code>null</code>.
	 * <p>
	 * Deprecated: This method is deprecated and will be removed in a future release. 
	 * Use {@link #authenticate(ClientAuthenticator)} instead, which will use the new {@link AuthenticationService} helper
	 * and return a {@link AuthenticationResult} with the supported methods for that connection attempt.
	 * 
	 * @return set of supported authentication methods, or <code>null</code> if not yet available
	 */
	@Deprecated(forRemoval = true, since = "3.2.0")
	public Set<String> getAuthenticationMethods() {
		return sshContext.getAuthenticationClient().getSupportedAuthentications();
	}

	/**
	 * Authenticate with the server using the provided {@link ClientAuthenticator}.
	 * This method will block until the authentication is complete or the timeout is
	 * reached. If the timeout is reached, an {@link IOException} will be thrown. If
	 * the authentication is cancelled, an {@link SshException} will be thrown. The
	 * timeout used will be the default authentication timeout, which can be
	 * configured using
	 * {@link SshClientBuilder#withAuthenticationTimeout(Duration)}.
	 * 
	 * @param authenticator authenticator to use for authentication
	 * @return result of the authentication attempt, including whether it was successful and any supported methods
	 * @throws IOException
	 * @throws SshException
	 */
	public AuthenticationResult authenticate(ClientAuthenticator authenticator) throws IOException, SshException {
		return authenticate(authenticationTimeout.orElse(Duration.ofMillis(DEFAULT_AUTHENTICATION_TIMEOUT)), authenticator);
	}
	
	/**
	 * Authenticate with the server using the provided {@link ClientAuthenticator}.
	 * This method will block until the authentication is complete or the timeout is
	 * reached. If the timeout is reached, an {@link IOException} will be thrown.
	 * If the authentication is cancelled, an {@link SshException} will be thrown.
	 * 
	 * @param timeout timeout to wait for authentication to complete
	 * @param authenticator authenticator to use for authentication
	 * @return result of the authentication attempt, including whether it was successful and any supported methods
	 * @throws IOException
	 * @throws SshException
	 */
	public AuthenticationResult authenticate(Duration timeout, ClientAuthenticator authenticator) throws IOException, SshException {
		
		sshContext.useAuthenticationService();
		
		if(Log.isDebugEnabled()) {
			Log.debug("Authenticating with {}", authenticator.getName());
		}
				
		return interruptable(() -> {
			boolean retryOnFailure = false;
			AuthenticationService authService = sshContext.getAuthenticationService();
			if(!authService.getSupportedAuthentications().isEmpty() && !authService.getSupportedAuthentications().contains(authenticator.getName())) {
				return new AuthenticationResult(false, authenticator.isMoreAuthenticationRequired(), authService.getCompletedAuthentications().toArray(new String[0]), authService.getSupportedAuthentications().toArray(new String[0]));
			}
			
			do {
				retryOnFailure = authService.authenticate(authenticator);		
				try {
					authenticator.waitFor(timeout);
				} catch (InterruptedException e) {
					if(isConnected())
						throw new InterruptedIOException("Authentication interrupted.");
					else {
						throw new IOException("Authentication timeout.");
					}
				}
				if(Log.isDebugEnabled()) {
					Log.debug("Authentication {}", authenticator.isCancelled() ? "was cancelled" : authenticator.isSuccess() ? "succeeded" : "failed");
				}
				if(authenticator.isCancelled())
					throw new SshException("Authentication cancelled.", SshException.CANCELLED_CONNECTION);
				
				if(authenticator.isDone() && authenticator.isSuccess()) {
					return new AuthenticationResult(true, authenticator.isMoreAuthenticationRequired(), authService.getCompletedAuthentications().toArray(new String[0]), authService.getSupportedAuthentications().toArray(new String[0]));
				}
			} while(retryOnFailure);
			
			return new AuthenticationResult(false, authenticator.isMoreAuthenticationRequired(), authService.getCompletedAuthentications().toArray(new String[0]), authService.getSupportedAuthentications().toArray(new String[0]));			
		});
		
		
	}
	
	/**
	 * Authenticate with the server using the provided {@link ClientAuthenticator}.
	 * This method will block until the authentication is complete or the timeout is
	 * reached. If the timeout is reached, an {@link IOException} will be thrown. If
	 * the authentication is cancelled, an {@link SshException} will be thrown.
	 * <p>
	 * Using this method is not recommended, it will trigger the usage of the
	 * deprecated {@link LegacyAuthenticationProtocolClient} helper. Instead, use the
	 * {@link SshClientBuilder} to configure the client with the desired
	 * authentication methods, or use the {@link #authenticate(ClientAuthenticator)} 
	 * method which will use the new {@link AuthenticationService} helper.
	 * 
	 * @param authenticator authenticator to use for authentication
	 * @param timeout timeout in milliseconds to wait for authentication to complete
	 * @return true if authentication was successful, false otherwise
	 * @throws IOException on I/O error or if the timeout is reached
	 * @throws SshException if the authentication is cancelled
	 */
	@Deprecated(forRemoval = true, since = "3.2.0")
	public boolean authenticate(ClientAuthenticator authenticator, long timeout) throws IOException, SshException {
		
		try {
			sshContext.useLegacyAuthentication();
		}
		catch(IllegalStateException e) {
			return authenticate(Duration.ofMillis(timeout), authenticator).success();
		}
		
		if(Log.isDebugEnabled()) {
			Log.debug("Authenticating with {}", authenticator.getName());
		}
		
		return interruptable(() -> {
			sshContext.getAuthenticationClient().addAuthentication(authenticator);
			authenticator.waitFor(timeout);
			if(Log.isDebugEnabled()) {
				Log.debug("Authentication {}", authenticator.isCancelled() ? "was cancelled" : authenticator.isSuccess() ? "succeeded" : "failed");
			}
			if(authenticator.isCancelled())
				throw new SshException("Authentication cancelled.", SshException.CANCELLED_CONNECTION);
			return authenticator.isDone() && authenticator.isSuccess();
		});
	}

	public boolean isAuthenticated() {
		return !con.getDisconnectFuture().isDone() 
				&&  con.getAuthenticatedFuture().isDone() 
				&& con.getAuthenticatedFuture().isSuccess();
	}

	public <T extends Task> void runTask(T task, long timeout) throws IOException {
		doTask(task, timeout);
	}
	
	public <T extends Task> void runTask(T task) throws IOException {
		doTask(task, 0L);
	}

	public String[] getRemotePublicKeys() {
		return remotePublicKeys;
	}

	public String getRemoteIdentification() {
		return con.getRemoteIdentification();
	}
	
	public String getLocalIdentification() {
		return con.getLocalIdentification();
	}
	
	public String getHost() {
		return hostname;
	}

	public SshPublicKey getHostKey() {
		return con.getHostKey();
	}

	public SessionChannelNG openSessionChannel() throws SshException {
		return openSessionChannel(60000L, false);
	}
	
	public SessionChannelNG openSessionChannel(long timeout) throws SshException {
		return openSessionChannel(timeout, false);
	}
	
	public SessionChannelNG openSessionChannel(boolean autoConsume) throws SshException {
		return openSessionChannel(60000L, autoConsume);
	}
	
	public SessionChannelNG openSessionChannel(long timeout, boolean autoConsume) throws SshException {
		
		SessionChannelNG session = new SessionChannelNG(con, autoConsume);
		con.openChannel(session);
		session.getOpenFuture().waitFor(timeout);
		if(session.getOpenFuture().isSuccess()) {
			return session;
		}
		throw new SshException(String.format("Session was not opened after %d ms timeout threshold", timeout), SshException.SOCKET_TIMEOUT);
	}
	
	public SshClient openRemoteClient(String hostname, int port, String username) throws SshException, IOException, UnauthorizedException {
		
		int localPort = startLocalForwarding("127.0.0.1", 0, hostname, port);
		try {
			return SshClientBuilder.create().
					withHostname("127.0.0.1").
					withPort(localPort).
					withUsername(username).
					build();
		} finally {
			stopLocalForwarding("127.0.0.1", localPort);
		}
	}

	public int getPort() {
		return port;
	}

	public static String resolveServerFingerprint(String host, int port) throws Exception {
		return resolveServerFingerprint(host, port, null);	
	}
	
	private <V> V interruptable(Callable<V> callable) throws IOException, SshException {

		Thread thisThread = Thread.currentThread();
		EventListener lstnr = new EventListener() {
			@Override
			public void processEvent(Event evt) {
				if(evt.getId() == EventCodes.EVENT_DISCONNECTED) {
					thisThread.interrupt();
				}
			}
		};
		
		
		try {
			con.addEventListener(lstnr);
			return callable.call();
		}
		catch(RuntimeException e) {
			throw e;
		}
		catch(Exception e) {
			if(e instanceof IOException)
				throw (IOException)e;
			else if(e instanceof SshException)
				throw (SshException)e;
			else
				throw new IOException(e.getMessage(), e);
		}
		finally {
			con.removeEventListener(lstnr);
		}
	}
	
	public static String resolveServerFingerprint(String host, int port, String alg) throws Exception {
        SshClientContext ctx = new SshClientContext();
		if(alg!=null && !alg.isEmpty() && ctx.supportedPublicKeys().contains(alg)) {
			ctx.setPreferredPublicKey(alg);
		}
        ctx.setHostKeyVerification((h, key) -> true);

        try (SshClient probe = SshClientBuilder.create()
            .withHost(host)
            .withPort(port)
            .withUsername("fingerprint-probe")
            .withSshContext(ctx)
            .build()) {
            SshPublicKey hostKey = probe.getHostKey();
            if (hostKey == null) {
                throw new IllegalStateException("No host key received from SSH server " + host + ":" + port);
            }
            return SshKeyFingerprint.getFingerprint(hostKey);
        }
    }
	
	public static void main(String[] args) throws IOException, SshException {
		
		Log.enableConsole(Level.DEBUG);
		
		SshClientContext ctx = new SshClientContext();
		ctx.supportedPublicKeys().removeAllBut("rsa-sha2-256-cert-v01@openssh.com");
		SshClientBuilder.create()
		.withSshContext(ctx)
						.withHostname("10.0.200.14")
						.withUsername("root").build();
						
	}
}
