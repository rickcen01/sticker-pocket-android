// SPDX-License-Identifier: GPL-3.0-or-later OR Apache-2.0
// SGM Android adaptation of libadb-android, modified by Sticker Pocket.
package com.stickerpocket.pairing;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.security.SecureRandom;
import java.security.cert.CertificateEncodingException;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.tls.Certificate;
import org.bouncycastle.tls.CertificateEntry;
import org.bouncycastle.tls.CertificateRequest;
import org.bouncycastle.tls.DefaultTlsClient;
import org.bouncycastle.tls.ProtocolVersion;
import org.bouncycastle.tls.SignatureAndHashAlgorithm;
import org.bouncycastle.tls.TlsAuthentication;
import org.bouncycastle.tls.TlsClientProtocol;
import org.bouncycastle.tls.TlsCredentials;
import org.bouncycastle.tls.TlsServerCertificate;
import org.bouncycastle.tls.crypto.TlsCryptoParameters;
import org.bouncycastle.tls.crypto.impl.jcajce.JcaDefaultTlsCredentialedSigner;
import org.bouncycastle.tls.crypto.impl.jcajce.JcaTlsCrypto;
import org.bouncycastle.tls.crypto.impl.jcajce.JcaTlsCryptoProvider;

/** Captures the pairing exporter during the handshake, while the exporter secret is available. */
final class SslUtils {
    private SslUtils() {}

    static final class Connection {
        final TlsClientProtocol protocol;
        byte[] exported;

        Connection(TlsClientProtocol protocol) { this.protocol = protocol; }
        InputStream input() { return protocol.getInputStream(); }
        OutputStream output() { return protocol.getOutputStream(); }
    }

    static Connection connect(Socket socket, KeyPair identity) throws IOException {
        JcaTlsCrypto crypto = new JcaTlsCryptoProvider().setProvider(new BouncyCastleProvider())
                .create(new SecureRandom());
        Connection connection = new Connection(new TlsClientProtocol(socket.getInputStream(), socket.getOutputStream()));
        connection.protocol.connect(new DefaultTlsClient(crypto) {
            @Override protected ProtocolVersion[] getSupportedVersions() {
                return new ProtocolVersion[]{ProtocolVersion.TLSv13};
            }

            @Override public int getHandshakeTimeoutMillis() { return 8_000; }

            @Override public TlsAuthentication getAuthentication() {
                return new TlsAuthentication() {
                    @Override public void notifyServerCertificate(TlsServerCertificate server) throws IOException {
                        // Android generates separate, ephemeral self-signed certificates for the pairing server
                        // and adbd. The system code authenticates the pairing exchange. After startup, the app
                        // independently authenticates the callback by Binder UID, nonce and installed APK.
                        if (server.getCertificate().isEmpty()) throw new IOException("Missing local TLS certificate");
                    }

                    @Override public TlsCredentials getClientCredentials(CertificateRequest request) throws IOException {
                        SignatureAndHashAlgorithm signature = SignatureAndHashAlgorithm.rsa_pss_rsae_sha256;
                        if (request.getSupportedSignatureAlgorithms() == null
                                || !request.getSupportedSignatureAlgorithms().contains(signature))
                            throw new IOException("Missing RSA-PSS SHA-256 offer");
                        byte[] encoded;
                        try {
                            encoded = identity.getCertificate().getEncoded();
                        } catch (CertificateEncodingException failure) {
                            throw new IOException("Invalid pairing identity", failure);
                        }
                        Certificate chain = new Certificate(request.getCertificateRequestContext(),
                                new CertificateEntry[]{new CertificateEntry(crypto.createCertificate(encoded), null)});
                        return new JcaDefaultTlsCredentialedSigner(new TlsCryptoParameters(context),
                                crypto, identity.getPrivateKey(), chain, signature);
                    }
                };
            }

            @Override public void notifyHandshakeComplete() throws IOException {
                super.notifyHandshakeComplete();
                connection.exported = context.exportKeyingMaterial("adb-label\u0000", null, 64);
            }
        });
        return connection;
    }
}
