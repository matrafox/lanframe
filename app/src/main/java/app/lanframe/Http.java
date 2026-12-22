package app.lanframe;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** Simple GET. Enables TLS 1.2 on Android 4.4; if HTTPS still fails, falls back to HTTP. */
public final class Http {
    private Http() {
    }

    public static String get(String httpsUrl) throws IOException {
        try {
            return fetch(httpsUrl);
        } catch (IOException e) {
            FileLog.i("HTTPS failed (" + e + "), trying HTTP");
            return fetch(httpsUrl.replaceFirst("^https://", "http://"));
        }
    }

    private static String fetch(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            if (c instanceof HttpsURLConnection) {
                ((HttpsURLConnection) c).setSSLSocketFactory(Tls12SocketFactory.get());
            }
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "LanFrame/1.0 (open-source digital photo frame)");
            int code = c.getResponseCode();
            if (code != 200) {
                throw new IOException("HTTP " + code + " for " + url);
            }
            InputStream in = c.getInputStream();
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                return bos.toString("UTF-8");
            } finally {
                in.close();
            }
        } finally {
            c.disconnect();
        }
    }

    /** Socket factory that enables TLS 1.1/1.2 (disabled by default on API 16-19). */
    static final class Tls12SocketFactory extends SSLSocketFactory {
        private static Tls12SocketFactory instance;
        private static final List<String> WANTED = Arrays.asList("TLSv1.3", "TLSv1.2", "TLSv1.1", "TLSv1");
        private final SSLSocketFactory delegate;

        private Tls12SocketFactory(SSLSocketFactory delegate) {
            this.delegate = delegate;
        }

        static synchronized Tls12SocketFactory get() throws IOException {
            if (instance == null) {
                try {
                    SSLContext ctx = SSLContext.getInstance("TLSv1.2");
                    ctx.init(null, null, null);
                    instance = new Tls12SocketFactory(ctx.getSocketFactory());
                } catch (Exception e) {
                    throw new IOException("TLS 1.2 unavailable: " + e);
                }
            }
            return instance;
        }

        private Socket patch(Socket s) {
            if (s instanceof SSLSocket) {
                SSLSocket ss = (SSLSocket) s;
                List<String> enabled = new ArrayList<String>();
                for (String p : ss.getSupportedProtocols()) {
                    if (WANTED.contains(p)) {
                        enabled.add(p);
                    }
                }
                ss.setEnabledProtocols(enabled.toArray(new String[enabled.size()]));
            }
            return s;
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
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return patch(delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return patch(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return patch(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return patch(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return patch(delegate.createSocket(address, port, localAddress, localPort));
        }
    }
}
