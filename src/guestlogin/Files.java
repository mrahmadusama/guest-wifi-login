package guestlogin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Small name=value files in the module's private folder. The start script sets a umask that keeps others out. */
final class Files {
    final File dir;
    Files(String dir) { this.dir = new File(dir); }

    Map<String, String> read(String name) {
        Map<String, String> m = new LinkedHashMap<>();
        try {
            for (String line : java.nio.file.Files.readAllLines(path(name), StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq > 0) m.put(line.substring(0, eq), line.substring(eq + 1));
            }
        } catch (IOException e) {
            m.clear();
        }
        return m;
    }

    void write(String name, Map<String, String> values) throws IOException {
        StringBuilder b = new StringBuilder();
        values.forEach((k, v) -> b.append(k).append('=').append(v.replaceAll("[\\r\\n]+", " ")).append('\n'));
        Path tmp = path(name + ".tmp");
        java.nio.file.Files.write(tmp, b.toString().getBytes(StandardCharsets.UTF_8));
        java.nio.file.Files.move(tmp, path(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Never call this with anything taken from a login address: it would hold the password. */
    void log(String text) {
        try {
            Path p = path("log");
            if (p.toFile().length() > 64 * 1024) java.nio.file.Files.move(p, path("log.old"), StandardCopyOption.REPLACE_EXISTING);
            String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date()) + "  " + text.replaceAll("[\\r\\n]+", " ") + "\n";
            java.nio.file.Files.write(p, line.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // A full disk must not stop the login.
        }
    }

    static long number(Map<String, String> m, String key) {
        try { return Long.parseLong(m.getOrDefault(key, "0")); } catch (NumberFormatException e) { return 0; }
    }

    static List<String> stdin() throws IOException {
        return new java.io.BufferedReader(new java.io.InputStreamReader(System.in, StandardCharsets.UTF_8)).lines().toList();
    }

    private Path path(String name) { return new File(dir, name).toPath(); }
}
