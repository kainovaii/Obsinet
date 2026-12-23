package fr.kainovaii.obsinet.app.wireguard;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps freshly generated client configs in memory for ten minutes. They hold a private key, so they are never saved.
 */
public final class ConfigVault
{
    private static final long LIFETIME_MS = 600_000;
    private static final Map<String, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final SecureRandom RANDOM = new SecureRandom();

    private ConfigVault() {}

    public record Entry(long clientId, String name, String app, String quick, long expiresAt)
    {
        @Override
        public String toString() { return "Entry[" + name + "]"; }
    }

    /**
     * Stores the configs of a client, for the WireGuard app and for wg-quick, and returns the token of its page.
     */
    public static String put(long clientId, String name, String app, String quick)
    {
        purge();
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        ENTRIES.put(token, new Entry(clientId, name, app, quick, System.currentTimeMillis() + LIFETIME_MS));
        return token;
    }

    public static Entry find(String token)
    {
        purge();
        return token == null ? null : ENTRIES.get(token);
    }

    private static void purge()
    {
        long now = System.currentTimeMillis();
        ENTRIES.values().removeIf(e -> e.expiresAt() < now);
    }
}
