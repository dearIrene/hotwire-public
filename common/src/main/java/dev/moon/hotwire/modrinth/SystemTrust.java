package dev.moon.hotwire.modrinth;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class SystemTrust implements X509TrustManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(SystemTrust.class);

    private final X509TrustManager java;
    private volatile @Nullable X509TrustManager system;
    private volatile boolean systemRead;
    private volatile boolean systemUsed;

    SystemTrust(X509TrustManager java) {
        this.java = java;
    }

    static SSLContext makeContext() {
        try {
            X509TrustManager java = findTrust(null);
            if (java == null || !isWindows()) {
                return SSLContext.getDefault();
            }
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[] {new SystemTrust(java)}, null);
            return context;
        } catch (GeneralSecurityException | RuntimeException e) {
            LOGGER.info("[Hotwire] Modrinth's connections trust Java's certificates alone: {}", e.toString());
            try {
                return SSLContext.getDefault();
            } catch (GeneralSecurityException none) {
                throw new IllegalStateException(none);
            }
        }
    }

    static @Nullable X509TrustManager makeTrust() throws GeneralSecurityException {
        X509TrustManager java = findTrust(null);
        return java == null || !isWindows() ? java : new SystemTrust(java);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    static @Nullable X509TrustManager findTrust(@Nullable KeyStore store) throws GeneralSecurityException {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        for (TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509TrustManager x509) {
                return x509;
            }
        }
        return null;
    }

    private @Nullable X509TrustManager findSystem() {
        if (!this.systemRead) {
            synchronized (this) {
                if (!this.systemRead) {
                    try {
                        KeyStore roots = KeyStore.getInstance("Windows-ROOT");
                        roots.load(null, null);
                        this.system = findTrust(roots);
                    } catch (GeneralSecurityException | IOException | RuntimeException e) {
                        LOGGER.info("[Hotwire] Windows' trusted certificates could not be read: {}", e.toString());
                    }
                    this.systemRead = true;
                }
            }
        }
        return this.system;
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        try {
            this.java.checkServerTrusted(chain, authType);
        } catch (CertificateException refused) {
            X509TrustManager windows = this.findSystem();
            if (windows == null) {
                throw refused;
            }
            try {
                windows.checkServerTrusted(chain, authType);
                if (this.systemUsed) {
                    return;
                }
                this.systemUsed = true;
                LOGGER.info("[Hotwire] a connection to Modrinth is trusted by Windows' certificates, not Java's: {}",
                        chain.length == 0 ? "?" : chain[chain.length - 1].getIssuerX500Principal().getName());
            } catch (CertificateException alsoRefused) {
                refused.addSuppressed(alsoRefused);
                throw refused;
            }
        }
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        this.java.checkClientTrusted(chain, authType);
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return this.java.getAcceptedIssuers();
    }
}
