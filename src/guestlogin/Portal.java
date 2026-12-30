package guestlogin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The guest portal conversation. Plain Java, so the tests can run it on a computer. */
final class Portal {
    /** Opens connections over the guest Wi-Fi and nothing else. */
    interface Wire { Socket connect(String host, int port) throws IOException; }

    enum Net { ONLINE, LOCKED, SILENT }
    enum Outcome { SIGNED_IN, ALREADY_ONLINE, WRONG_PASSWORD, OTHER_ADDRESS, OTHER_PAGE, REFUSED, NO_ANSWER }

    record Reply(int status, Map<String, String> headers, String body) {}
    record Result(Outcome outcome, String detail) {}
    /** The login page and where it lives. origin is scheme://host[:port]. */
    record Page(URI url, String origin, String body) {}

    static final class Stop extends Exception {
        private static final long serialVersionUID = 1;
        final transient Result result;
        Stop(Outcome o, String detail) { super(detail); result = new Result(o, detail); }
    }

    static final URI PROBE = URI.create("http://connectivitycheck.gstatic.com/generate_204");
    private static final String AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36";
    private static final int MAX_BODY = 1 << 20, MAX_HOPS = 8;

    private final Wire wire;
    private final Map<String, String> cookies = new LinkedHashMap<>();
    private String cookieOrigin = "";
    private Reply lastProbe;
    /** Milliseconds between checks after signing in. Tests shorten it. */
    long settle = 1000;

    Portal(Wire wire) { this.wire = wire; }

    // ---- The three things the module does ----

    Net check() {
        try {
            lastProbe = get(PROBE);
        } catch (IOException e) {
            return Net.SILENT;
        }
        return lastProbe.status == 204 ? Net.ONLINE : Net.LOCKED;
    }

    /** Finds the login page. When approved is set, no other address is ever contacted. Sends no password. */
    Page find(String approved) throws Stop {
        Net net = check();
        if (net == Net.ONLINE) throw new Stop(Outcome.ALREADY_ONLINE, "");
        if (net == Net.SILENT) throw new Stop(Outcome.NO_ANSWER, "The Wi-Fi is not answering");
        URI url = PROBE;
        Reply reply = lastProbe;
        try {
            for (int hop = 0; hop < MAX_HOPS; hop++) {
                if (hop > 0 && isLoginPage(reply.body)) return new Page(url, origin(url), reply.body);
                String next = redirect(reply);
                if (next == null) break;
                url = resolve(url, next);
                if (approved != null && !approved.equals(origin(url)))
                    throw new Stop(Outcome.OTHER_ADDRESS, "The Wi-Fi sent us to " + origin(url));
                reply = get(url);
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new Stop(Outcome.NO_ANSWER, "The login page did not load");
        }
        throw new Stop(Outcome.OTHER_PAGE, "The login page is not the one this module knows");
    }

    Result signIn(String approved, String password) {
        try {
            Page page = find(approved);
            URI url = loginUrl(page, password);
            Reply reply = get(url);
            // The portal may finish the login on a further page of its own. Never follow it elsewhere.
            for (int hop = 0; hop < MAX_HOPS && !isLoginPage(reply.body); hop++) {
                String next = redirect(reply);
                if (next == null) break;
                url = resolve(url, next);
                if (!approved.equals(origin(url))) break;
                reply = get(url);
            }
            if ("true".equals(var(reply.body, "invalidGuestPass"))) return new Result(Outcome.WRONG_PASSWORD, "");
            for (int i = 0; i < 6; i++) {
                if (check() == Net.ONLINE) return new Result(Outcome.SIGNED_IN, "");
                Thread.sleep(settle);
            }
            return new Result(Outcome.REFUSED, message(reply.body, password));
        } catch (Stop s) {
            return s.result;
        } catch (IOException | IllegalArgumentException e) {
            // Never pass on the exception text: it can contain the address, and so the password.
            return new Result(Outcome.NO_ANSWER, "The login page stopped answering");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(Outcome.NO_ANSWER, "Interrupted");
        }
    }

    // ---- Reading pages ----

    /** The Ruckus guest-pass page, asking for one password and nothing more. */
    static boolean isLoginPage(String body) {
        return "guestpass".equals(var(body, "authBy")) && !"true".equals(var(body, "showTerm"))
                && body.contains("main_selfGuestPass");
    }

    /** The value of a script line such as: var name = "value"; */
    static String var(String body, String name) {
        Matcher m = Pattern.compile("\\bvar\\s+" + name + "\\s*=\\s*(?:\"([^\"\\r\\n]*)\"|'([^'\\r\\n]*)')").matcher(body);
        if (!m.find()) return null;
        return m.group(1) != null ? m.group(1) : m.group(2);
    }

    static String redirect(Reply r) {
        String location = r.headers.get("location");
        if (location != null && r.status >= 300 && r.status < 400) return location.trim();
        Matcher meta = Pattern.compile("(?is)<meta[^>]*http-equiv\\s*=\\s*[\"']?refresh\\b.*?\\burl\\s*=\\s*[\"']?([^\"'>\\s]+)").matcher(r.body);
        if (meta.find()) return meta.group(1).replace("&amp;", "&");
        Matcher js = Pattern.compile("(?i)\\blocation(?:\\.href)?\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)')").matcher(r.body);
        if (js.find()) return js.group(1) != null ? js.group(1) : js.group(2);
        return null;
    }

    static URI loginUrl(Page page, String password) {
        String cookie = var(page.body, "cookie"), back = var(page.body, "redirecturl");
        return page.url.resolve("login.jsp?cookie=" + clean(cookie == null ? "" : cookie)
                + "&redirecturl=" + clean(back == null ? "" : back)
                + "&ok=ok&key=" + URLEncoder.encode(password, StandardCharsets.UTF_8).replace("+", "%20")
                + "&reqType=selfguestpass");
    }

    /** A short reason from the page, if it gave one. Never one that repeats the password. */
    private static String message(String body, String password) {
        Matcher m = Pattern.compile("form\\.errmsg\\s*=\\s*['\"]([^'\"\\r\\n]{1,120})").matcher(body);
        return m.find() && !m.group(1).contains(password) ? "The portal said: " + m.group(1) : "The portal did not let the phone online";
    }

    // ---- Addresses ----

    /** scheme://host[:port], or an exception if it is not a plain web address. */
    static String origin(URI u) {
        String s = u.getScheme(), h = u.getHost();
        if (s == null || h == null || u.getRawUserInfo() != null || !(s.equalsIgnoreCase("http") || s.equalsIgnoreCase("https")))
            throw new IllegalArgumentException("Not a web address");
        int p = u.getPort();
        boolean usual = p < 0 || p == (s.equalsIgnoreCase("https") ? 443 : 80);
        return s.toLowerCase(java.util.Locale.ROOT) + "://" + h.toLowerCase(java.util.Locale.ROOT) + (usual ? "" : ":" + p);
    }

    private static URI resolve(URI from, String to) {
        URI u = from.resolve(clean(to));
        origin(u);
        return u;
    }

    /** Makes text from a page safe to put in a request line. */
    static String clean(String s) {
        StringBuilder b = new StringBuilder();
        for (byte raw : s.getBytes(StandardCharsets.UTF_8)) {
            int c = raw & 0xff;
            if (c <= 0x20 || c >= 0x7f || "\"<>\\^`{|}".indexOf(c) >= 0) b.append(String.format("%%%02X", c));
            else b.append((char) c);
        }
        return b.toString();
    }

    // ---- A very small HTTP client ----

    private Reply get(URI url) throws IOException {
        String origin = origin(url);
        // Only plain HTTP is spoken. An HTTPS portal is a different portal, so stop rather than guess.
        if (!origin.startsWith("http://")) throw new IOException("HTTPS is not supported");
        int port = url.getPort() < 0 ? 80 : url.getPort();
        String path = (url.getRawPath() == null || url.getRawPath().isEmpty() ? "/" : url.getRawPath())
                + (url.getRawQuery() == null ? "" : "?" + url.getRawQuery());
        StringBuilder req = new StringBuilder("GET " + path + " HTTP/1.0\r\nHost: " + origin.substring(7)
                + "\r\nUser-Agent: " + AGENT + "\r\nAccept: text/html,*/*\r\nConnection: close\r\n");
        if (origin.equals(cookieOrigin) && !cookies.isEmpty()) {
            StringBuilder c = new StringBuilder();
            cookies.forEach((k, v) -> c.append(c.length() == 0 ? "" : "; ").append(k).append('=').append(v));
            req.append("Cookie: ").append(c).append("\r\n");
        }
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (Socket s = wire.connect(url.getHost(), port)) {
            s.setSoTimeout(8000);
            s.getOutputStream().write(req.append("\r\n").toString().getBytes(StandardCharsets.ISO_8859_1));
            InputStream in = s.getInputStream();
            byte[] buf = new byte[8192];
            long end = System.nanoTime() + 15_000_000_000L;
            for (int n; (n = in.read(buf)) > 0; ) {
                raw.write(buf, 0, n);
                if (raw.size() > MAX_BODY || System.nanoTime() > end) throw new IOException("Reply too long");
            }
        }
        Reply reply = parse(raw.toByteArray());
        if (!url.equals(PROBE)) remember(origin, reply.headers.get("set-cookie"));
        return reply;
    }

    private void remember(String origin, String setCookie) {
        if (setCookie == null) return;
        if (!origin.equals(cookieOrigin)) { cookies.clear(); cookieOrigin = origin; }
        for (String line : setCookie.split("\n")) {
            String pair = line.split(";", 2)[0];
            int eq = pair.indexOf('=');
            if (eq > 0) cookies.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
        }
    }

    static Reply parse(byte[] raw) throws IOException {
        String all = new String(raw, StandardCharsets.ISO_8859_1);
        int split = all.indexOf("\r\n\r\n");
        if (split < 0) throw new IOException("Incomplete reply");
        String[] lines = all.substring(0, split).split("\r\n");
        Matcher m = Pattern.compile("HTTP/1\\.[01] (\\d{3})\\b.*").matcher(lines[0]);
        if (!m.matches()) throw new IOException("Not a web reply");
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(':');
            if (c > 0) headers.merge(lines[i].substring(0, c).trim().toLowerCase(java.util.Locale.ROOT), lines[i].substring(c + 1).trim(), (a, b) -> a + "\n" + b);
        }
        String body = all.substring(split + 4);
        if ("chunked".equalsIgnoreCase(headers.get("transfer-encoding"))) body = unchunk(body);
        return new Reply(Integer.parseInt(m.group(1)), headers, new String(body.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
    }

    private static String unchunk(String s) throws IOException {
        StringBuilder out = new StringBuilder();
        for (int at = 0; ; ) {
            int eol = s.indexOf("\r\n", at);
            if (eol < 0) throw new IOException("Broken reply");
            int n;
            try { n = Integer.parseInt(s.substring(at, eol).split(";")[0].trim(), 16); }
            catch (NumberFormatException e) { throw new IOException("Broken reply"); }
            if (n == 0) return out.toString();
            at = eol + 2;
            if (n < 0 || at + n > s.length()) throw new IOException("Broken reply");
            out.append(s, at, at + n);
            at += n + 2;
        }
    }
}
