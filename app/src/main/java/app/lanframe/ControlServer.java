package app.lanframe;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.preference.PreferenceManager;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Small HTTP server for network control (Home Assistant, scripts, browser). Non-destructive
 * commands only: next, prev, pause, resume, toggle, screen/off, screen/on, status.
 * Every request needs the key: ?key=... or the X-Api-Key header. Announced on the network via
 * mDNS / DNS-SD (NsdManager), so it can be found without an IP.
 */
public final class ControlServer {
    /** Implemented by MainActivity. Runs on the UI thread; returns JSON, or null for an unknown command. */
    public interface Target {
        String command(String cmd);
    }

    public static final String SERVICE_TYPE = "_http._tcp.";
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static ControlServer instance;
    private static volatile Target target;

    private final Context app;
    private final int port;
    private final String key;
    private final String name;
    private ServerSocket server;
    private ExecutorService workers;
    private Thread acceptThread;
    private NsdManager.RegistrationListener nsdListener;
    private volatile boolean running;
    /** Keeps Wi-Fi on with the screen off, so the server can still receive commands (e.g. screen/on). */
    private WifiManager.WifiLock wifiLock;

    private ControlServer(Context c, int port, String key, String name) {
        this.app = c.getApplicationContext();
        this.port = port;
        this.key = key;
        this.name = name;
    }

    public static void setTarget(Target t) {
        target = t;
    }

    public static void clearTarget(Target t) {
        if (target == t) {
            target = null;
        }
    }

    public static synchronized boolean isRunning() {
        return instance != null && instance.running;
    }

    public static int port(SharedPreferences p) {
        int v = Config.parseInt(p.getString("remote_port", "8080"), 8080);
        return v >= 1024 && v <= 65535 ? v : 8080;
    }

    public static String frameName(SharedPreferences p) {
        String n = p.getString("remote_name", "").trim();
        return n.isEmpty() ? Build.MODEL : n;
    }

    /** Random 10-character key (no easily confused characters). */
    public static String newKey() {
        String abc = "abcdefghjkmnpqrstuvwxyz23456789";
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            sb.append(abc.charAt(r.nextInt(abc.length())));
        }
        return sb.toString();
    }

    /** Starts, stops or restarts according to the settings. Safe to call any time. */
    public static synchronized void sync(Context c) {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(c);
        boolean on = p.getBoolean("remote_enabled", false);
        String k = p.getString("remote_key", "").trim();
        if (on && k.isEmpty()) {
            k = newKey();
            p.edit().putString("remote_key", k).apply();
        }
        int port = port(p);
        String name = frameName(p);
        if (instance != null) {
            if (on && instance.port == port && instance.key.equals(k) && instance.name.equals(name) && instance.running) {
                return;
            }
            instance.stop();
            instance = null;
        }
        if (on) {
            ControlServer s = new ControlServer(c, port, k, name);
            if (s.start()) {
                instance = s;
            }
        }
    }

    private boolean start() {
        try {
            server = new ServerSocket(port);
        } catch (IOException e) {
            FileLog.e("Control server: cannot listen on port " + port, e);
            return false;
        }
        running = true;
        workers = Executors.newFixedThreadPool(2);
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        final Socket s = server.accept();
                        workers.execute(new Runnable() {
                            @Override
                            public void run() {
                                handle(s);
                            }
                        });
                    } catch (Exception e) {
                        if (running) {
                            FileLog.e("Control server: accept", e);
                        }
                    }
                }
            }
        }, "lanframe-http");
        acceptThread.start();
        try {
            wifiLock = ((WifiManager) app.getSystemService(Context.WIFI_SERVICE))
                    .createWifiLock(WifiManager.WIFI_MODE_FULL, "lanframe:remote");
            wifiLock.setReferenceCounted(false);
            wifiLock.acquire();
        } catch (Exception e) {
            FileLog.e("WifiLock server", e);
        }
        FileLog.i("Control server started: http://" + ipAddress(app) + ":" + port + "/");
        registerNsd();
        return true;
    }

    private void stop() {
        running = false;
        unregisterNsd();
        try {
            server.close();
        } catch (Exception ignored) {
        }
        workers.shutdownNow();
        if (wifiLock != null && wifiLock.isHeld()) {
            wifiLock.release();
        }
        FileLog.i("Control server stopped");
    }

    // ---------- mDNS / DNS-SD ----------

    private void registerNsd() {
        try {
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("LanFrame - " + name);
            info.setServiceType(SERVICE_TYPE);
            info.setPort(port);
            nsdListener = new NsdManager.RegistrationListener() {
                @Override
                public void onServiceRegistered(NsdServiceInfo s) {
                    FileLog.i("Announced on the network as \"" + s.getServiceName() + "\"");
                }

                @Override
                public void onRegistrationFailed(NsdServiceInfo s, int err) {
                    FileLog.i("mDNS announcement failed: " + err);
                }

                @Override
                public void onServiceUnregistered(NsdServiceInfo s) {
                }

                @Override
                public void onUnregistrationFailed(NsdServiceInfo s, int err) {
                }
            };
            ((NsdManager) app.getSystemService(Context.NSD_SERVICE))
                    .registerService(info, NsdManager.PROTOCOL_DNS_SD, nsdListener);
        } catch (Exception e) {
            FileLog.e("mDNS announcement", e);
            nsdListener = null;
        }
    }

    private void unregisterNsd() {
        if (nsdListener == null) {
            return;
        }
        try {
            ((NsdManager) app.getSystemService(Context.NSD_SERVICE)).unregisterService(nsdListener);
        } catch (Exception ignored) {
        }
        nsdListener = null;
    }

    // ---------- HTTP ----------

    private void handle(Socket s) {
        try {
            s.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String line = in.readLine();
            if (line == null) {
                return;
            }
            String headerKey = null;
            String h;
            while ((h = in.readLine()) != null && h.length() > 0) {
                int i = h.indexOf(':');
                if (i > 0 && h.substring(0, i).trim().equalsIgnoreCase("X-Api-Key")) {
                    headerKey = h.substring(i + 1).trim();
                }
            }
            String[] parts = line.split(" ");
            if (parts.length < 2 || !"GET".equals(parts[0])) {
                send(s, 405, "application/json", "{\"error\":\"only GET\"}");
                return;
            }
            String reqTarget = parts[1];
            String path = reqTarget;
            String query = "";
            int q = reqTarget.indexOf('?');
            if (q >= 0) {
                path = reqTarget.substring(0, q);
                query = reqTarget.substring(q + 1);
            }
            String k = headerKey != null ? headerKey : param(query, "key");
            if (!key.equals(k)) {
                boolean page = "/".equals(path);
                send(s, 401, page ? "text/html; charset=utf-8" : "application/json",
                        page ? "<h3>LanFrame: key missing or wrong (add ?key=...)</h3>" : "{\"error\":\"bad key\"}");
                return;
            }
            if ("/".equals(path)) {
                send(s, 200, "text/html; charset=utf-8", page(k));
                return;
            }
            String cmd = path.startsWith("/") ? path.substring(1) : path;
            if (cmd.endsWith("/")) {
                cmd = cmd.substring(0, cmd.length() - 1);
            }
            String res = run(cmd);
            if (res == null) {
                send(s, 404, "application/json", "{\"error\":\"unknown command\",\"commands\":"
                        + "[\"next\",\"prev\",\"pause\",\"resume\",\"toggle\",\"screen/off\",\"screen/on\",\"status\"]}");
            } else {
                send(s, 200, "application/json", res);
            }
        } catch (Exception e) {
            FileLog.e("Control server: request", e);
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String param(String query, String name) {
        for (String kv : query.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0 && kv.substring(0, i).equals(name)) {
                try {
                    return URLDecoder.decode(kv.substring(i + 1), "UTF-8");
                } catch (Exception e) {
                    return kv.substring(i + 1);
                }
            }
        }
        return null;
    }

    /** Runs the command on the UI thread, waiting at most 3 s. */
    private String run(final String cmd) throws InterruptedException {
        if (!isKnown(cmd)) {
            return null;
        }
        final Target t = target;
        if (t == null) {
            // the frame is not open: only screen/on (starts it) makes sense
            if ("screen/on".equals(cmd)) {
                wakeAndOpen();
                return "{\"ok\":true,\"started\":true}";
            }
            if ("status".equals(cmd)) {
                return status("{\"frame\":\"closed\"}");
            }
            return "{\"ok\":false,\"error\":\"frame not open\"}";
        }
        final AtomicReference<String> out = new AtomicReference<String>();
        final CountDownLatch done = new CountDownLatch(1);
        UI.post(new Runnable() {
            @Override
            public void run() {
                try {
                    out.set(t.command(cmd));
                } finally {
                    done.countDown();
                }
            }
        });
        if (!done.await(3, TimeUnit.SECONDS)) {
            return "{\"ok\":false,\"error\":\"timeout\"}";
        }
        String r = out.get();
        if ("status".equals(cmd)) {
            return status(r == null ? "{}" : r);
        }
        return r == null ? "{\"ok\":true}" : r;
    }

    private static boolean isKnown(String cmd) {
        return "next".equals(cmd) || "prev".equals(cmd) || "pause".equals(cmd) || "resume".equals(cmd)
                || "toggle".equals(cmd) || "screen/off".equals(cmd) || "screen/on".equals(cmd) || "status".equals(cmd);
    }

    /** Adds battery, temperatures, version, name and ip to the frame state. */
    private String status(String frameJson) {
        StringBuilder sb = new StringBuilder(frameJson.trim());
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '}') {
            sb.setLength(sb.length() - 1);
        }
        if (sb.length() > 1) {
            sb.append(',');
        }
        int[] b = ChargePlug.battery(app);
        float bt = ThermalMonitor.batteryTemp(app);
        float ct = ThermalMonitor.cpuTemp();
        String version = "?";
        try {
            version = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        sb.append("\"name\":").append(json(name))
                .append(",\"version\":").append(json(version))
                .append(",\"ip\":").append(json(ipAddress(app)))
                .append(",\"battery\":").append(b == null ? "null" : String.valueOf(b[0]))
                .append(",\"charging\":").append(b != null && b[1] == 1)
                .append(",\"battery_temp\":").append(Float.isNaN(bt) ? "null" : String.format(Locale.US, "%.1f", bt))
                .append(",\"cpu_temp\":").append(Float.isNaN(ct) ? "null" : String.format(Locale.US, "%.0f", ct))
                .append('}');
        return sb.toString();
    }

    @SuppressWarnings("deprecation")
    private void wakeAndOpen() {
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "lanframe:remote");
        wl.acquire(10000);
        Intent i = new Intent(app, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        app.startActivity(i);
    }

    /** Turns the physical screen on (if it timed out); called by MainActivity on screen/on. */
    @SuppressWarnings("deprecation")
    public static void wakeScreen(Context c) {
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "lanframe:remote")
                .acquire(5000);
    }

    public static String json(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"' || ch == '\\') {
                sb.append('\\').append(ch);
            } else if (ch < 0x20) {
                sb.append(String.format(Locale.US, "\\u%04x", (int) ch));
            } else {
                sb.append(ch);
            }
        }
        return sb.append('"').toString();
    }

    private static void send(Socket s, int code, String type, String body) throws IOException {
        byte[] b = body.getBytes("UTF-8");
        String status = code == 200 ? "OK" : code == 401 ? "Unauthorized" : code == 404 ? "Not Found" : "Error";
        String head = "HTTP/1.0 " + code + " " + status + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + b.length + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        OutputStream out = s.getOutputStream();
        out.write(head.getBytes("UTF-8"));
        out.write(b);
        out.flush();
    }

    /** Browser control page (buttons + status), with the key already included. */
    private String page(String k) {
        return "<!DOCTYPE html><html><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'><title>LanFrame</title>"
                + "<style>body{font-family:sans-serif;background:#16191e;color:#eee;margin:0;padding:20px;max-width:480px}"
                + "h2{margin:0 0 16px}button{font-size:18px;padding:14px;margin:4px 0;width:100%;border:0;border-radius:10px;"
                + "background:#2a3140;color:#fff}button.p{background:#4c8df6}.row{display:flex;gap:8px}.row button{flex:1}"
                + "pre{background:#0e1014;padding:12px;border-radius:10px;white-space:pre-wrap;font-size:13px}</style></head><body>"
                + "<h2>LanFrame \u00B7 " + escHtml(name) + "</h2>"
                + "<div class='row'><button onclick=\"c('prev')\">&#9664;</button>"
                + "<button class='p' onclick=\"c('toggle')\">&#10074;&#10074; / &#9654;</button>"
                + "<button onclick=\"c('next')\">&#9654;</button></div>"
                + "<div class='row'><button onclick=\"c('screen/off')\">Screen off</button>"
                + "<button onclick=\"c('screen/on')\">Screen on</button></div>"
                + "<pre id='s'>...</pre>"
                + "<script>var K='" + k + "';"
                + "function g(p,f){var x=new XMLHttpRequest();x.open('GET','/'+p+'?key='+K);"
                + "x.onload=function(){f&&f(x.responseText)};x.send()}"
                + "function st(){g('status',function(t){try{t=JSON.stringify(JSON.parse(t),null,1)}catch(e){}"
                + "document.getElementById('s').textContent=t})}"
                + "function c(p){g(p,function(){setTimeout(st,600)})}st();setInterval(st,5000);</script>"
                + "</body></html>";
    }

    private static String escHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ---------- IP ----------

    /** The Wi-Fi IP; otherwise the first non-loopback IPv4. */
    @SuppressWarnings("deprecation")
    public static String ipAddress(Context c) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            int ip = wm.getConnectionInfo().getIpAddress();
            if (ip != 0) {
                return String.format(Locale.US, "%d.%d.%d.%d", ip & 0xff, (ip >> 8) & 0xff, (ip >> 16) & 0xff,
                        (ip >> 24) & 0xff);
            }
        } catch (Exception ignored) {
        }
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!a.isLoopbackAddress() && a instanceof Inet4Address) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "?";
    }
}
