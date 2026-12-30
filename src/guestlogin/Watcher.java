package guestlogin;

import android.hardware.display.DisplayManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;

/**
 * Sleeps until Android reports a change on the Wi-Fi, the screen turns on, or a check is due.
 * Everything runs on one thread, so two logins can never overlap.
 */
final class Watcher {
    private final Files files;
    private final Phone phone;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, String> state;
    private final Deque<Long> sends = new ArrayDeque<>();
    private final Runnable check = () -> look(null);
    private Network wifi;
    private boolean captive;
    private int failures;
    private String told = "";
    private long due = Long.MAX_VALUE;

    private Watcher(Files files, Phone phone) {
        this.files = files;
        this.phone = phone;
        state = files.read("state");
        state.remove("done");
        // After a restart, still remember what was sent in the last hour.
        for (String s : state.getOrDefault("sends", "").split(",")) if (s.matches("\\d{1,18}")) sends.add(Long.parseLong(s));
    }

    static void run(Files files, Phone phone) throws Exception {
        RandomAccessFile lockFile = new RandomAccessFile(new File(files.dir, "lock"), "rw");
        FileLock lock = lockFile.getChannel().tryLock();
        if (lock == null) System.exit(0);
        Watcher w = new Watcher(files, phone);
        FileObserver requests = w.listen();
        files.log("Started");
        Looper.loop();
        // Not reached. Named here so that neither is collected while the loop runs.
        requests.stopWatching();
        lock.release();
    }

    private FileObserver listen() {
        phone.net.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
                new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) {
                wifi = n;
                captive = false;
                failures = 0;
                soon(1500);
            }
            @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {
                boolean now = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL);
                if (!n.equals(wifi) || now == captive) return;
                captive = now;
                // Failed attempts keep their own, slower timetable.
                if (now && failures == 0) soon(200);
            }
            @Override public void onLost(Network n) {
                if (!n.equals(wifi)) return;
                wifi = null;
                soon(1500);
                handler.postDelayed(() -> {
                    // Android rejoins saved networks itself. A scan makes it look sooner.
                    if (wifi == null) Phone.run("cmd", "wifi", "start-scan");
                }, Rules.MINUTE);
            }
        }, handler);

        DisplayManager displays = phone.context.getSystemService(DisplayManager.class);
        displays.registerDisplayListener(new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int id) {}
            @Override public void onDisplayRemoved(int id) {}
            @Override public void onDisplayChanged(int id) {
                // Timers stand still while the phone sleeps, so catch up when it wakes.
                if (id != Display.DEFAULT_DISPLAY || SystemClock.elapsedRealtime() < due) return;
                Display d = displays.getDisplay(id);
                if (d != null && d.getState() == Display.STATE_ON) soon(500);
            }
        }, handler);

        FileObserver requests = new FileObserver(files.dir, FileObserver.MOVED_TO) {
            @Override public void onEvent(int event, String name) {
                if ("request".equals(name)) handler.post(Watcher.this::answer);
            }
        };
        requests.startWatching();
        // Android's first report takes a moment, and a request may already be waiting.
        wifi = phone.wifi();
        handler.post(this::answer);
        soon(3000);
        return requests;
    }

    private void soon(long delay) {
        handler.removeCallbacks(check);
        handler.postDelayed(check, delay);
        due = SystemClock.elapsedRealtime() + delay;
    }

    private void answer() {
        String id = files.read("request").getOrDefault("id", "");
        new File(files.dir, "request").delete();
        if (!id.isEmpty()) look(id);
    }

    /** request is set when the user asked for a login, and unset for the module's own checks. */
    private void look(String request) {
        handler.removeCallbacks(check);
        due = Long.MAX_VALUE;
        long next = 0;
        try {
            next = step(request != null);
        } catch (RuntimeException e) {
            files.log("Check failed: " + e.getClass().getSimpleName());
            next = Rules.retry(++failures);
        }
        if (next > 0) soon(next);
        if (request != null) state.put("done", request);
        save();
    }

    /** Returns how long to wait before looking again, or 0 to wait for a change on the Wi-Fi. */
    private long step(boolean asked) {
        Map<String, String> config = files.read("config");
        Network n = wifi;
        if (config.isEmpty()) return show("SETUP", "Not set up yet");
        if (n == null) return show("AWAY", "Not connected to Wi-Fi");
        String ssid = phone.ssid(n), wanted = config.get("ssid");
        if (ssid == null) return show("AWAY", "Could not read the Wi-Fi name") + Rules.retry(++failures);
        if (!ssid.equals(wanted)) return show("AWAY", "On a different Wi-Fi");

        Portal portal = new Portal(Phone.wire(n));
        long now = System.currentTimeMillis();
        state.put("lastCheck", "" + now);
        switch (portal.check()) {
            case ONLINE -> { return online(false, n); }
            case SILENT -> { return failed("The Wi-Fi is not answering", false); }
            case LOCKED -> { }
        }
        if (Files.number(state, "lastLogin") > Files.number(state, "ended")) {
            // The moment it was noticed. The login may have ended earlier, while the phone was away or asleep.
            state.put("ended", "" + now);
            files.log("The last login has ended");
        }
        // A wrong password is never sent twice by itself. Saving a new one changes the secret and lifts this.
        if (config.get("secret").equals(state.get("rejected")) && !asked) return show("BLOCKED", state.get("error"));
        if (!Rules.maySend(sends, now)) return failed("Too many tries in the last hour. It will try again later", true);

        String password;
        try {
            password = Vault.open(config.get("secret"));
        } catch (Exception e) {
            return blocked("The saved password could not be opened. Set it up again", config);
        }
        show("BUSY", "Signing in");
        sends.add(now);
        while (sends.size() > Rules.MAX_SENDS_PER_HOUR) sends.removeFirst();
        save();
        Portal.Result r = portal.signIn(config.get("origin"), password);
        return switch (r.outcome()) {
            case SIGNED_IN -> online(true, n);
            case ALREADY_ONLINE -> online(false, n);
            case WRONG_PASSWORD -> blocked("The portal did not accept the password. Check it and save it again", config);
            case OTHER_ADDRESS -> failed("The login page is at a different address, so the password was not sent. " + r.detail(), true);
            case OTHER_PAGE -> failed("The login page has changed, so the password was not sent. Sign in by hand", true);
            case REFUSED -> failed(r.detail(), true);
            case NO_ANSWER -> failed(r.detail(), false);
        };
    }

    private long online(boolean signedIn, Network n) {
        long now = System.currentTimeMillis();
        failures = 0;
        if (signedIn) {
            state.put("lastLogin", "" + now);
            state.put("expires", "" + (now + Rules.SESSION));
            files.log("Signed in");
            // Makes Android check again now, so the phone starts using this Wi-Fi straight away.
            phone.net.reportNetworkConnectivity(n, true);
        }
        if (!told.isEmpty()) Phone.notify("You're online again.");
        told = "";
        state.remove("error");
        state.remove("rejected");
        show("ONLINE", "Signed in");
        return Rules.nextCheck(now, Files.number(state, "expires"));
    }

    private long blocked(String why, Map<String, String> config) {
        state.put("rejected", config.get("secret"));
        problem(why);
        tell(why);
        return show("BLOCKED", why);
    }

    /** serious problems are reported at once. Others may just be a weak signal, so only after three in a row. */
    private long failed(String why, boolean serious) {
        failures++;
        problem(why);
        if (serious || failures >= 3) tell(why);
        show("ERROR", why);
        return Rules.retry(failures);
    }

    private void problem(String why) {
        if (!why.equals(state.get("error"))) files.log(why);
        state.put("error", why);
        state.put("errorAt", "" + System.currentTimeMillis());
    }

    private void tell(String why) {
        if (why.equals(told)) return;
        told = why;
        Phone.notify(why + ".");
    }

    private long show(String name, String message) {
        state.put("state", name);
        state.put("message", message);
        return 0;
    }

    private void save() {
        state.put("sends", String.join(",", sends.stream().map(String::valueOf).toList()));
        try {
            files.write("state", state);
        } catch (IOException e) {
            files.log("Could not save the status: " + e.getClass().getSimpleName());
        }
    }
}
