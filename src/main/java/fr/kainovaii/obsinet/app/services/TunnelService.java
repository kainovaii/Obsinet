package fr.kainovaii.obsinet.app.services;

import com.obsidian.core.database.DB;
import fr.kainovaii.obsinet.app.config.EnvConfig;
import fr.kainovaii.obsinet.app.models.Client;
import fr.kainovaii.obsinet.app.models.Prefix;
import fr.kainovaii.obsinet.app.models.Tunnel;
import fr.kainovaii.obsinet.app.net.Cidr6;
import fr.kainovaii.obsinet.app.repository.ClientRepository;
import fr.kainovaii.obsinet.app.repository.PrefixRepository;
import fr.kainovaii.obsinet.app.repository.TunnelRepository;
import fr.kainovaii.obsinet.app.router.RouterClient;
import fr.kainovaii.obsinet.app.router.RouterException;
import fr.kainovaii.obsinet.app.router.RouterMonitor;
import fr.kainovaii.obsinet.app.router.RouterReport;
import fr.kainovaii.obsinet.app.wireguard.ConfigVault;
import fr.kainovaii.obsinet.app.wireguard.KeyPair25519;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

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
    private final ClientRepository clients = new ClientRepository();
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
            requireActive(requireClientPrefix(prefixId));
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
     * @param shares true when the machine wants to give addresses to others
     * @return the settings of the obsinet client, one "name=value" per line
     */
    public String join(long clientId, long prefixId, String publicKey, boolean shares)
    {
        String key = publicKey == null ? "" : publicKey.trim();
        if (!KeyPair25519.isPublicKey(key)) throw new IllegalArgumentException("This is not a WireGuard public key.");
        LOCK.lock();
        try {
            Prefix wanted = requireClientPrefix(prefixId);
            if (wanted.getClientId() != clientId) throw new IllegalArgumentException("Prefix not found.");
            if (shares && wanted.isAddress()) throw new IllegalArgumentException("This device has a single address, it cannot share a network. Join without --lan, or add it with its own block.");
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
            requireActive(prefix);
            if (find(prefixId) != null) throw new IllegalArgumentException("This prefix already has a tunnel.");
            String endpoint = requireEndpoint();

            JobLog job = new JobLog("Create tunnel " + prefix.getLabel());
            RouterClient router = null;
            String ruleId = null;
            String peerId = null;
            String routeId = null;
            try {
                router = RouterMonitor.client();
                Map<String, String> server = requireServer(router);
                requireIsolation(router);
                requireUnused(router, prefix);
                requireUnusedKey(router, prefix, publicKey);
                job.step("checked " + RouterMonitor.clientInterface() + ", firewall and " + prefix.getCidr());

                if (prefix.isAddress()) {
                    ruleId = addRule(router, prefix, false);
                    job.step("added firewall rule " + ruleId + ", inbound closed");
                    requireEffective(router, prefix, false);
                }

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
                undo(router, job, FILTERS, ruleId);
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
            requireActive(prefix);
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
                // The rule of a single address may be what keeps it closed, so it goes last.
                for (String menu : prefix.isAddress() ? List.of(PEERS, ROUTES, FILTERS) : List.of(FILTERS, ROUTES, PEERS)) {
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
     * Switches off every tunnel of a client, or switches them back on. Keys, addresses and rules stay as they are.
     * All of its tunnels change, or none.
     */
    public String setSuspended(long clientId, boolean suspended)
    {
        LOCK.lock();
        try {
            Client client = DB.withConnection(() -> clients.findBy("id", clientId));
            if (client == null) throw new IllegalArgumentException("Client not found.");
            Set<Long> tunnelled = findAll().stream().map(Tunnel::getPrefixId).collect(Collectors.toSet());
            List<Prefix> own = DB.withConnection(() -> prefixes.findByClient(clientId)).stream().filter(p -> tunnelled.contains(p.getId())).toList();

            JobLog job = new JobLog((suspended ? "Suspend " : "Resume ") + client.getName());
            RouterClient router = null;
            List<String> changed = new ArrayList<>();
            try {
                if (!own.isEmpty()) {
                    router = RouterMonitor.client();
                    Set<String> tags = own.stream().map(TunnelService::tag).collect(Collectors.toSet());
                    for (Map<String, String> peer : router.get(PEERS)) {
                        if (!isOwnPeer(peer, tags) || RouterReport.flag(peer, "disabled") == suspended) continue;
                        changed.add(peer.get(".id"));
                        switchPeer(router, peer.get(".id"), suspended);
                        job.step("switched " + (suspended ? "off" : "on") + " peer " + peer.get(".id") + ", " + peer.get("allowed-address"));
                    }
                    if (router.get(PEERS).stream().anyMatch(p -> isOwnPeer(p, tags) && RouterReport.flag(p, "disabled") != suspended)) {
                        throw new RouterException("The router did not switch every tunnel of " + client.getName() + ".");
                    }
                }
                DB.withTransaction(() -> {
                    Client fresh = clients.findBy("id", clientId);
                    fresh.set("suspended", suspended ? 1 : 0);
                    return fresh.saveIt();
                });
                job.done();
                return client.getName();
            } catch (RuntimeException e) {
                for (String id : changed) {
                    try {
                        switchPeer(router, id, !suspended);
                        job.step("undone peer " + id);
                    } catch (RouterException failed) {
                        job.step("could not undo peer " + id + ", switch it " + (suspended ? "on" : "off") + " by hand");
                    }
                }
                job.failed(reason(e));
                throw e;
            }
        } finally {
            RouterMonitor.expire();
            LOCK.unlock();
        }
    }

    private static boolean isOwnPeer(Map<String, String> peer, Set<String> tags)
    {
        return RouterMonitor.clientInterface().equals(peer.get("interface")) && tags.contains(peer.getOrDefault("comment", ""));
    }

    private static void switchPeer(RouterClient router, String id, boolean off) { router.update(PEERS, id, Map.of("disabled", off ? "yes" : "no")); }

    /**
     * Lets the internet open connections to a client, or stops it. Replies to the client's own traffic always work.
     */
    public String setInbound(long prefixId, boolean open)
    {
        LOCK.lock();
        try {
            Prefix prefix = requireClientPrefix(prefixId);
            requireTunnel(prefixId);
            if (open) requireActive(prefix);
            JobLog job = new JobLog((open ? "Open" : "Close") + " inbound for " + prefix.getLabel());
            RouterClient router = null;
            String added = null;
            try {
                router = RouterMonitor.client();
                List<String> old = owned(router, FILTERS, prefix);
                if (open || prefix.isAddress()) {
                    if (open && !prefix.isAddress()) requireShielded(router, prefix);
                    added = addRule(router, prefix, open);
                    job.step("added firewall rule " + added);
                    requireEffective(router, prefix, open);
                }
                for (String id : old) {
                    router.remove(FILTERS, id);
                    job.step("removed firewall rule " + id);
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
            requireActive(requireClientPrefix(prefixId));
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
     * Adds the inbound rule of a prefix. It goes above the final drop, and a single address goes above the rule of its router,
     * which covers it too and would otherwise decide first.
     */
    private String addRule(RouterClient router, Prefix prefix, boolean open)
    {
        Cidr6 own = Cidr6.parse(prefix.getCidr());
        String before = router.get(FILTERS).stream()
                .filter(f -> RouterReport.dropsForward(f, RouterMonitor.uplink()) || prefix.isAddress() && covers(f, own))
                .map(f -> f.get(".id"))
                .findFirst()
                .orElseThrow(() -> new RouterException("No forward drop rule found for " + RouterMonitor.uplink() + ". Fix the firewall first."));
        return router.add(FILTERS, Map.of(
                "chain", "forward",
                "action", open ? "accept" : "drop",
                "in-interface", RouterMonitor.uplink(),
                "out-interface", RouterMonitor.clientInterface(),
                "dst-address", prefix.getCidr(),
                "comment", tag(prefix),
                "place-before", before));
    }

    /**
     * Checks that the first rule deciding for a prefix is its own, with the wanted action.
     */
    private static void requireEffective(RouterClient router, Prefix prefix, boolean open)
    {
        Cidr6 own = Cidr6.parse(prefix.getCidr());
        for (Map<String, String> f : router.get(FILTERS)) {
            if (RouterReport.dropsForward(f, RouterMonitor.uplink())) break;
            if (!covers(f, own)) continue;
            if (tag(prefix).equals(f.get("comment")) && f.getOrDefault("action", "accept").equals(open ? "accept" : "drop")) return;
            break;
        }
        throw new RouterException("The router did not place the rule where it decides.");
    }

    /**
     * Before a network is opened, every single address inside it must have its own rule, or it would be opened with it.
     */
    private void requireShielded(RouterClient router, Prefix prefix)
    {
        Set<Long> tunnelled = findAll().stream().map(Tunnel::getPrefixId).collect(Collectors.toSet());
        Cidr6 network = Cidr6.parse(prefix.getCidr());
        for (Prefix p : DB.withConnection(() -> prefixes.findByClient(prefix.getClientId()))) {
            if (!p.isAddress() || !tunnelled.contains(p.getId()) || !network.contains(Cidr6.parse(p.getCidr()))) continue;
            if (owned(router, FILTERS, p).isEmpty()) {
                throw new RouterException("The firewall rule of " + p.getLabel() + " is missing on the router. Close its inbound connections first, that puts it back.");
            }
        }
    }

    private static boolean covers(Map<String, String> filter, Cidr6 own)
    {
        if (!filter.getOrDefault("comment", "").startsWith("obsinet:") || RouterReport.flag(filter, "disabled")) return false;
        Cidr6 target = network(filter.get("dst-address"));
        return target != null && target.contains(own);
    }

    /**
     * Marks of the prefixes that may share the space of this one: a router and the single addresses inside its network.
     */
    private Set<String> family(Prefix prefix)
    {
        Cidr6 own = Cidr6.parse(prefix.getCidr());
        return DB.withConnection(() -> prefixes.findByClient(prefix.getClientId())).stream()
                .filter(p -> !p.getId().equals(prefix.getId()) && p.isAddress() != prefix.isAddress())
                .filter(p -> Cidr6.parse(p.getCidr()).overlaps(own))
                .map(TunnelService::tag)
                .collect(Collectors.toSet());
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
    private void requireUnused(RouterClient router, Prefix prefix)
    {
        Cidr6 wanted = Cidr6.parse(prefix.getCidr());
        Set<String> family = family(prefix);
        for (Map<String, String> r : router.get(ROUTES)) {
            if (family.contains(r.getOrDefault("comment", ""))) continue;
            Cidr6 other = network(r.get("dst-address"));
            if (other != null && other.length() >= wanted.length() && other.overlaps(wanted)) throw taken(prefix, "a route");
        }
        for (Map<String, String> p : router.get(PEERS)) {
            if (!RouterMonitor.clientInterface().equals(p.get("interface")) || family.contains(p.getOrDefault("comment", ""))) continue;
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
                "Address = " + cidr.host() + "/" + cidr.length(),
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

    private void requireActive(Prefix prefix)
    {
        Client client = DB.withConnection(() -> clients.findBy("id", prefix.getClientId()));
        if (client != null && client.isSuspended()) throw new IllegalArgumentException("This client is suspended. Its access must be resumed first.");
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
