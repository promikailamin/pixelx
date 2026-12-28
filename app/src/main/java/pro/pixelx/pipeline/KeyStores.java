package pro.pixelx.pipeline;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reads the signing key out of a PKCS12 or BKS keystore, or a .jks one. Android has no JKS
 * provider, so that format is read here.
 */
final class KeyStores {
    static final class Key {
        final PrivateKey key;
        final List<X509Certificate> chain;

        private Key(PrivateKey key, List<X509Certificate> chain) {
            this.key = key;
            this.chain = chain;
        }
    }

    private static final int JKS_MAGIC = 0xFEEDFEED;

    private KeyStores() {}

    static Key load(File file, char[] store_password, String alias, char[] key_password)
            throws IOException, GeneralSecurityException {
        byte[] data = Files.readAllBytes(file.toPath());
        if (data.length > 4 && new DataInputStream(new ByteArrayInputStream(data)).readInt() == JKS_MAGIC) {
            return jks(data, store_password, alias, key_password);
        }
        GeneralSecurityException failure = null;
        for (String type : new String[]{"PKCS12", "BKS"}) {
            KeyStore store;
            try {
                store = KeyStore.getInstance(type);
                store.load(new ByteArrayInputStream(data), store_password);
            } catch (IOException | GeneralSecurityException e) {
                failure = new GeneralSecurityException("Cannot open " + file.getName()
                        + " (wrong password, or not a keystore): " + e.getMessage(), e);
                continue;
            }
            java.security.Key key = store.getKey(alias, key_password);
            if (!(key instanceof PrivateKey)) {
                throw new GeneralSecurityException("No private key \"" + alias + "\" in " + file.getName());
            }
            List<X509Certificate> chain = new ArrayList<>();
            for (Certificate c : store.getCertificateChain(alias)) chain.add((X509Certificate) c);
            return new Key((PrivateKey) key, chain);
        }
        throw failure;
    }

    private static Key jks(byte[] data, char[] store_password, String alias, char[] key_password)
            throws IOException, GeneralSecurityException {
        // the last 20 bytes are SHA-1(password, "Mighty Aphrodite", everything before)
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        sha.update(utf16(store_password));
        sha.update("Mighty Aphrodite".getBytes(StandardCharsets.UTF_8));
        sha.update(data, 0, data.length - 20);
        if (!MessageDigest.isEqual(sha.digest(), Arrays.copyOfRange(data, data.length - 20, data.length))) {
            throw new GeneralSecurityException("Wrong keystore password");
        }
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
        in.readInt();                                       // magic
        int version = in.readInt();
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        for (int i = in.readInt(); i > 0; i--) {
            int tag = in.readInt();
            String name = in.readUTF();
            in.readLong();                                  // date
            byte[] encrypted = tag == 1 ? block(in) : null;
            int certificates = tag == 1 ? in.readInt() : 1;
            List<X509Certificate> chain = new ArrayList<>();
            for (int c = 0; c < certificates; c++) {
                if (version == 2) in.readUTF();             // "X.509"
                chain.add((X509Certificate) factory.generateCertificate(new ByteArrayInputStream(block(in))));
            }
            if (tag != 1 || !name.equalsIgnoreCase(alias)) continue;
            byte[] pkcs8 = decrypt(encrypted, key_password);
            String algorithm = chain.get(0).getPublicKey().getAlgorithm();
            return new Key(KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(pkcs8)), chain);
        }
        throw new GeneralSecurityException("No private key \"" + alias + "\" in the keystore");
    }

    private static byte[] block(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > 1 << 20) throw new IOException("Damaged keystore");
        byte[] out = new byte[length];
        in.readFully(out);
        return out;
    }

    /** Sun's key protection: salt, key XORed with a SHA-1 stream, then a check digest. */
    private static byte[] decrypt(byte[] encrypted_key_info, char[] password)
            throws IOException, GeneralSecurityException {
        // EncryptedPrivateKeyInfo ::= SEQUENCE { algorithm SEQUENCE, data OCTET STRING }
        DataInputStream der = new DataInputStream(new ByteArrayInputStream(encrypted_key_info));
        der_header(der);
        der.skipBytes(der_header(der));                     // the algorithm
        byte[] data = new byte[der_header(der)];
        der.readFully(data);

        byte[] secret = utf16(password);
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        byte[] stream = Arrays.copyOfRange(data, 0, 20);
        byte[] plain = new byte[data.length - 40];
        for (int i = 0; i < plain.length; i++) {
            if (i % 20 == 0) {
                sha.update(secret);
                stream = sha.digest(stream);
            }
            plain[i] = (byte) (data[20 + i] ^ stream[i % 20]);
        }
        sha.update(secret);
        sha.update(plain);
        if (!MessageDigest.isEqual(sha.digest(), Arrays.copyOfRange(data, data.length - 20, data.length))) {
            throw new GeneralSecurityException("Wrong key password");
        }
        return plain;
    }

    /** Skips a DER tag and returns the length of what follows. */
    private static int der_header(DataInputStream in) throws IOException {
        in.readUnsignedByte();
        int length = in.readUnsignedByte();
        if (length < 0x80) return length;
        int bytes = length & 0x7F;
        length = 0;
        for (int i = 0; i < bytes; i++) length = length << 8 | in.readUnsignedByte();
        return length;
    }

    private static byte[] utf16(char[] password) {
        byte[] out = new byte[password.length * 2];
        for (int i = 0; i < password.length; i++) {
            out[2 * i] = (byte) (password[i] >> 8);
            out[2 * i + 1] = (byte) password[i];
        }
        return out;
    }
}
