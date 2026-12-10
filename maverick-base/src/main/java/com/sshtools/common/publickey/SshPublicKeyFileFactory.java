package com.sshtools.common.publickey;

/*-
 * #%L
 * Base API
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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

import com.sshtools.common.logger.Log;
import com.sshtools.common.ssh.SshException;
import com.sshtools.common.ssh.SshIOException;
import com.sshtools.common.ssh.components.ComponentManager;
import com.sshtools.common.ssh.components.SshPublicKey;
import com.sshtools.common.util.ByteArrayReader;

/**
 * Public key format factory used to decode different formats of public keys.
 * The following types of public keys are currently supported:
 * 
 * <pre>
 * OpenSSH
 * <blockquote>
 * ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAAAQQC8OZmB4d+SSMtVgsvdsCqRovgwcL/SYZunIBlR
 * mCO6LhY/8PqefhygKfIZcxyGCKcrVAO4THGbqZ/ilv8NWXJT This is a comment
 * </blockquote>
 * SECSH standard format
 * <blockquote>
 * ---- BEGIN SSH2 PUBLIC KEY ----
 * Comment: "This is a comment"
 * AAAAB3NzaC1yc2EAAAADAQABAAAAgQC9mPcvyCnWpuvN7u4cjwUkBbTqgYm5kR92XNbo7/ElAJY+
 * 7HwoTtiUsQ6Q2Ma6hUg29LlDifpX5Ujwwm5PRK+7dXWL5bbznNGxJXY5P1E/5cr/+cJueaqZuA90
 * 2x6oFweQZPK4en+nJyXFwYY/Pbf86F3EJFD3lh9RWSN7r2RbRw==
 * ---- END SSH2 PUBLIC KEY ----
 * </blockquote>
 * SSH1
 * <blockquote>
 * 1024 65537 12203618663441486180278392644721081332612879088348276482061792
 * 3981996764870633915934678786242627941442492506374351346273236223683187153
 * 1433842142721049328324552410746419300820752745317401639942167156433029893
 * 3759921689255688343334770869709776055449427739142029076904194522024626419
 * 9127925140284440450097198129
 * </blockquote>
 * </pre>
 * 
 * @author Lee David Painter
 */
public class SshPublicKeyFileFactory {

	public static final int OPENSSH_FORMAT = 0;
	public static final int SECSH_FORMAT = 1;
	private static final int MAX_KEY_DECODE_DEPTH = 4;
	private static final int MAX_TOTAL_KEY_BYTES = 1024 * 1024;
	private static final ThreadLocal<DecodeState> DECODE_STATE = new ThreadLocal<>();

	/**
	 * Decode an SSH2 encoded public key as specified in the SSH2 transport
	 * protocol. This consists of a String identifier specifying the algorithm
	 * of the public key and the remaining data is formatted depending upon the
	 * public key type. The supported key types are as follows:
	 * 
	 * <pre>
	 * ssh-rsa is encoded as
	 * String        "ssh-rsa"
	 * BigInteger    e
	 * BigInteger    n
	 * 
	 * ssh-dsa is encoded as
	 * String        "ssh-dsa"
	 * BigInteger    p
	 * BigInteger    q
	 * BigItneger    g
	 * BigInteger    y
	 * </pre>
	 * 
	 * @param encoded
	 * @return SshPublicKey
	 * @throws IOException
	 */
	public static SshPublicKey decodeSSH2PublicKey(byte[] encoded)
			throws IOException {

		DecodeState state = beginDecode(encoded.length);
		ByteArrayReader bar = new ByteArrayReader(encoded);
		try {

			String algorithm = bar.readString();

			try {
				SshPublicKey publickey = (SshPublicKey) ComponentManager
						.getInstance().supportedPublicKeys()
						.getInstance(algorithm);
				publickey.init(encoded, 0, encoded.length);
				requireExactEncoding(publickey, encoded);
				return publickey;
			} catch (SshException ex) {
				throw new SshIOException(ex);
			}
		} catch (OutOfMemoryError ex2) {
			throw new IOException(
					"An error occurred parsing a public key file! Is the file corrupt?");
		} finally {
			bar.close();
			endDecode(state);
		}
	}

	public static SshPublicKey decodeSSH2PublicKey(String algorithm,
			byte[] encoded) throws IOException {
		DecodeState state = beginDecode(encoded.length);
		try {
			SshPublicKey publickey = (SshPublicKey) ComponentManager
					.getInstance().supportedPublicKeys().getInstance(algorithm);
			publickey.init(encoded, 0, encoded.length);
			requireExactEncoding(publickey, encoded);
			return publickey;
		} catch (SshException ex) {
			throw new SshIOException(ex);
		} finally {
			endDecode(state);
		}
	}

	private static DecodeState beginDecode(int length) throws IOException {
		DecodeState state = DECODE_STATE.get();
		boolean root = state == null;
		if (root) {
			state = new DecodeState();
			DECODE_STATE.set(state);
		}
		state.depth++;
		state.bytes += length;
		if (state.depth > MAX_KEY_DECODE_DEPTH || state.bytes > MAX_TOTAL_KEY_BYTES) {
			state.depth--;
			state.bytes -= length;
			if (root) {
				DECODE_STATE.remove();
			}
			throw new IOException("Public key decode limits exceeded");
		}
		return state;
	}

	private static void endDecode(DecodeState state) {
		state.depth--;
		if (state.depth == 0) {
			DECODE_STATE.remove();
		}
	}

	private static void requireExactEncoding(SshPublicKey publickey, byte[] encoded)
			throws IOException {
		try {
			if (!Arrays.equals(publickey.getEncoded(), encoded)) {
				throw new IOException("Trailing data after encoded public key");
			}
		} catch (SshException e) {
			throw new SshIOException(e);
		}
	}

	private static final class DecodeState {
		private int depth;
		private long bytes;
	}

	/**
	 * Parse a formatted public key and return a file representation.
	 * 
	 * @param formattedkey
	 * @return SshPublicKeyFile
	 * @throws IOException
	 */
	public static SshPublicKeyFile parse(byte[] formattedkey)
			throws IOException {
		
		try {
			if(SECSHPublicKeyFile.isFormatted(formattedkey, SECSHPublicKeyFile.BEGIN, SECSHPublicKeyFile.END)) {
				return new SECSHPublicKeyFile(formattedkey);
			} else if(OpenSSHPublicKeyFile.isFormatted(formattedkey)) {
				return new OpenSSHPublicKeyFile(formattedkey);
			} else {
				throw new IOException("Unable to parse key, format could not be identified");
			}
		} catch (Throwable e) {
			if(e instanceof IOException) {
				throw e;
			}
			Log.error("Cannot parse public key", e);
			throw new IOException("An error occurred parsing a public key file! Is the file corrupt?");
		}
	}

	/**
	 * Parse a formatted key from an InputStream and return a file
	 * representation.
	 * 
	 * @param in
	 * @return SshPublicKeyFile
	 * @throws IOException
	 */
	public static SshPublicKeyFile parse(InputStream in) throws IOException {

		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			int read;
			while ((read = in.read()) > -1) {
				out.write(read);
			}
			return parse(out.toByteArray());
		} finally {
			try {
				in.close();
			} catch (IOException ex) {
			}
		}

	}

	/**
	 * Create a file representation from an existing public key. To generate new
	 * keys see <a href="SshKeyPairGenerator.html>SshKeyPairGenerator</a>.
	 * 
	 * @param key
	 *            the public key
	 * @param comment
	 *            the comment to apply to the formatted key
	 * @param format
	 *            the format type
	 * @return SshPublicKeyFile
	 * @throws IOException
	 */
	public static SshPublicKeyFile create(SshPublicKey key, String comment,
			int format) throws IOException {
		return create(key, null, comment, format);
	}

	/**
	 * Create a file representation from an existing public key. To generate new
	 * keys see <a href="SshKeyPairGenerator.html>SshKeyPairGenerator</a>.
	 * 
	 * @param key
	 *            the public key
	 * @param options options (if supported)
	 * @param comment
	 *            the comment to apply to the formatted key
	 * @param format
	 *            the format type
	 * @return SshPublicKeyFile
	 * @throws IOException
	 */
	public static SshPublicKeyFile create(SshPublicKey key, String options, String comment,
			int format) throws IOException {
		switch (format) {
		case OPENSSH_FORMAT:
			return new OpenSSHPublicKeyFile(key, comment, options);
		case SECSH_FORMAT:
			return new SECSHPublicKeyFile(key, comment);
		default:
			throw new IOException("Invalid format type specified!");
		}
	}

	/**
	 * Take a <a href="SshPublicKey.html">SshPublicKey</a> and write it to a
	 * file
	 * 
	 * @param key
	 * @param comment
	 * @param format
	 * @param toFile
	 * @throws IOException
	 */
	public static void createFile(SshPublicKey key, String comment, int format,
			File toFile) throws IOException {

		SshPublicKeyFile pub = create(key, comment, format);

		FileOutputStream out = new FileOutputStream(toFile);

		try {
			out.write(pub.getFormattedKey());
			out.flush();
		} finally {
			out.close();
		}
	}

	/**
	 * Take a file in any of the supported public key formats and convert to the
	 * requested format.
	 * 
	 * @param keyFile
	 * @param toFormat
	 * @param toFile
	 * @throws IOException
	 */
	public static void convertFile(File keyFile, int toFormat, File toFile)
			throws IOException {

		SshPublicKeyFile pub = parse(new FileInputStream(keyFile));
		createFile(pub.toPublicKey(), pub.getComment(), toFormat, toFile);
	}
}
