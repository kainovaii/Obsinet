package fr.kainovaii.obsinet.app.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Configuration lookup: real environment variables first, then the ".env" file of the working directory.
 * (A .env file is not part of the process environment, so System.getenv() alone never sees it.)
 */
public final class EnvConfig
{
    private static volatile Map<String, String> fileValues;

    private EnvConfig() {}

    /** Value of the key, trimmed, or "" when unset. */
    public static String get(String key)
    {
        String v = System.getenv(key);
        if (v != null && !v.isBlank()) return v.trim();
        String f = file().get(key);
        return f == null ? "" : f;
    }

    /** ".env" in the working directory, else next to the jar (where Obsidian generates it). */
    private static Path locate()
    {
        Path cwd = Path.of(".env");
        if (Files.isRegularFile(cwd)) return cwd;
        try
        {
            Path jar = Path.of(EnvConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path dir = Files.isDirectory(jar) ? jar : jar.getParent();
            for (int i = 0; dir != null && i < 3; i++, dir = dir.getParent())   // jar dir, or target/classes and up
            {
                Path p = dir.resolve(".env");
                if (Files.isRegularFile(p)) return p;
            }
        }
        catch (Exception ignored) {}
        return null;
    }

    private static Map<String, String> file()
    {
        Map<String, String> m = fileValues;
        if (m != null) return m;
        synchronized (EnvConfig.class)
        {
            if (fileValues != null) return fileValues;
            Map<String, String> out = new HashMap<>();
            try
            {
                Path p = locate();
                if (p != null)
                {
                    for (String line : Files.readAllLines(p))
                    {
                        String l = line.trim();
                        if (l.isEmpty() || l.startsWith("#")) continue;
                        if (l.startsWith("export ")) l = l.substring(7).trim();
                        int eq = l.indexOf('=');
                        if (eq <= 0) continue;
                        String k = l.substring(0, eq).trim();
                        String v = l.substring(eq + 1).trim();
                        if (v.length() >= 2 && ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'"))))
                            v = v.substring(1, v.length() - 1);
                        out.put(k, v);
                    }
                }
            }
            catch (Exception ignored) {}
            fileValues = out;
            return out;
        }
    }
}
