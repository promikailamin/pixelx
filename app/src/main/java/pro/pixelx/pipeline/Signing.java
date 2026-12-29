package pro.pixelx.pipeline;

import com.android.apksig.ApkSigner;
import com.android.apksig.KeyConfig;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * STEP 5 - sign.
 *
 * Android refuses to install an unsigned APK. apksig (Google's own signing library) adds the
 * v1 (jar), v2 and v3 signatures. Without a "signing" entry in config.json the key is the public
 * "testkey": fine for sideloading, not for a store release.
 */
final class Signer {
    private Signer() {
    }

    static void sign(File in_apk, File out_apk, File pk8, File x509_pem) throws BuildException {
        try {
            PrivateKey key = KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(pk8.toPath())));
            X509Certificate cert;
            try (InputStream is = new FileInputStream(x509_pem)) {
                cert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(is);
            }
            sign(in_apk, out_apk, key, Collections.singletonList(cert));
        } catch (Exception e) {
            throw new BuildException("Signing failed: " + e, e);
        }
    }

    /** With the project's own key, as config.json's "signing" names it. */
    static void sign(File in_apk, File out_apk, File project_dir, Map<String, Object> signing)
            throws BuildException {
        try {
            String store = value(signing, "storeFile", "keyStore");
            String password = value(signing, "storePassword", "keyStorePass");
            String alias = value(signing, "keyAlias", "alias");
            Object key_password = signing.containsKey("keyPassword") ? signing.get("keyPassword") : signing.get("keyPass");
            KeyStores.Key key = KeyStores.load(ProjectConfig.resolve(project_dir, store), password.toCharArray(),
                    alias, (key_password == null ? password : String.valueOf(key_password)).toCharArray());
            sign(in_apk, out_apk, key.key, key.chain);
        } catch (Exception e) {
            throw new BuildException("Signing failed: " + e.getMessage(), e);
        }
    }

    private static String value(Map<String, Object> signing, String name, String other) throws BuildException {
        Object v = signing.containsKey(name) ? signing.get(name) : signing.get(other);
        if (v == null) throw new BuildException("config.json: \"signing\" needs \"" + name + "\"");
        return String.valueOf(v);
    }

    private static void sign(File in_apk, File out_apk, PrivateKey key, List<X509Certificate> chain)
            throws Exception {
        ApkSigner.SignerConfig signer_config = new ApkSigner.SignerConfig.Builder(
                "CERT", new KeyConfig.Jca(key), chain).build();

        new ApkSigner.Builder(Collections.singletonList(signer_config))
                .setInputApk(in_apk)
                .setOutputApk(out_apk)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .build()
                .sign();
    }
}
