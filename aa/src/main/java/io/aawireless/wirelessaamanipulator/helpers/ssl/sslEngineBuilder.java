package io.aawireless.wirelessaamanipulator.helpers.ssl;

import android.content.Context;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;

public final class sslEngineBuilder {
    private sslEngineBuilder() {}

    public static SSLEngine localPhoneEngine(Context context, String resource) throws Exception {
        KeyStore identity = KeyStore.getInstance("PKCS12");
        int id = context.getResources().getIdentifier(resource, "raw", context.getPackageName());
        try (InputStream input = context.getResources().openRawResource(id)) {
            identity.load(input, "aa".toCharArray());
        }
        X509Certificate installed = (X509Certificate) CertProvider.getKeyStore(context).getCertificate(AACertExtractor.ALIAS);
        return engine(identity, ProjectionPeerTrust.localPhone(installed), true);
    }

    public static SSLEngine engine(KeyStore identity, ProjectionPeerTrust trust, boolean client) throws GeneralSecurityException {
        SSLEngine engine = context(identity, trust).createSSLEngine();
        engine.setUseClientMode(client);
        if (!client) engine.setNeedClientAuth(true);
        engine.setEnabledProtocols(new String[]{"TLSv1.2"});
        return engine;
    }

    public static SSLContext context(KeyStore identity, ProjectionPeerTrust trust) throws GeneralSecurityException {
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(identity, "aa".toCharArray());
        SSLContext tls = SSLContext.getInstance("TLSv1.2");
        tls.init(keys.getKeyManagers(), new TrustManager[]{trust}, null);
        return tls;
    }
}
