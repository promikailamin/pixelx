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

/**
 * STEP 5 - sign.
 *
 * Android refuses to install an unsigned APK. apksig (Google's own signing library) adds the
 * v1 (jar), v2 and v3 signatures. The key is the public "testkey" (PKCS#8 private key + X.509 cert),
 * so the result is a debug-grade signature, fine for sideloading, not for a store release.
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

            ApkSigner.SignerConfig signer_config = new ApkSigner.SignerConfig.Builder(
                    "CERT", new KeyConfig.Jca(key), Collections.singletonList(cert)).build();

            new ApkSigner.Builder(Collections.singletonList(signer_config))
                    .setInputApk(in_apk)
                    .setOutputApk(out_apk)
                    .setV1SigningEnabled(true)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .build()
                    .sign();
        } catch (Exception e) {
            throw new BuildException("Signing failed: " + e, e);
        }
    }
}
