package fr.kainovaii.obsinet.app.services;

import com.obsidian.core.database.DB;
import com.obsidian.core.security.auth.Auth;
import fr.kainovaii.obsinet.app.models.Client;
import fr.kainovaii.obsinet.app.models.Invite;
import fr.kainovaii.obsinet.app.models.User;
import fr.kainovaii.obsinet.app.repository.ClientRepository;
import fr.kainovaii.obsinet.app.repository.InviteRepository;
import fr.kainovaii.obsinet.app.repository.UserRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * Client accounts. They only come from an invitation, and a client has at most one.
 */
public class AccessService
{
    public static final String ROLE = "CLIENT";

    private static final long LIFETIME_MS = 48L * 3600 * 1000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Object WRITE_LOCK = new Object();

    private final ClientRepository clients = new ClientRepository();
    private final InviteRepository invites = new InviteRepository();
    private final UserRepository users = new UserRepository();

    /**
     * Creates an invitation, replacing any pending one.
     *
     * @return the secret token, which is not stored
     */
    public String invite(long clientId)
    {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return write(() -> {
            if (clients.findBy("id", clientId) == null) throw new IllegalArgumentException("Client not found.");
            Invite previous = invites.findByClient(clientId);
            if (previous != null) previous.delete();

            Invite invite = new Invite();
            invite.set("client_id", clientId);
            invite.set("token_hash", hash(token));
            invite.set("expires_at", System.currentTimeMillis() + LIFETIME_MS);
            invite.saveIt();
            return token;
        });
    }

    /**
     * Name of the invited client, or null when the token is unknown or expired.
     */
    public String invitedName(String token)
    {
        return DB.withConnection(() -> {
            Invite invite = valid(token);
            Client client = invite == null ? null : clients.findBy("id", invite.getClientId());
            return client == null ? null : client.getName();
        });
    }

    /**
     * Uses an invitation: creates the account, replacing the client's previous one.
     */
    public void accept(String token, String username, String password, String confirmation)
    {
        String name = username == null ? "" : username.trim();
        if (!name.matches("[A-Za-z0-9_.-]{3,32}")) {
            throw new IllegalArgumentException("Username: 3-32 chars (letters, digits, _ . -).");
        }
        if (password == null || password.length() < 10) {
            throw new IllegalArgumentException("Password: at least 10 characters.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("Password: 72 characters at most.");
        }
        if (!password.equals(confirmation)) {
            throw new IllegalArgumentException("Password confirmation does not match.");
        }

        write(() -> {
            Invite invite = valid(token);
            if (invite == null) throw new IllegalArgumentException("This invitation is no longer valid.");
            long clientId = invite.getClientId();

            User taken = users.findByUsername(name);
            if (taken != null && taken.getClientId() != clientId) {
                throw new IllegalArgumentException("This username is already taken.");
            }
            User previous = users.findByClient(clientId);
            if (previous != null) previous.delete();

            User user = new User();
            user.set("username", name);
            user.set("password", Auth.hashPassword(password));
            user.set("role", ROLE);
            user.set("client_id", clientId);
            user.saveIt();
            invite.delete();
            return null;
        });
    }

    /**
     * Deletes the account of a client and its pending invitation.
     */
    public void revoke(long clientId)
    {
        write(() -> {
            User account = users.findByClient(clientId);
            Invite invite = invites.findByClient(clientId);
            if (account == null && invite == null) throw new IllegalArgumentException("This client has no access.");
            if (account != null) account.delete();
            if (invite != null) invite.delete();
            return null;
        });
    }

    /**
     * What to show next to each client: its username, "invited", or nothing.
     */
    public Map<Long, String> summary()
    {
        return DB.withConnection(() -> {
            Map<Long, String> out = new HashMap<>();
            for (Invite i : invites.findAll()) {
                if (i.getExpiresAt() > System.currentTimeMillis()) out.put(i.getClientId(), "invited");
            }
            for (User u : users.findAll()) {
                if (u.getClientId() != 0) out.put(u.getClientId(), u.getUsername());
            }
            return out;
        });
    }

    private Invite valid(String token)
    {
        if (token == null || token.isBlank()) return null;
        Invite invite = invites.findByHash(hash(token));
        return invite != null && invite.getExpiresAt() > System.currentTimeMillis() ? invite : null;
    }

    private static String hash(String token)
    {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T> T write(Callable<T> task)
    {
        synchronized (WRITE_LOCK) {
            try {
                return DB.withTransaction(task);
            } catch (RuntimeException e) {
                if (e.getCause() instanceof IllegalArgumentException refused) throw refused;
                throw e;
            }
        }
    }
}
