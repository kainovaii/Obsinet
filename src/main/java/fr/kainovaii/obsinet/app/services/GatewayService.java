package fr.kainovaii.obsinet.app.services;

import com.obsidian.core.database.DB;
import fr.kainovaii.obsinet.app.models.Gateway;
import fr.kainovaii.obsinet.app.models.Opening;
import fr.kainovaii.obsinet.app.models.Prefix;
import fr.kainovaii.obsinet.app.net.Cidr6;
import fr.kainovaii.obsinet.app.repository.GatewayRepository;
import fr.kainovaii.obsinet.app.repository.OpeningRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client routers. Each one calls us, tells how it is doing and receives the ports to open.
 * Their reports describe the client's home network, so they stay in memory and are only shown to that client.
 */
public class GatewayService
{
    private static final int MAX_OPENINGS = 32;
    private static final int MAX_ITEMS = 100;
    private static final long FRESH_MS = 100_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Object WRITE_LOCK = new Object();
    private static final Map<Long, Report> REPORTS = new ConcurrentHashMap<>();

    private final GatewayRepository gateways = new GatewayRepository();
    private final OpeningRepository openings = new OpeningRepository();

    /**
     * Last state sent by a router. Lists hold validated values only.
     */
    public record Report(long at, String lan, List<String> hosts, List<String> local, List<String> applied)
    {
        public boolean fresh() { return System.currentTimeMillis() - at < FRESH_MS; }
    }

    /**
     * Links the router that just joined, replacing the previous one.
     *
     * @return its secret token, which is not stored
     */
    public String link(long prefixId)
    {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        synchronized (WRITE_LOCK) {
            DB.withTransaction(() -> {
                Gateway previous = gateways.findByPrefix(prefixId);
                if (previous != null) previous.delete();
                Gateway gateway = new Gateway();
                gateway.set("prefix_id", prefixId);
                gateway.set("token_hash", hash(token));
                return gateway.saveIt();
            });
            REPORTS.remove(prefixId);
        }
        return token;
    }

    /**
     * Forgets the router of a prefix and its ports.
     */
    public void unlink(long prefixId)
    {
        synchronized (WRITE_LOCK) {
            DB.withTransaction(() -> {
                Gateway gateway = gateways.findByPrefix(prefixId);
                if (gateway != null) gateway.delete();
                for (Opening o : openings.findByPrefix(prefixId)) o.delete();
                return null;
            });
            REPORTS.remove(prefixId);
        }
    }

    public boolean isLinked(long prefixId)
    {
        return DB.withConnection(() -> gateways.findByPrefix(prefixId)) != null;
    }

    /**
     * Last report of a prefix's router, or null.
     */
    public Report report(long prefixId) { return REPORTS.get(prefixId); }

    /**
     * Stores the state of a router.
     *
     * @return the ports it must open, one "port=address/proto/number" per line, or null when the token is unknown
     */
    public String receive(String token, String lan, String hosts, String local, String applied)
    {
        if (token == null || token.length() != 43) return null;
        synchronized (WRITE_LOCK) {
            Gateway gateway = DB.withConnection(() -> gateways.findByHash(hash(token)));
            if (gateway == null) return null;
            String state = lan == null || !lan.matches("[a-z]{1,16}") ? "unknown" : lan;
            REPORTS.put(gateway.getPrefixId(), new Report(System.currentTimeMillis(), state,
                    items(hosts, "[0-9a-f:]{2,39}"), items(local, "[0-9a-f:]{2,39}/(tcp|udp)/[0-9]{1,5}"), items(applied, "[0-9a-f:]{2,39}/(tcp|udp)/[0-9]{1,5}")));
            StringBuilder out = new StringBuilder("ok=1\n");
            for (Opening o : openings(gateway.getPrefixId())) out.append("port=").append(o.line()).append('\n');
            return out.toString();
        }
    }

    public List<Opening> openings(long prefixId)
    {
        return DB.withConnection(() -> openings.findByPrefix(prefixId));
    }

    /**
     * Adds a port to open on the client's router.
     */
    public void open(Prefix prefix, String address, String proto, long port)
    {
        if (!isLinked(prefix.getId())) throw new IllegalArgumentException("No router is linked to this prefix.");
        if (!"tcp".equals(proto) && !"udp".equals(proto)) throw new IllegalArgumentException("Choose TCP or UDP.");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("The port must be between 1 and 65535.");
        String text = address == null ? "" : address.trim();
        Cidr6 host;
        try { host = Cidr6.containing(text + "/128"); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("This is not an IPv6 address."); }
        Cidr6 own = Cidr6.parse(prefix.getCidr());
        Cidr6 network = own.isSingleAddress() ? own : own.child(0, 64);
        if (!network.overlaps(host)) throw new IllegalArgumentException(own.isSingleAddress() ? "This device only has " + own.host() + "." : "This address is not in " + network + ".");

        String clean = host.address(0);
        synchronized (WRITE_LOCK) {
            List<Opening> current = openings(prefix.getId());
            if (current.stream().anyMatch(o -> o.line().equals(clean + "/" + proto + "/" + port))) throw new IllegalArgumentException("This port is already open.");
            if (current.size() >= MAX_OPENINGS) throw new IllegalArgumentException("At most " + MAX_OPENINGS + " ports.");
            DB.withTransaction(() -> {
                Opening opening = new Opening();
                opening.set("prefix_id", prefix.getId());
                opening.set("address", clean);
                opening.set("proto", proto);
                opening.set("port", port);
                return opening.saveIt();
            });
        }
    }

    /**
     * Removes a port, only if it belongs to the prefix.
     */
    public void close(long prefixId, long openingId)
    {
        synchronized (WRITE_LOCK) {
            Opening opening = openings(prefixId).stream().filter(o -> o.getId() == openingId).findFirst().orElse(null);
            if (opening == null) throw new IllegalArgumentException("Port not found.");
            DB.withTransaction(opening::delete);
        }
    }

    private static List<String> items(String text, String pattern)
    {
        List<String> out = new ArrayList<>();
        for (String item : (text == null ? "" : text).split(",")) {
            if (out.size() < MAX_ITEMS && item.matches(pattern)) out.add(short6(item));
        }
        return out;
    }

    /**
     * Short form of an address, keeping what follows it. Routers send all eight groups.
     */
    private static String short6(String item)
    {
        int slash = item.indexOf('/');
        String address = slash < 0 ? item : item.substring(0, slash);
        try { return Cidr6.containing(address + "/128").address(0) + (slash < 0 ? "" : item.substring(slash)); }
        catch (IllegalArgumentException e) { return item; }
    }

    private static String hash(String token)
    {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
