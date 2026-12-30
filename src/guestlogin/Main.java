package guestlogin;

import android.net.Network;
import android.os.Looper;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Started by ctl.sh. The password only ever arrives on standard input. */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        int code = 1;
        try {
            Looper.prepareMainLooper();
            Files files = new Files(args[1]);
            switch (args[0]) {
                case "watch" -> { Watcher.run(files, new Phone()); return; }
                case "find" -> code = find(new Phone());
                case "save" -> code = save(files, Files.stdin());
                case "forget" -> { Vault.forget(); code = 0; }
                default -> System.out.println("error=Unknown command");
            }
        } catch (Throwable t) {
            // Only the kind of problem. Messages could carry an address or typed text.
            System.out.println("error=Something went wrong (" + t.getClass().getSimpleName() + ")");
        }
        System.out.flush();
        System.exit(code);
    }

    /** For setup: which Wi-Fi is this, and where is its login page? Sends no password. */
    private static int find(Phone phone) {
        Network n = phone.wifi();
        String ssid = n == null ? null : phone.ssid(n);
        if (ssid == null) { System.out.println("error=Connect to the guest Wi-Fi first"); return 1; }
        System.out.println("ssid=" + ssid);
        try {
            System.out.println("origin=" + new Portal(Phone.wire(n)).find(null).origin());
            return 0;
        } catch (Portal.Stop s) {
            System.out.println("outcome=" + s.result.outcome());
            System.out.println("error=" + s.result.detail());
            return 1;
        }
    }

    /** Standard input: Wi-Fi name, login page address, password, one per line. */
    private static int save(Files files, List<String> in) throws Exception {
        if (in.size() != 3 || in.get(0).isEmpty() || in.get(2).isEmpty()) { System.out.println("error=Fill in every field"); return 1; }
        String origin;
        try {
            origin = Portal.origin(URI.create(in.get(1).trim()));
        } catch (IllegalArgumentException e) {
            System.out.println("error=That login page address is not valid");
            return 1;
        }
        if (!origin.startsWith("http://")) { System.out.println("error=This module only works with login pages that start with http://"); return 1; }
        Map<String, String> config = new LinkedHashMap<>();
        config.put("ssid", in.get(0));
        config.put("origin", origin);
        config.put("secret", Vault.lock(in.get(2)));
        files.write("config", config);
        files.log("Setup saved for \"" + in.get(0) + "\" at " + origin);
        System.out.println("saved=1");
        return 0;
    }
}
