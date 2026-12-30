package guestlogin;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

/** Runs the real login code against a copy of how the guest portal behaved. */
public final class PortalTest {
    static final String HOST = "192.0.2.20", ORIGIN = "http://" + HOST, PASS = "test pass+&#%é";
    static int failed, passed;

    static void check(String what, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAILED: " + what); }
    }

    /** Stands in for the whole Wi-Fi: it answers for every address, as the real gateway does. */
    static final class Wifi implements AutoCloseable {
        final HttpServer server;
        final List<String> asked = new ArrayList<>();
        boolean online, opens = true, terms, viaFurtherPage;
        String sendsTo = ORIGIN, error = "";

        Wifi() throws Exception {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", this::handle);
            server.setExecutor(Executors.newCachedThreadPool(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; }));
            server.start();
        }

        Portal portal() {
            Portal p = new Portal((host, port) -> new Socket(InetAddress.getLoopbackAddress(), server.getAddress().getPort()));
            p.settle = 1;
            return p;
        }

        synchronized void handle(HttpExchange x) {
            try {
                String host = x.getRequestHeaders().getFirst("Host"), path = x.getRequestURI().getPath(), query = x.getRequestURI().getRawQuery();
                asked.add(host + x.getRequestURI());
                if (!host.equals(HOST)) {
                    if (online && path.equals("/generate_204")) { x.sendResponseHeaders(204, -1); x.close(); return; }
                    String to = sendsTo + "/user/index.jsp?url=http://www.google.com";
                    send(x, 200, "<!DOCTYPE html><html lang=\"en\"><head><meta http-equiv='refresh' content='0;url=\"" + to + "\"'><title>Redirecting to Gateway</title></head><body onload=\"location.href='" + to + "';\"></body></html>");
                } else if (path.equals("/user/index.jsp")) {
                    x.getResponseHeaders().add("Set-Cookie", "-ejs-session-=abc; path=/;;");
                    send(x, 200, "<html><head><meta http-equiv='refresh' content='0;url=\"/user/guest_proxy.jsp?cookie=&redirecturl=http%3a%2f%2fwww.google.com\"'></head></html>");
                } else if (path.equals("/user/guest_proxy.jsp")) {
                    x.getResponseHeaders().add("Location", ORIGIN + "/selfguestpass/login.jsp?" + query);
                    send(x, 302, "moved");
                } else if (path.equals("/user/done.jsp")) {
                    online = opens;
                    x.getResponseHeaders().add("Location", "http://www.google.com/");
                    send(x, 302, "");
                } else {
                    boolean tried = query.contains("&ok=ok&"), right = query.contains("&key=test%20pass%2B%26%23%25%C3%A9&reqType=selfguestpass");
                    boolean session = "-ejs-session-=abc".equals(x.getRequestHeaders().getFirst("Cookie"));
                    if (tried && right && session && viaFurtherPage) { x.getResponseHeaders().add("Location", "/user/done.jsp"); send(x, 302, ""); return; }
                    if (tried && right && session) online = opens;
                    send(x, 200, "<html><link href=\"/assets/css/main_selfGuestPass.css\"><script>\nvar invalidGuestPass = \"" + (tried && !right)
                            + "\";\nvar authBy='guestpass';\nvar showTerm = '" + terms + "' || 'false';\nvar cookie = \"\";\nvar redirecturl = \"http://www.google.com\";\nform.errmsg = '" + error + "';\nlocation.href = result.data;</script></html>");
                }
            } catch (Exception e) {
                x.close();
            }
        }

        static void send(HttpExchange x, int status, String body) throws Exception {
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
            x.getResponseBody().write(b);
            x.close();
        }

        boolean sentPassword() { return asked.stream().anyMatch(a -> a.contains("key=")); }
        @Override public void close() { server.stop(0); }
    }

    interface Case { void run(Wifi w) throws Exception; }
    static void with(Case c) throws Exception { try (Wifi w = new Wifi()) { c.run(w); } }

    public static void main(String[] args) throws Exception {
        with(w -> {
            check("locked before login", w.portal().check() == Portal.Net.LOCKED);
            check("setup finds the login page", w.portal().find(null).origin().equals(ORIGIN));
            check("setup sends no password", !w.sentPassword());
            check("signs in", w.portal().signIn(ORIGIN, PASS).outcome() == Portal.Outcome.SIGNED_IN);
            check("online after login", w.portal().check() == Portal.Net.ONLINE);
            w.asked.clear();
            check("does nothing when online", w.portal().signIn(ORIGIN, PASS).outcome() == Portal.Outcome.ALREADY_ONLINE && !w.sentPassword());
        });
        with(w -> { w.viaFurtherPage = true; check("signs in through a further page", w.portal().signIn(ORIGIN, PASS).outcome() == Portal.Outcome.SIGNED_IN); });
        with(w -> check("wrong password", w.portal().signIn(ORIGIN, "nope").outcome() == Portal.Outcome.WRONG_PASSWORD));
        with(w -> {
            w.sendsTo = "http://10.6.6.6";
            check("other address refused", w.portal().signIn(ORIGIN, PASS).outcome() == Portal.Outcome.OTHER_ADDRESS && !w.sentPassword());
            check("other address never contacted", w.asked.stream().noneMatch(a -> a.startsWith("10.6.6.6")));
        });
        with(w -> { w.sendsTo = "http://" + HOST + ".evil.example"; check("look-alike address refused", w.portal().signIn(ORIGIN, PASS).outcome() == Portal.Outcome.OTHER_ADDRESS && !w.sentPassword()); });
        with(w -> { w.sendsTo = ORIGIN + ":8080"; check("other port refused", w.portal().signIn(ORIGIN, PASS).outcome() == Portal.Outcome.OTHER_ADDRESS && !w.sentPassword()); });
        with(w -> { w.sendsTo = "http://" + HOST + "@10.6.6.6"; check("disguised address refused", w.portal().signIn(ORIGIN, PASS).outcome() != Portal.Outcome.SIGNED_IN && !w.sentPassword()); });
        with(w -> { w.terms = true; check("stops at a terms box", w.portal().signIn(ORIGIN, PASS).outcome() == Portal.Outcome.OTHER_PAGE && !w.sentPassword()); });
        with(w -> {
            w.opens = false; w.error = "Device limit reached";
            Portal.Result r = w.portal().signIn(ORIGIN, PASS);
            check("reports a refusal with its reason", r.outcome() == Portal.Outcome.REFUSED && r.detail().endsWith("Device limit reached"));
            w.error = "bad nope";
            check("never repeats the password", !w.portal().signIn(ORIGIN, "nope").detail().contains("nope"));
        });
        Portal dead = new Portal((h, p) -> { throw new java.io.IOException("http://x/?key=" + PASS); });
        check("silent network", dead.check() == Portal.Net.SILENT);
        check("no password in errors", !dead.signIn(ORIGIN, PASS).detail().contains(PASS));

        Portal.Reply r = Portal.parse("HTTP/1.0 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nfalse\r\n3;x=y\r\nabc\r\n0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
        check("joins chunks", r.body().equals("falseabc"));
        check("line breaks cannot enter a request", !Portal.clean("a\r\nHost: b").matches("(?s).*[\\r\\n ].*"));
        check("origin drops the usual port", Portal.origin(URI.create("HTTP://Example.COM:80/a")).equals("http://example.com"));

        long now = 1_000_000_000_000L;
        check("first retry", Rules.retry(1) == 10_000);
        check("slowest retry", Rules.retry(99) == 15 * Rules.MINUTE);
        check("checks right after expiry", Rules.nextCheck(now, now + Rules.MINUTE) == 65_000);
        check("checks seldom when long left", Rules.nextCheck(now, now + Rules.HOUR) == 15 * Rules.MINUTE);
        check("checks often just after expiry", Rules.nextCheck(now, now - Rules.MINUTE) == Rules.MINUTE);
        check("calms down later", Rules.nextCheck(now, now - Rules.HOUR) == 15 * Rules.MINUTE && Rules.nextCheck(now, 0) == 15 * Rules.MINUTE);
        check("limits password sends", !Rules.maySend(List.of(now, now, now, now, now), now) && Rules.maySend(List.of(now, now, now, now, now - 2 * Rules.HOUR), now));

        String s = "Wifi is connected to \"Guest\"\nWifiInfo: SSID: \"Guest\", BSSID: 02:00:00:00:00:01, MAC: 02:00:00:00:00:03, IP: /10.0.0.5, Security type: 0\nWifiInfo: SSID: \"Home \"x\"\", BSSID: 02:00:00:00:00:02, MAC: 02:00:00:00:00:03, IP: /10.0.0.6, Security type: 2\n";
        check("reads the Wi-Fi name", "Guest".equals(Rules.ssid(s, List.of("10.0.0.5"))));
        check("tells two connections apart", "Home \"x\"".equals(Rules.ssid(s, List.of("10.0.0.6"))));
        check("no guess without a match", Rules.ssid(s, List.of("10.0.0.7")) == null);

        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }
}
