package org.phonesuite.helper;

import android.content.Context;

import java.io.InputStream;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Collection;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Old Android versions (6 and earlier) do not know the newer public root certificates that Cloudflare uses.
 * This trusts the phone's own list first, then a bundled list of well-known public roots (res/raw/extra_roots.pem).
 */
final class Tls {
    private Tls() {}

    private static SSLSocketFactory factory;

    static synchronized SSLSocketFactory get(Context c) throws Exception {
        if (factory != null) return factory;
        TrustManagerFactory sys = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        sys.init((KeyStore) null);
        final X509TrustManager sysTm = first(sys);

        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        InputStream in = c.getResources().openRawResource(R.raw.extra_roots);
        try {
            Collection<? extends Certificate> all = CertificateFactory.getInstance("X.509").generateCertificates(in);
            int i = 0;
            for (Certificate ce : all) ks.setCertificateEntry("extra" + (i++), ce);
        } finally { in.close(); }
        TrustManagerFactory ex = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        ex.init(ks);
        final X509TrustManager exTm = first(ex);

        X509TrustManager both = new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException { sysTm.checkClientTrusted(chain, type); }
            public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                try { sysTm.checkServerTrusted(chain, type); }
                catch (CertificateException e) { exTm.checkServerTrusted(chain, type); }
            }
            public X509Certificate[] getAcceptedIssuers() { return sysTm.getAcceptedIssuers(); }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{both}, null);
        factory = ctx.getSocketFactory();
        return factory;
    }

    private static X509TrustManager first(TrustManagerFactory f) {
        for (TrustManager t : f.getTrustManagers()) if (t instanceof X509TrustManager) return (X509TrustManager) t;
        throw new IllegalStateException("no X509TrustManager");
    }
}
