package app.lanframe;

import android.content.Context;
import android.os.Build;
import android.util.Base64;

import org.conscrypt.Conscrypt;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Provider;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * HTTPS for every Android version. Old systems (below Android 10) lack modern ciphers / TLS 1.3 and
 * recent root certificates (e.g. Let's Encrypt), so there the app uses its own TLS library
 * (Conscrypt) and also trusts the root certificates in assets/cacert.pem. Newer systems use their own.
 *
 * A server with a self-signed certificate can be trusted by its fingerprint ("pin", SHA-256 of the
 * certificate), confirmed by the user. Only that exact certificate is accepted in addition to the
 * normally valid ones.
 */
public final class Tls {
    /** From this version on the system's own TLS and certificates are good enough. */
    private static final int MODERN_SDK = 29;

    private static Context app;
    private static Provider conscrypt;
    private static boolean conscryptTried;
    private static X509TrustManager standard;
    /** One factory and verifier per pin ("" = none), so pooled connections never mix. */
    private static final Map<String, Setup> SETUPS = new HashMap<String, Setup>();

    private Tls() {
    }

    private static final class Setup {
        SSLSocketFactory factory;
        HostnameVerifier verifier;
    }

    public static void init(Context c) {
        app = c.getApplicationContext();
    }

    /** Prepares a connection before use; does nothing for plain http. pin: "" or a SHA-256 fingerprint. */
    public static void setup(HttpURLConnection c, String pin) throws IOException {
        if (!(c instanceof HttpsURLConnection)) {
            return;
        }
        String p = normalizePin(pin);
        if (p.isEmpty() && Build.VERSION.SDK_INT >= MODERN_SDK) {
            return;
        }
        Setup s = setupFor(p);
        ((HttpsURLConnection) c).setSSLSocketFactory(s.factory);
        ((HttpsURLConnection) c).setHostnameVerifier(s.verifier);
    }

    private static synchronized Setup setupFor(String pin) throws IOException {
        Setup s = SETUPS.get(pin);
        if (s == null) {
            try {
                s = new Setup();
                s.factory = factory(pin.isEmpty() ? standard() : new PinTrustManager(pin, standard()));
                s.verifier = pin.isEmpty() ? HttpsURLConnection.getDefaultHostnameVerifier() : new PinVerifier(pin);
            } catch (Exception e) {
                throw new IOException("TLS unavailable: " + e);
            }
            SETUPS.put(pin, s);
        }
        return s;
    }

    private static SSLSocketFactory factory(X509TrustManager tm) throws Exception {
        Provider p = conscrypt();
        SSLContext ctx = p != null ? SSLContext.getInstance("TLS", p)
                : SSLContext.getInstance(Build.VERSION.SDK_INT >= MODERN_SDK ? "TLS" : "TLSv1.2");
        ctx.init(null, new TrustManager[]{tm}, null);
        return new Factory(ctx.getSocketFactory(), p != null);
    }

    /** The bundled TLS library on old systems; null = use the system's (new Android, or it failed to load). */
    private static synchronized Provider conscrypt() {
        if (!conscryptTried) {
            conscryptTried = true;
            if (Build.VERSION.SDK_INT < MODERN_SDK) {
                try {
                    conscrypt = Conscrypt.newProvider();
                    FileLog.i("TLS: using Conscrypt");
                } catch (Throwable t) {
                    FileLog.i("TLS: Conscrypt unavailable (" + t + "), using the system's TLS");
                }
            }
        }
        return conscrypt;
    }

    // ---------- certificates ----------

    private static synchronized X509TrustManager standard() throws Exception {
        if (standard == null) {
            X509TrustManager system = trustManager(null);
            X509TrustManager bundled = null;
            if (Build.VERSION.SDK_INT < MODERN_SDK) {
                try {
                    bundled = trustManager(bundledRoots());
                } catch (Exception e) {
                    FileLog.e("TLS: cannot load the bundled certificates", e);
                }
            }
            standard = bundled == null ? system : new EitherTrustManager(system, bundled);
        }
        return standard;
    }

    /** keys == null -> the system's certificates. */
    private static X509TrustManager trustManager(KeyStore keys) throws Exception {
        TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        f.init(keys);
        for (TrustManager t : f.getTrustManagers()) {
            if (t instanceof X509TrustManager) {
                return (X509TrustManager) t;
            }
        }
        throw new IOException("no X509TrustManager");
    }

    private static KeyStore bundledRoots() throws Exception {
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        InputStream in = app.getAssets().open("cacert.pem");
        int n = 0;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "US-ASCII"));
            StringBuilder b64 = null;
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("-----BEGIN")) {
                    b64 = new StringBuilder();
                } else if (line.startsWith("-----END") && b64 != null) {
                    try {
                        byte[] der = Base64.decode(b64.toString(), Base64.DEFAULT);
                        ks.setCertificateEntry("ca" + n, cf.generateCertificate(new ByteArrayInputStream(der)));
                        n++;
                    } catch (Exception e) {
                        FileLog.i("TLS: skipped a bundled certificate: " + e);
                    }
                    b64 = null;
                } else if (b64 != null) {
                    b64.append(line);
                }
            }
        } finally {
            in.close();
        }
        if (n == 0) {
            throw new IOException("cacert.pem has no certificates");
        }
        return ks;
    }

    /** Trusts what either of the two trusts. */
    private static final class EitherTrustManager implements X509TrustManager {
        private final X509TrustManager a;
        private final X509TrustManager b;

        EitherTrustManager(X509TrustManager a, X509TrustManager b) {
            this.a = a;
            this.b = b;
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                a.checkServerTrusted(chain, authType);
            } catch (CertificateException e) {
                b.checkServerTrusted(chain, authType);
            }
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("client certificates are not used");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /** Accepts the pinned certificate; anything else must be valid the normal way. */
    private static final class PinTrustManager implements X509TrustManager {
        private final String pin;
        private final X509TrustManager normal;

        PinTrustManager(String pin, X509TrustManager normal) {
            this.pin = pin;
            this.normal = normal;
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            if (chain != null && chain.length > 0 && pin.equals(fingerprint(chain[0]))) {
                return;
            }
            normal.checkServerTrusted(chain, authType);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("client certificates are not used");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /** The pinned certificate is accepted for any host name (they are often issued for another one). */
    private static final class PinVerifier implements HostnameVerifier {
        private final String pin;

        PinVerifier(String pin) {
            this.pin = pin;
        }

        @Override
        public boolean verify(String host, SSLSession session) {
            try {
                Certificate[] chain = session.getPeerCertificates();
                if (chain.length > 0 && pin.equals(fingerprint((X509Certificate) chain[0]))) {
                    return true;
                }
            } catch (Exception e) {
                return false;
            }
            return HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session);
        }
    }

    // ---------- fingerprints ----------

    /** SHA-256 of the certificate, upper-case hex without separators. */
    public static String fingerprint(X509Certificate c) throws CertificateException {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(c.getEncoded())) {
                sb.append(String.format(Locale.US, "%02X", b & 0xff));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new CertificateException(e);
        }
    }

    /** "ab:cd..." -> "ABCD..."; anything that is not a SHA-256 fingerprint becomes "" (no pin). */
    public static String normalizePin(String pin) {
        String p = pin == null ? "" : pin.replaceAll("[^0-9A-Fa-f]", "").toUpperCase(Locale.US);
        return p.length() == 64 ? p : "";
    }

    /** "ABCD..." -> "AB:CD:...", as shown by openssl and browsers. */
    public static String pretty(String pin) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < pin.length(); i += 2) {
            sb.append(i == 0 ? "" : ":").append(pin, i, i + 2);
        }
        return sb.toString();
    }

    /** true if the connection failed because the server's certificate was not accepted. */
    public static boolean isCertificateProblem(Throwable t) {
        for (int i = 0; t != null && i < 10; i++, t = t.getCause()) {
            if (t instanceof CertificateException || t instanceof SSLPeerUnverifiedException
                    || t instanceof java.security.cert.CertPathValidatorException
                    || t instanceof java.security.cert.CertPathBuilderException) {
                return true;
            }
            // Android 4.4 throws a plain IOException for a host name mismatch
            String m = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.US);
            if (m.contains("hostname") && (m.contains("not verified") || m.contains("wrong"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads the certificate a server presents, without trusting it: the handshake is aborted right
     * after the certificate arrives, so nothing (e.g. an API key) is ever sent.
     */
    public static X509Certificate probe(String host, int port) throws IOException {
        final X509Certificate[] seen = new X509Certificate[1];
        X509TrustManager recorder = new X509TrustManager() {
            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain != null && chain.length > 0) {
                    seen[0] = chain[0];
                }
                throw new CertificateException("probe only");
            }

            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("probe only");
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        Socket plain = new Socket();
        try {
            SSLSocketFactory f;
            try {
                f = factory(recorder);
            } catch (Exception e) {
                throw new IOException("TLS unavailable: " + e);
            }
            plain.connect(new InetSocketAddress(host, port), 10000);
            plain.setSoTimeout(10000);
            SSLSocket s = (SSLSocket) f.createSocket(plain, host, port, true);
            try {
                s.startHandshake();
            } finally {
                s.close();
            }
        } catch (IOException e) {
            if (seen[0] == null) {
                throw e;
            }
        } finally {
            plain.close();
        }
        if (seen[0] == null) {
            throw new IOException("the server sent no certificate");
        }
        return seen[0];
    }

    // ---------- sockets ----------

    /** Turns on TLS 1.2+ (off by default on Android 4.4) and sends the host name (SNI) with Conscrypt. */
    private static final class Factory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final boolean isConscrypt;

        Factory(SSLSocketFactory delegate, boolean isConscrypt) {
            this.delegate = delegate;
            this.isConscrypt = isConscrypt;
        }

        private Socket prepare(Socket s, String host) {
            if (!(s instanceof SSLSocket)) {
                return s;
            }
            SSLSocket ss = (SSLSocket) s;
            List<String> on = new ArrayList<String>();
            for (String p : ss.getSupportedProtocols()) {
                if ("TLSv1.2".equals(p) || "TLSv1.3".equals(p)) {
                    on.add(p);
                }
            }
            if (!on.isEmpty()) {
                ss.setEnabledProtocols(on.toArray(new String[on.size()]));
            }
            if (isConscrypt && host != null) {
                enableSni(ss, host);
            }
            return s;
        }

        /**
         * Below Android 5.1 Conscrypt returns its socket wrapped in an adapter that its own helpers
         * reject ("Not a conscrypt socket"), although the adapter has the same public methods.
         */
        private static void enableSni(SSLSocket s, String host) {
            if (Conscrypt.isConscrypt(s)) {
                Conscrypt.setUseSessionTickets(s, true);
                Conscrypt.setHostname(s, host);
                return;
            }
            try {
                s.getClass().getMethod("setUseSessionTickets", boolean.class).invoke(s, true);
                s.getClass().getMethod("setHostname", String.class).invoke(s, host);
            } catch (Exception e) {
                // not fatal: createSocket() was already given the host name
                FileLog.i("TLS: cannot set the host name on " + s.getClass().getName() + ": " + e);
            }
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket() throws IOException {
            return prepare(delegate.createSocket(), null);
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return prepare(delegate.createSocket(s, host, port, autoClose), host);
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return prepare(delegate.createSocket(host, port), host);
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
            return prepare(delegate.createSocket(host, port, local, localPort), host);
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return prepare(delegate.createSocket(host, port), null);
        }

        @Override
        public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) throws IOException {
            return prepare(delegate.createSocket(host, port, local, localPort), null);
        }
    }
}
