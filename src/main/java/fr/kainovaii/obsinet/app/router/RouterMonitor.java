package fr.kainovaii.obsinet.app.router;

import fr.kainovaii.obsinet.app.config.EnvConfig;
import fr.kainovaii.obsinet.app.models.Block;
import fr.kainovaii.obsinet.app.models.Client;
import fr.kainovaii.obsinet.app.models.Prefix;
import fr.kainovaii.obsinet.app.models.Tunnel;
import fr.kainovaii.obsinet.app.services.ImportService;
import fr.kainovaii.obsinet.app.services.IpamService;
import fr.kainovaii.obsinet.app.services.TunnelService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reads the router for the page. The result is shared for a few seconds,
 * so several open tabs do not multiply the requests sent to the router.
 */
public final class RouterMonitor
{
    private static final long CACHE_MS = 4000;

    private static RouterClient client;
    private static Map<String, Object> cached;
    private static long cachedAt;

    private RouterMonitor() {}

    public static synchronized Map<String, Object> view()
    {
        long now = System.currentTimeMillis();
        if (cached == null || now - cachedAt > CACHE_MS) {
            cached = read();
            cachedAt = System.currentTimeMillis();
        }
        return cached;
    }

    private static Map<String, Object> read()
    {
        Map<String, Object> m = new HashMap<>();
        m.put("configured", !EnvConfig.get("ROUTER_URL").isEmpty());
        m.put("connected", false);
        m.put("error", "");
        if (m.get("configured").equals(false)) return m;

        try {
            fill(m);
            m.put("connected", true);
        } catch (RouterException e) {
            m.put("error", e.getMessage());
        }
        return m;
    }

    /** Live state of one tunnel, with traffic as the client sees it. */
    public record Link(String state, String received, String sent)
    {
        public static final Link UNKNOWN = new Link("unknown", "0 B", "0 B");
    }

    /**
     * State of the tunnel whose router objects carry the given comment.
     */
    @SuppressWarnings("unchecked")
    public static Link link(String tag)
    {
        Map<String, Link> links = (Map<String, Link>) view().getOrDefault("links", Map.of());
        return links.getOrDefault(tag, Link.UNKNOWN);
    }

    /**
     * Shared connection to the router described in .env.
     */
    public static synchronized RouterClient client()
    {
        if (EnvConfig.get("ROUTER_URL").isEmpty()) throw new RouterException("No router configured in .env.");
        if (client == null) {
            client = new RouterClient(EnvConfig.get("ROUTER_URL"), EnvConfig.get("ROUTER_USER"), EnvConfig.get("ROUTER_PASSWORD"), EnvConfig.get("ROUTER_CA"));
        }
        return client;
    }

    /**
     * Forces the next view to read the router again, after a change.
     */
    public static synchronized void expire() { cached = null; }

    public static String uplink() { return setting("ROUTER_UPLINK", "wg-uplink"); }

    public static String clientInterface() { return setting("ROUTER_CLIENTS", "wg-clients"); }

    public static String setting(String key, String fallback)
    {
        String v = EnvConfig.get(key);
        return v.isEmpty() ? fallback : v;
    }

    private static void fill(Map<String, Object> m)
    {
        RouterClient client = client();
        String uplink = uplink();
        String clients = clientInterface();

        List<Map<String, String>> resource = client.get("/system/resource");
        List<Map<String, String>> peers = client.get("/interface/wireguard/peers");
        List<Map<String, String>> routes = client.get("/ipv6/route");
        List<Map<String, String>> addresses = client.get("/ipv6/address");
        List<Map<String, String>> filters = client.get("/ipv6/firewall/filter");

        Map<String, String> system = resource.isEmpty() ? Map.of() : resource.get(0);
        m.put("board", system.getOrDefault("board-name", "unknown"));
        m.put("version", system.getOrDefault("version", "unknown"));
        m.put("uptime", system.getOrDefault("uptime", "unknown"));
        m.put("cpu", system.getOrDefault("cpu-load", "?") + "%");

        IpamService ipam = new IpamService();
        List<Block> blocks = ipam.findBlocks();
        List<Prefix> prefixes = ipam.findPrefixes();
        List<RouterReport.Check> checks = RouterReport.checks(uplink, blocks.stream().map(Block::getCidr).toList(), peers, routes, filters);
        boolean hasClients = client.get("/interface/wireguard").stream().anyMatch(i -> clients.equals(i.get("name")));
        if (hasClients) checks.addAll(RouterReport.clientChecks(uplink, clients, tunnelNames(prefixes), openTags(prefixes), suspendedTags(ipam, prefixes), peers, routes, filters));

        m.put("hasClients", hasClients);
        m.put("clientInterface", clients);
        m.put("checks", checks.stream()
                .map(c -> Map.of("level", c.level(), "title", c.title(), "detail", c.detail()))
                .toList());
        m.put("undeclared", ImportService.find(blocks, prefixes, addresses, routes).stream()
                .map(u -> Map.of("cidr", u.cidr(), "label", u.label()))
                .toList());
        Map<String, Link> links = new HashMap<>();
        for (Map<String, String> p : peers) {
            String tag = p.getOrDefault("comment", "");
            if (!tag.startsWith("obsinet:")) continue;
            long age = RouterReport.seconds(p.get("last-handshake"));
            String state = RouterReport.flag(p, "disabled") ? "suspended" : age < 0 ? "never connected" : age <= RouterReport.HANDSHAKE_LIMIT ? "connected" : "offline";
            links.put(tag, new Link(state, RouterReport.bytes(p.get("tx")), RouterReport.bytes(p.get("rx"))));
        }
        m.put("links", links);
        m.put("peers", peerRows(peers));
        m.put("routes", routeRows(routes));
        m.put("addresses", addressRows(addresses));
    }

    private static Map<String, String> tunnelNames(List<Prefix> prefixes)
    {
        Set<Long> tunnelled = new TunnelService().findAll().stream().map(Tunnel::getPrefixId).collect(Collectors.toSet());
        Map<String, String> names = new LinkedHashMap<>();
        for (Prefix p : prefixes) {
            if (tunnelled.contains(p.getId())) names.put(TunnelService.tag(p), p.getLabel());
        }
        return names;
    }

    private static Set<String> openTags(List<Prefix> prefixes)
    {
        Set<Long> open = new TunnelService().findAll().stream().filter(Tunnel::isInbound).map(Tunnel::getPrefixId).collect(Collectors.toSet());
        return prefixes.stream().filter(p -> open.contains(p.getId())).map(TunnelService::tag).collect(Collectors.toSet());
    }

    private static Set<String> suspendedTags(IpamService ipam, List<Prefix> prefixes)
    {
        Set<Long> suspended = ipam.findClients().stream().filter(Client::isSuspended).map(Client::getId).collect(Collectors.toSet());
        return prefixes.stream().filter(p -> !p.isInfra() && suspended.contains(p.getClientId())).map(TunnelService::tag).collect(Collectors.toSet());
    }

    private static List<Map<String, Object>> peerRows(List<Map<String, String>> peers)
    {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, String> p : peers) {
            String name = p.getOrDefault("comment", "").isEmpty() ? p.getOrDefault("name", "peer") : p.get("comment");
            rows.add(Map.of(
                    "name", name,
                    "interface", p.getOrDefault("interface", ""),
                    "handshake", RouterReport.seconds(p.get("last-handshake")) < 0 ? "never" : p.get("last-handshake") + " ago",
                    "rx", RouterReport.bytes(p.get("rx")),
                    "tx", RouterReport.bytes(p.get("tx"))));
        }
        return rows;
    }

    private static List<Map<String, Object>> routeRows(List<Map<String, String>> routes)
    {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, String> r : routes) {
            String destination = r.getOrDefault("dst-address", "");
            if (destination.startsWith("fe80")) continue;
            rows.add(Map.of(
                    "destination", destination,
                    "gateway", RouterReport.flag(r, "blackhole") ? "blackhole" : r.getOrDefault("gateway", ""),
                    "active", RouterReport.flag(r, "active")));
        }
        return rows;
    }

    private static List<Map<String, Object>> addressRows(List<Map<String, String>> addresses)
    {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, String> a : addresses) {
            String address = a.getOrDefault("address", "");
            if (address.startsWith("fe80") || address.startsWith("::1/")) continue;
            rows.add(Map.of(
                    "address", address,
                    "interface", a.getOrDefault("interface", ""),
                    "advertise", RouterReport.flag(a, "advertise")));
        }
        return rows;
    }
}
