package fr.kainovaii.obsinet.app.wireguard;

import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Codes that let the obsinet client bring its own key for a prefix. Kept in memory, used once, valid fifteen minutes.
 */
public final class JoinCodes
{
    private static final long LIFETIME_MS = 900_000;
    private static final String LETTERS = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final int LENGTH = 26;
    private static final Map<String, Entry> CODES = new ConcurrentHashMap<>();
    private static final SecureRandom RANDOM = new SecureRandom();

    private JoinCodes() {}

    public record Entry(long clientId, long prefixId, long expiresAt) {}

    /**
     * Creates a code for a prefix, replacing its pending one.
     */
    public static synchronized String create(long clientId, long prefixId)
    {
        purge();
        CODES.values().removeIf(e -> e.prefixId() == prefixId);
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < LENGTH; i++) code.append(LETTERS.charAt(RANDOM.nextInt(LETTERS.length())));
        CODES.put(code.toString(), new Entry(clientId, prefixId, System.currentTimeMillis() + LIFETIME_MS));
        return code.toString();
    }

    /**
     * Pending code of a prefix, or null.
     */
    public static synchronized String pending(long clientId, long prefixId)
    {
        purge();
        return CODES.entrySet().stream()
                .filter(e -> e.getValue().prefixId() == prefixId && e.getValue().clientId() == clientId)
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(null);
    }

    /**
     * Takes a code out, so two requests can never use it. Null when it is unknown or expired.
     */
    public static synchronized Entry take(String code)
    {
        purge();
        return code == null ? null : CODES.remove(code);
    }

    /**
     * Gives a code back after a failure, unless a newer one exists for the prefix.
     */
    public static synchronized void restore(String code, Entry entry)
    {
        if (CODES.values().stream().noneMatch(e -> e.prefixId() == entry.prefixId())) CODES.put(code, entry);
    }

    private static void purge()
    {
        long now = System.currentTimeMillis();
        CODES.values().removeIf(e -> e.expiresAt() < now);
    }
}
