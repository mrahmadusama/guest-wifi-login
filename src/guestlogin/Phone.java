package guestlogin;

import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.IBinder;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** What the module needs from Android, reached from a shell process instead of an app. */
final class Phone {
    final Context context;
    final ConnectivityManager net;

    Phone() throws Exception {
        Object thread = Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
        context = new ShellContext((Context) thread.getClass().getMethod("getSystemContext").invoke(thread));
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "connectivity");
        Class<?> type = Class.forName("android.net.IConnectivityManager");
        Object service = Class.forName("android.net.IConnectivityManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, binder);
        net = ConnectivityManager.class.getConstructor(Context.class, type).newInstance(context, service);
    }

    /** Android checks that a caller's package matches its user, which here is the shell. */
    private static final class ShellContext extends ContextWrapper {
        ShellContext(Context base) { super(base); }
        @Override public String getPackageName() { return "com.android.shell"; }
        @Override public String getOpPackageName() { return "com.android.shell"; }
        @Override public Context getApplicationContext() { return this; }
        @Override public AttributionSource getAttributionSource() {
            return new AttributionSource.Builder(android.os.Process.myUid()).setPackageName("com.android.shell").build();
        }
    }

    @SuppressWarnings("deprecation")
    Network wifi() {
        for (Network n : net.getAllNetworks()) {
            NetworkCapabilities c = net.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return n;
        }
        return null;
    }

    String ssid(Network n) {
        LinkProperties p = net.getLinkProperties(n);
        if (p == null) return null;
        List<String> mine = p.getLinkAddresses().stream().map(LinkAddress::getAddress)
                .filter(Inet4Address.class::isInstance).map(InetAddress::getHostAddress).toList();
        return Rules.ssid(run("cmd", "wifi", "status"), mine);
    }

    /** Every connection is tied to this one network, so nothing can slip out over mobile data. */
    static Portal.Wire wire(Network n) {
        return (host, port) -> {
            InetAddress to = null;
            for (InetAddress a : lookup(n, host)) if (to == null || a instanceof Inet4Address && !(to instanceof Inet4Address)) to = a;
            if (to == null) throw new IOException("No address");
            Socket s = n.getSocketFactory().createSocket();
            try {
                s.connect(new InetSocketAddress(to, port), 8000);
                return s;
            } catch (IOException e) {
                s.close();
                throw e;
            }
        };
    }

    /**
     * Before the login, a private DNS server set on the phone cannot be reached, so names would not resolve.
     * Android's own login check has the same problem and solves it the same way.
     */
    private static InetAddress[] lookup(Network n, String host) throws IOException {
        Network plain = n;
        try {
            plain = (Network) Network.class.getMethod("getPrivateDnsBypassingCopy").invoke(n);
        } catch (ReflectiveOperationException ignored) {
            // Fall back to the phone's normal lookup.
        }
        return plain.getAllByName(host);
    }

    static void notify(String text) {
        run("cmd", "notification", "post", "-t", "Guest Wi-Fi login", "-S", "bigtext", "guest-wifi-login", text);
    }

    static String run(String... command) {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).redirectInput(new java.io.File("/dev/null")).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroy();
            return out;
        } catch (IOException e) {
            return "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
    }
}
