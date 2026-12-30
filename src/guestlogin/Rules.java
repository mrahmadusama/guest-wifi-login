package guestlogin;

import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Decisions with no phone in them, so the tests can check them on a computer. */
final class Rules {
    static final long SECOND = 1000, MINUTE = 60 * SECOND, HOUR = 60 * MINUTE, SESSION = 24 * HOUR;
    static final int MAX_SENDS_PER_HOUR = 5;
    private static final long[] RETRY = {10 * SECOND, 30 * SECOND, 2 * MINUTE, 5 * MINUTE, 15 * MINUTE};

    private Rules() {}

    /** How long to wait after the nth failure in a row, counting from 1. */
    static long retry(int failures) { return RETRY[Math.max(0, Math.min(failures, RETRY.length) - 1)]; }

    /** When to look again while online. expires is 0 when unknown. */
    static long nextCheck(long now, long expires) {
        long left = expires - now;
        if (left > 0) return Math.min(15 * MINUTE, left + 5 * SECOND);
        return left > -10 * MINUTE ? MINUTE : 15 * MINUTE;
    }

    /** Stops a misbehaving portal from drawing the password out again and again. */
    static boolean maySend(Collection<Long> sends, long now) {
        return sends.stream().filter(t -> t <= now && now - t < HOUR).count() < MAX_SENDS_PER_HOUR;
    }

    /**
     * The name of the Wi-Fi that owns this phone address, from "cmd wifi status".
     * Matching on the address keeps two Wi-Fi connections at once from being mixed up.
     */
    static String ssid(String status, List<String> addresses) {
        Matcher m = Pattern.compile("(?m)^WifiInfo: SSID: \"(.*)\", BSSID: [0-9a-f:]{17}, .*?\\bIP: /([0-9.]+),").matcher(status);
        while (m.find()) if (addresses.contains(m.group(2))) return m.group(1);
        return null;
    }
}
