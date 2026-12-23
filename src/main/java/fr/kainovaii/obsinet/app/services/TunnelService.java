package fr.kainovaii.obsinet.app.services;

import com.obsidian.core.database.DB;
import fr.kainovaii.obsinet.app.config.EnvConfig;
import fr.kainovaii.obsinet.app.models.Prefix;
import fr.kainovaii.obsinet.app.models.Tunnel;
import fr.kainovaii.obsinet.app.net.Cidr6;
import fr.kainovaii.obsinet.app.repository.PrefixRepository;
import fr.kainovaii.obsinet.app.repository.TunnelRepository;
import fr.kainovaii.obsinet.app.router.RouterClient;
import fr.kainovaii.obsinet.app.router.RouterException;
import fr.kainovaii.obsinet.app.router.RouterMonitor;
import fr.kainovaii.obsinet.app.router.RouterReport;
import fr.kainovaii.obsinet.app.wireguard.ConfigVault;
import fr.kainovaii.obsinet.app.wireguard.KeyPair25519;

import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Creates and removes client tunnels on the router.
 * Every object it adds carries a comment naming the prefix, and it never edits an object without that exact comment.
 */
public class TunnelService
{
    private static final String PEERS = "/interface/wireguard/peers";
    private static final String ROUTES = "/ipv6/route";
    private static final String FILTERS = "/ipv6/firewall/filter";
    private static final String ALL_ROUTES = "::/0";

    /** Same range in two halves: with a single ::/0 the Android and Windows apps block IPv4. */
    private static final String APP_ROUTES = "::/1, 8000::/1";

    private static final ReentrantLock LOCK = new ReentrantLock();

    private final TunnelRepository tunnels = new TunnelRepository();
    private final PrefixRepository prefixes = new PrefixRepository();
    private final GatewayService gateways = new GatewayService();

    public List<Tunnel> findAll() { return DB.withConnection(tunnels::findAll); }

    /**
     * Comment that marks the router objects of a prefix.
     */
    public static String tag(Prefix prefix) { return "obsinet:" + prefix.getCidr(); }

    /** What a client needs to know about our side of its tunnel. */
    private record Server(Prefix prefix, String publicKey, String endpoint) {}

    /**
     * Creates the tunnel of a client prefix with a key made here.
     *
     * @return the token of the page showing the client config
     */
    public String create(long prefixId)
    {
        KeyPair25519 keys = KeyPair25519.generate();
        return keep(install(prefixId, keys.publicKey()), keys);
    }

    /**
     * Replaces the client's key by one made here. The previous config stops working.
     * When it belonged to a client router, inbound is closed first: the next device may have no firewall.
     *
     * @return the token of the page showing the new client config
     */
    public String newKey(long prefixId)
    {
        KeyPair25519 keys = KeyPair25519.generate();
        LOCK.lock();
        try {
            Tunnel tunnel = find(prefixId);
            boolean linked = gateways.isLinked(prefixId);
            if (linked && tunnel != null && tunnel.isInbound()) setInbound(prefixId, false);
            Server server = replaceKey(prefixId, keys.publicKey());
            if (linked) gateways.unlink(prefixId);
            return keep(server, keys);
        } finally {
            LOCK.unlock();
        }
    }

    /**
     * Creates the tunnel, or replaces its key, with a public key made by the client itself.
     *
     * @return the settings of the obsinet client, one "name=value" per line
     */
    public String join(long clientId, long prefixId, String publicKey)
    {
        String key = publicKey == null ? "" : publicKey.trim();
        if (!KeyPair25519.isPublicKey(key)) throw new IllegalArgumentException("This is not a WireGuard public key.");
        LOCK.lock();
        try {
            if (requireClientPrefix(prefixId).getClientId() != clientId) throw new IllegalArgumentException("Prefix not found.");
            Server server = find(prefixId) == null ? install(prefixId, key) : replaceKey(prefixId, key);
            return String.join("\n",
                    "prefix=" + server.prefix().getCidr(),
                    "server=" + server.publicKey(),
                    "endpoint=" + server.endpoint(),
                    "mtu=" + RouterMonitor.setting("TUNNEL_MTU", "1340"),
                    "dns=" + RouterMonitor.setting("TUNNEL_DNS", "2606:4700:4700::1111"),
                    "token=" + gateways.link(prefixId),
                    "");
        } finally {
            LOCK.unlock();
        }
    }

    /**
     * Adds the peer and the route of a client prefix. Undone entirely if a step fails.
     */
    private Server install(long prefixId, String publicKey)
    {
        LOCK.lock();
        try {
            Prefix prefix = requireClientPrefix(prefixId);
            if (find(prefixId) != null) throw new IllegalArgumentException("This prefix already has a tunnel.");
            String endpoint = requireEndpoint();

            JobLog job = new JobLog("Create tunnel " + prefix.getLabel());
            RouterClient router = null;
            String peerId = null;
            String routeId = null;
            try {
                router = RouterMonitor.client();
                Map<String, String> server = requireServer(router);
                requireIsolation(router);
                requireUnused(router, prefix);
                requireUnusedKey(router, prefix, publicKey);
                job.step("checked " + RouterMonitor.clientInterface() + ", firewall and " + prefix.getCidr());

                peerId = router.add(PEERS, Map.of(
                        "interface", RouterMonitor.clientInterface(),
                        "public-key", publicKey,
                        "allowed-address", prefix.getCidr(),
                        "comment", tag(prefix)));
                job.step("added peer " + peerId);

                routeId = router.add(ROUTES, Map.of(
                        "dst-address", prefix.getCidr(),
                        "gateway", RouterMonitor.clientInterface(),
                        "comment", tag(prefix)));
                job.step("added route " + routeId);

                DB.withTransaction(() -> {
                    Tunnel tunnel = new Tunnel();
                    tunnel.set("prefix_id", prefixId);
                    tunnel.set("public_key", publicKey);
                    return tunnel.saveIt();
                });
                job.step("saved");
                job.done();
                return new Server(prefix, server.get("public-key"), endpoint + ":" + server.get("listen-port"));
            } catch (RuntimeException e) {
                undo(router, job, ROUTES, routeId);
                undo(router, job, PEERS, peerId);
                job.failed(reason(e));
                throw e;
            }
        } finally {
            RouterMonitor.expire();
            LOCK.unlock();
        }
    }

    /**
     * Changes the key of the client's peer.
     */
    private Server replaceKey(long prefixId, String publicKey)
    {
        LOCK.lock();
        try {
            Prefix prefix = requireClientPrefix(prefixId);
            requireTunnel(prefixId);
            String endpoint = requireEndpoint();

            JobLog job = new JobLog("New key for " + prefix.getLabel());
            try {
                RouterClient router = RouterMonitor.client();
                Map<String, String> server = requireServer(router);
                List<String> owned = owned(router, PEERS, prefix);
                if (owned.size() != 1) {
                    throw new RouterException("The peer of " + prefix.getCidr() + " is missing on the router. Remove the tunnel and create it again.");
                }
                requireUnusedKey(router, prefix, publicKey);
                router.update(PEERS, owned.get(0), Map.of("public-key", publicKey));
                job.step("changed the key of peer " + owned.get(0));

                DB.withTransaction(() -> {
                    Tunnel fresh = tunnels.findByPrefix(prefixId);
                    fresh.set("public_key", publicKey);
                    return fresh.saveIt();
                });
                job.done();
                return new Server(prefix, server.get("public-key"), endpoint + ":" + server.get("listen-port"));
            } catch (RuntimeException e) {
                job.failed(reason(e));
                throw e;
            }
        } finally {
            RouterMonitor.expire();
            LOCK.unlock();
        }
    }

    /**
     * Removes the router objects of a tunnel, then its row. The row stays if the router cannot be updated.
     */
    public String remove(long prefixId)
    {
        LOCK.lock();
        try {
            Prefix prefix = requireClientPrefix(prefixId);
            requireTunnel(prefixId);
            JobLog job = new JobLog("Remove tunnel " + prefix.getLabel());
            try {
                RouterClient router = RouterMonitor.client();
                for (String menu : List.of(FILTERS, ROUTES, PEERS)) {
                    for (String id : owned(router, menu, prefix)) {
                        router.remove(menu, id);
                        job.step("removed " + menu + " " + id);
                    }
                }
                DB.withTransaction(() -> tunnels.findByPrefix(prefixId).delete());
                gateways.unlink(prefixId);
                job.done();
                return prefix.getLabel();
            } catch (RuntimeException e) {
                job.failed(reason(e));
                throw e;
            }
        } finally {
            RouterMonitor.expire();
            LOCK.unlock();
        }
    }

    /**
     * Lets the internet open connections to a client, or stops it. Replies to the client's own traffic always work.
     */
    public String setInbound(long prefixId, boolean open)
    {
        LOCK.lock();
        try {
            Prefix prefix = requireClientPrefix(prefixId);
            requireTunnel(prefixId);
            JobLog job = new JobLog((open ? "Open" : "Close") + " inbound for " + prefix.getLabel());
            RouterClient router = null;
            String added = null;
            try {
                router = RouterMonitor.client();
                for (String id : owned(router, FILTERS, prefix)) {
                    router.remove(FILTERS, id);
                    job.step("removed firewall rule " + id);
                }
                if (open) {
                    added = allowInbound(router, prefix);
                    job.step("added firewall rule " + added);
                    requireEffective(router, prefix);
                }
                DB.withTransaction(() -> {
                    Tunnel fresh = tunnels.findByPrefix(prefixId);
                    fresh.set("inbound", open ? 1 : 0);
                    return fresh.saveIt();
                });
                job.done();
                return prefix.getLabel();
            } catch (RuntimeException e) {
                undo(router, job, FILTERS, added);
                job.failed(reason(e));
                throw e;
            }
        } finally {
            RouterMonitor.expire();
            LOCK.unlock();
        }
    }

    /**
     * Opens a port on the client's router, and lets the internet through ours if it is not already.
     */
    public void openPort(long prefixId, String address, String proto, long port)
    {
        LOCK.lock();
        try {
            requireTunnel(prefixId);
            gateways.open(requireClientPrefix(prefixId), address, proto, port);
            if (find(prefixId).isInbound()) return;
            try {
                setInbound(prefixId, true);
            } catch (RuntimeException e) {
                String line = Cidr6.containing(address.trim() + "/128").address(0) + "/" + proto + "/" + port;
                gateways.openings(prefixId).stream().filter(o -> o.line().equals(line)).forEach(o -> gateways.close(prefixId, o.getId()));
                throw e;
            }
        } finally {
            LOCK.unlock();
        }
    }

    /**
     * Closes a port on the client's router. When it was the last one, our side stops letting the internet through too.
     */
    public void closePort(long prefixId, long openingId)
    {
        LOCK.lock();
        try {
            gateways.close(prefixId, openingId);
            GatewayService.Report report = gateways.report(prefixId);
            Tunnel tunnel = find(prefixId);
            boolean unused = gateways.openings(prefixId).isEmpty() && report != null && report.local().isEmpty();
            if (!unused || tunnel == null || !tunnel.isInbound()) return;
            try {
                setInbound(prefixId, false);
            } catch (RouterException ignored) {
            }
        } finally {
            LOCK.unlock();
        }
    }

    /**
     * Adds the accept rule just above the rule that drops traffic from the uplink.
     */
    private static String allowInbound(RouterClient router, Prefix prefix)
    {
        String drop = router.get(FILTERS).stream()
                .filter(f -> RouterReport.dropsForward(f, RouterMonitor.uplink()))
                .map(f -> f.get(".id"))
                .findFirst()
                .orElseThrow(() -> new RouterException("No forward drop rule found for " + RouterMonitor.uplink() + ". Fix the firewall first."));
        return router.add(FILTERS, Map.of(
                "chain", "forward",
                "action", "accept",
                "in-interface", RouterMonitor.uplink(),
                "out-interface", RouterMonitor.clientInterface(),
                "dst-address", prefix.getCidr(),
                "comment", tag(prefix),
                "place-before", drop));
    }

    private static void requireEffective(RouterClient router, Prefix prefix)
    {
        for (Map<String, String> f : router.get(FILTERS)) {
            if (tag(prefix).equals(f.get("comment"))) return;
            if (RouterReport.dropsForward(f, RouterMonitor.uplink())) break;
        }
        throw new RouterException("The router did not place the rule above the drop rule.");
    }

    private static List<String> owned(RouterClient router, String menu, Prefix prefix)
    {
        return router.get(menu).stream()
                .filter(row -> tag(prefix).equals(row.get("comment")) && row.get(".id") != null)
                .map(row -> row.get(".id"))
                .toList();
    }

    private static void undo(RouterClient router, JobLog job, String menu, String id)
    {
        if (id == null) return;
        try {
            router.remove(menu, id);
            job.step("undone " + menu + " " + id);
        } catch (RouterException e) {
            job.step("could not undo " + menu + " " + id + ", remove it by hand");
        }
    }

    private static Map<String, String> requireServer(RouterClient router)
    {
        String name = RouterMonitor.clientInterface();
        Map<String, String> server = router.get("/interface/wireguard").stream()
                .filter(i -> name.equals(i.get("name")))
                .findFirst()
                .orElseThrow(() -> new RouterException("The interface " + name + " does not exist on the router."));
        if (RouterReport.flag(server, "disabled")) throw new RouterException("The interface " + name + " is disabled on the router.");
        if (server.getOrDefault("public-key", "").isEmpty() || server.getOrDefault("listen-port", "").isEmpty()) {
            throw new RouterException("The router did not give the public key or the port of " + name + ".");
        }
        return server;
    }

    private static void requireIsolation(RouterClient router)
    {
        String clients = RouterMonitor.clientInterface();
        if (!RouterReport.isolated(RouterMonitor.uplink(), clients, router.get(FILTERS))) {
            throw new RouterException("The drop rules that isolate " + clients + " are missing. Without them a client could reach your network.");
        }
    }

    /**
     * Refuses a prefix that something else already uses on the router.
     */
    private static void requireUnused(RouterClient router, Prefix prefix)
    {
        Cidr6 wanted = Cidr6.parse(prefix.getCidr());
        for (Map<String, String> r : router.get(ROUTES)) {
            Cidr6 other = network(r.get("dst-address"));
            if (other != null && other.length() >= wanted.length() && other.overlaps(wanted)) throw taken(prefix, "a route");
        }
        for (Map<String, String> p : router.get(PEERS)) {
            if (!RouterMonitor.clientInterface().equals(p.get("interface"))) continue;
            for (String allowed : p.getOrDefault("allowed-address", "").split(",")) {
                Cidr6 other = network(allowed);
                if (other != null && other.overlaps(wanted)) throw taken(prefix, "a peer");
            }
        }
    }

    /**
     * Refuses a key that another tunnel uses: on one interface, a second peer with the same key would take over the first.
     */
    private static void requireUnusedKey(RouterClient router, Prefix prefix, String publicKey)
    {
        boolean peer = router.get(PEERS).stream()
                .filter(p -> !tag(prefix).equals(p.get("comment")))
                .anyMatch(p -> publicKey.equals(p.get("public-key")));
        boolean own = router.get("/interface/wireguard").stream().anyMatch(i -> publicKey.equals(i.get("public-key")));
        if (peer || own) throw new IllegalArgumentException("This key cannot be used, generate a new one.");
    }

    private static RouterException taken(Prefix prefix, String what)
    {
        return new RouterException(prefix.getCidr() + " is already used by " + what + " on the router. Nothing was changed.");
    }

    private static Cidr6 network(String text)
    {
        try { return Cidr6.containing(text); }
        catch (IllegalArgumentException e) { return null; }
    }

    private static String keep(Server server, KeyPair25519 keys)
    {
        Prefix prefix = server.prefix();
        return ConfigVault.put(prefix.getClientId(), prefix.getLabel(),
                config(server, keys.privateKey(), APP_ROUTES, true),
                config(server, keys.privateKey(), ALL_ROUTES, false));
    }

    /**
     * WireGuard file of a client. The DNS line is left out for wg-quick, which fails without resolvconf.
     */
    private static String config(Server server, String privateKey, String allowedIps, boolean dns)
    {
        Cidr6 cidr = Cidr6.parse(server.prefix().getCidr());
        String dnsLine = dns ? "\nDNS = " + RouterMonitor.setting("TUNNEL_DNS", "2606:4700:4700::1111") : "";
        return String.join("\n",
                "[Interface]",
                "PrivateKey = " + privateKey,
                "Address = " + cidr.address(1) + "/" + cidr.length(),
                "MTU = " + RouterMonitor.setting("TUNNEL_MTU", "1340") + dnsLine,
                "",
                "[Peer]",
                "PublicKey = " + server.publicKey(),
                "AllowedIPs = " + allowedIps,
                "Endpoint = " + server.endpoint(),
                "PersistentKeepalive = 25",
                "");
    }

    private static String requireEndpoint()
    {
        String host = EnvConfig.get("TUNNEL_ENDPOINT").replaceAll("[\\[\\]]", "");
        if (host.isEmpty()) throw new RouterException("Set TUNNEL_ENDPOINT in .env first.");
        return host.contains(":") ? "[" + host + "]" : host;
    }

    private Prefix requireClientPrefix(long id)
    {
        Prefix prefix = DB.withConnection(() -> prefixes.findBy("id", id));
        if (prefix == null) throw new IllegalArgumentException("Prefix not found.");
        if (prefix.isInfra()) throw new IllegalArgumentException("Only client prefixes can have a tunnel.");
        return prefix;
    }

    private Tunnel find(long prefixId) { return DB.withConnection(() -> tunnels.findByPrefix(prefixId)); }

    private void requireTunnel(long prefixId)
    {
        if (find(prefixId) == null) throw new IllegalArgumentException("This prefix has no tunnel.");
    }

    private static String reason(RuntimeException e)
    {
        return e instanceof RouterException || e instanceof IllegalArgumentException ? e.getMessage() : "internal error, see the application log";
    }
}
