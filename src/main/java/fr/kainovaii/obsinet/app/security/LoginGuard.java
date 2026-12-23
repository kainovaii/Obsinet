package fr.kainovaii.obsinet.app.security;

import com.obsidian.core.security.auth.Auth;
import com.obsidian.core.security.auth.LoginLockedException;
import com.obsidian.core.security.auth.LoginRateLimiter;
import fr.kainovaii.obsinet.app.models.User;
import fr.kainovaii.obsinet.app.repository.UserRepository;
import spark.Request;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Login rules for an app behind a reverse proxy.
 * Admin accounts are refused through the proxy, and failures are counted per visitor instead of per proxy.
 */
public class LoginGuard
{
    private static final int MAX_FAILURES = 5;
    private static final long LOCK_MS = 15 * 60 * 1000;
    private static final Map<String, Failures> VISITORS = new ConcurrentHashMap<>();

    private final UserRepository users;

    public LoginGuard(UserRepository users)
    {
        this.users = users;
    }

    private record Failures(int count, long since) {}

    /**
     * Signs the visitor in.
     *
     * @return true on success, false on wrong credentials or an admin account used through the proxy
     * @throws LoginLockedException after too many failures
     */
    public boolean login(Request request, String username, String password)
    {
        String name = username == null ? "" : username.trim();
        String secret = password == null ? "" : password;
        if (!Visitor.isProxied(request)) return Auth.login(name, secret);

        String visitor = visitor(request);
        if (isLocked(visitor)) throw new LoginLockedException("Too many failed attempts. Try again in 15 minutes.");

        User user = users.findByUsername(name);
        boolean allowed = user != null && !"ADMIN".equals(user.getRole());
        if (allowed && Auth.login(name, secret)) {
            VISITORS.remove(visitor);
            return true;
        }

        recordFailure(visitor);
        LoginRateLimiter.recordSuccess(request.ip(), "");
        return false;
    }

    /**
     * Key used to count failures: the address, or its /64 for IPv6.
     */
    static String visitor(Request request)
    {
        String address = Visitor.address(request);
        if (!address.contains(":")) return address;
        try {
            if (InetAddress.getByName(address) instanceof Inet6Address v6) {
                byte[] b = v6.getAddress();
                StringBuilder network = new StringBuilder();
                for (int i = 0; i < 8; i++) network.append(String.format("%02x", b[i]));
                return network.append("/64").toString();
            }
        } catch (UnknownHostException ignored) {
        }
        return address;
    }

    private static boolean isLocked(String visitor)
    {
        Failures f = VISITORS.get(visitor);
        return f != null && f.count() >= MAX_FAILURES && System.currentTimeMillis() - f.since() < LOCK_MS;
    }

    private static void recordFailure(String visitor)
    {
        long now = System.currentTimeMillis();
        VISITORS.values().removeIf(f -> now - f.since() >= LOCK_MS);
        VISITORS.merge(visitor, new Failures(1, now), (old, one) -> new Failures(old.count() + 1, now));
    }
}
