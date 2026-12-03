package com.stickerpocket.pairing;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Date;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.bouncycastle.asn1.ASN1EncodableVector;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.DERBitString;
import org.bouncycastle.asn1.DERNull;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x509.TBSCertificate;
import org.bouncycastle.asn1.x509.Time;
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator;

/** The TLS provider accepts software RSA keys. The saved PKCS#8 is encrypted by Android Keystore. */
final class SavedIdentity {
    private static final String ALIAS = "sticker-pocket-wireless-pairing-v1";
    private static final int MAX_RECORD = 8192;
    private SavedIdentity() {}

    static KeyPair generate() throws Exception {
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        java.security.KeyPair pair = rsa.generateKeyPair();
        X500Name subject = new X500Name("CN=Sticker Pocket");
        AlgorithmIdentifier algorithm = new AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE);
        long now = System.currentTimeMillis();
        V3TBSCertificateGenerator builder = new V3TBSCertificateGenerator();
        builder.setSerialNumber(new ASN1Integer(new BigInteger(128, new SecureRandom()).add(BigInteger.ONE)));
        builder.setIssuer(subject);
        builder.setSubject(subject);
        builder.setSignature(algorithm);
        builder.setStartDate(new Time(new Date(now - 86_400_000L)));
        builder.setEndDate(new Time(new Date(now + 10L * 365 * 86_400_000L)));
        builder.setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(pair.getPublic().getEncoded()));
        TBSCertificate body = builder.generateTBSCertificate();
        Signature signing = Signature.getInstance("SHA256withRSA");
        signing.initSign(pair.getPrivate());
        signing.update(body.getEncoded("DER"));
        ASN1EncodableVector signed = new ASN1EncodableVector();
        signed.add(body);
        signed.add(algorithm);
        signed.add(new DERBitString(signing.sign()));
        byte[] encoded = new DERSequence(signed).getEncoded("DER");
        Certificate certificate = certificate(encoded);
        return new KeyPair(pair.getPrivate(), certificate);
    }

    private static Certificate certificate(byte[] encoded) throws Exception {
        return CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(encoded));
    }

    private static AtomicFile file(Context app) {
        return new AtomicFile(new File(app.getNoBackupFilesDir(), "local-pairing-identity-v1"));
    }

    static boolean hasRecord(Context app) {
        return file(app).getBaseFile().isFile();
    }

    private static KeyStore keyStore() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }

    private static SecretKey wrappingKey(boolean create) throws Exception {
        SecretKey key = (SecretKey) keyStore().getKey(ALIAS, null);
        if (key != null) return key;
        if (!create) throw new IOException("Missing key");
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return gen.generateKey();
    }

    static void save(Context app, KeyPair key) throws Exception {
        byte[] privateKey = key.getPrivateKey().getEncoded();
        byte[] encodedCert = key.getCertificate().getEncoded();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] ciphertext;
        try {
            cipher.init(Cipher.ENCRYPT_MODE, wrappingKey(true));
            cipher.updateAAD(encodedCert);
            ciphertext = cipher.doFinal(privateKey);
        } finally { Arrays.fill(privateKey, (byte) 0); }
        AtomicFile record = file(app);
        FileOutputStream out = record.startWrite();
        try {
            DataOutputStream data = new DataOutputStream(out);
            data.writeInt(1);
            writeField(data, encodedCert);
            writeField(data, cipher.getIV());
            writeField(data, ciphertext);
            data.flush();
            record.finishWrite(out);
        } catch (Exception failure) {
            record.failWrite(out);
            throw failure;
        }
    }

    private static void writeField(DataOutputStream out, byte[] field) throws IOException {
        out.writeInt(field.length);
        out.write(field);
    }

    private static byte[] readField(DataInputStream in, int limit) throws IOException {
        int size = in.readInt();
        if (size <= 0 || size > limit) throw new IOException("Invalid record");
        byte[] field = new byte[size];
        in.readFully(field);
        return field;
    }

    static KeyPair load(Context app) throws Exception {
        AtomicFile record = file(app);
        if (!record.getBaseFile().exists()) return null;
        try (DataInputStream in = new DataInputStream(record.openRead())) {
            if (in.readInt() != 1) throw new IOException("Invalid record");
            byte[] encodedCert = readField(in, MAX_RECORD);
            byte[] iv = readField(in, 32);
            byte[] ciphertext = readField(in, MAX_RECORD);
            if (in.read() != -1) throw new IOException("Invalid record");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, wrappingKey(false), new GCMParameterSpec(128, iv));
            cipher.updateAAD(encodedCert);
            byte[] secret = cipher.doFinal(ciphertext);
            try {
                PrivateKey privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(secret));
                return new KeyPair(privateKey, certificate(encodedCert));
            } finally { Arrays.fill(secret, (byte) 0); }
        }
    }

    static void forget(Context app) throws Exception {
        keyStore().deleteEntry(ALIAS);
        AtomicFile record = file(app);
        record.delete();
        if (record.getBaseFile().exists()) throw new IOException("Unable to clear identity");
    }
}
