package fr.kainovaii.obsinet.app.http.controllers;

import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.csrf.annotations.CsrfProtect;
import com.obsidian.core.security.role.HasRole;
import fr.kainovaii.obsinet.app.config.EnvConfig;
import fr.kainovaii.obsinet.app.models.Opening;
import fr.kainovaii.obsinet.app.models.Prefix;
import fr.kainovaii.obsinet.app.models.Tunnel;
import fr.kainovaii.obsinet.app.net.Cidr6;
import fr.kainovaii.obsinet.app.router.RouterException;
import fr.kainovaii.obsinet.app.router.RouterMonitor;
import fr.kainovaii.obsinet.app.security.Visitor;
import fr.kainovaii.obsinet.app.services.GatewayService;
import fr.kainovaii.obsinet.app.services.IpamService;
import fr.kainovaii.obsinet.app.services.TrafficService;
import fr.kainovaii.obsinet.app.services.TunnelService;
import fr.kainovaii.obsinet.app.wireguard.ConfigVault;
import fr.kainovaii.obsinet.app.wireguard.JoinCodes;
import spark.Request;
import spark.Response;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * What a client sees. The client always comes from the session, never from the request,
 * and every action checks that the prefix belongs to it.
 */
@Controller
@HasRole("CLIENT")
public class PortalController extends ActionController
{
    private static final long COOLDOWN_MS = 5000;
    private static final Map<Long, Long> LAST_CHANGE = new ConcurrentHashMap<>();

    private final IpamService ipam = new IpamService();
    private final TunnelService tunnels = new TunnelService();
    private final GatewayService gateways = new GatewayService();
    private final TrafficService traffic = new TrafficService();

    /**
     * Home of a client: its routers. Everything else is in the client devices tab of one of them.
     */
    @GET(value = "/portal", name = "portal")
    private Object index(Request req, Response res)
    {
        List<Prefix> mine = mine();
        List<Map<String, Object>> routers = new ArrayList<>();
        for (Prefix p : mine) {
            if (IpamService.parentOf(p, mine) != 0) continue;
            Map<String, Object> r = prefixModel(p);
            r.put("devices", devicesOf(p.getId(), mine).size());
            routers.add(r);
        }
        Map<String, Object> m = new HashMap<>();
        m.put("nav", "portal");
        m.put("routers", routers);
        m.put("canAdd", !mine.isEmpty() && IpamService.blocksOf(mine) < maxPrefixes());
        m.put("canRemove", routers.size() > 1);
        return page("portal.html", m);
    }

    /**
     * Machines listed under a router. They are somewhere else, each with its own tunnel.
     */
    @GET(value = "/portal/:id/devices", name = "portal.devices")
    private Object devices(Request req, Response res)
    {
        long id = number(req.params(":id"), 0);
        List<Prefix> mine = mine();
        Prefix router = mine.stream().filter(p -> p.getId() == id && IpamService.parentOf(p, mine) == 0).findFirst().orElse(null);
        if (router == null) return fail("Router not found.", "/portal");
        Map<String, Object> m = prefixModel(router);
        m.put("nav", "portal");
        m.put("tab", "devices");
        m.put("devices", devicesOf(id, mine).stream().map(this::prefixModel).toList());
        m.put("canAddress", mine.size() - IpamService.blocksOf(mine) < maxDevices());
        m.put("canBlock", IpamService.blocksOf(mine) < maxPrefixes());
        m.put("blockSize", Cidr6.parse(router.getCidr()).length());
        return page("devices.html", m);
    }

    @POST(value = "/portal/:id/config", name = "portal.config.create")
    @CsrfProtect
    private Object newConfig(Request req, Response res)
    {
        String device = device(req);
        return change(req, id -> {
            boolean exists = tunnels.findAll().stream().anyMatch(t -> t.getPrefixId() == id);
            String token = exists ? tunnels.newKey(id) : tunnels.create(id);
            return new Done("Config ready.", "/portal/config/" + token + "?device=" + device);
        });
    }

    @POST(value = "/portal/:id/inbound", name = "portal.inbound")
    @CsrfProtect
    private Object inbound(Request req, Response res)
    {
        boolean open = "open".equals(req.queryParams("state"));
        return change(req, id -> {
            tunnels.setInbound(id, open);
            return new Done("Inbound connections " + (open ? "open" : "closed") + ".", home(id));
        });
    }

    /**
     * Adds a client device when "router" is given, with one address or its own block, else one more router.
     */
    @POST(value = "/portal/machines", name = "portal.machines.add")
    @CsrfProtect
    private Object addMachine(Request req, Response res)
    {
        long router = number(req.queryParams("router"), 0);
        boolean known = mine().stream().anyMatch(p -> p.getId() == router);
        return attempt(known ? "/portal/" + router + "/devices" : "/portal", () -> {
            boolean address = router != 0 && !"block".equals(req.queryParams("size"));
            Prefix prefix = address
                    ? ipam.addDevice(clientId(), router, req.queryParams("name"), maxDevices())
                    : ipam.addMachine(clientId(), router, req.queryParams("name"), maxPrefixes());
            return new Done((address ? Cidr6.parse(prefix.getCidr()).host() : prefix.getCidr()) + " is yours.", "/portal/" + prefix.getId() + "/setup");
        });
    }

    /**
     * Cuts a tunnel and gives its prefix back. A router must be empty, and the last one stays.
     */
    @POST(value = "/portal/:id/remove", name = "portal.machines.remove")
    @CsrfProtect
    private Object removeMachine(Request req, Response res)
    {
        return change(req, id -> {
            List<Prefix> mine = mine();
            long parent = parent(id);
            if (parent == 0 && !devicesOf(id, mine).isEmpty()) throw new IllegalArgumentException("Remove its client devices first.");
            if (parent == 0 && mine.size() < 2) throw new IllegalArgumentException("This is your only router, it cannot be removed.");
            if (tunnels.findAll().stream().anyMatch(t -> t.getPrefixId() == id)) tunnels.remove(id);
            return new Done(ipam.release(id) + " removed.", parent == 0 ? "/portal" : "/portal/" + parent + "/devices");
        });
    }

    /**
     * Lets the client pick a device before a config is created.
     */
    @GET(value = "/portal/:id/setup", name = "portal.setup")
    private Object setup(Request req, Response res)
    {
        long id = number(req.params(":id"), 0);
        Prefix prefix = mine().stream().filter(p -> p.getId() == id).findFirst().orElse(null);
        if (prefix == null) return fail("Prefix not found.", "/portal");
        Map<String, Object> m = new HashMap<>();
        m.put("nav", "portal");
        m.put("id", id);
        m.put("cidr", prefix.getCidr());
        m.put("name", IpamService.machineName(prefix));
        m.put("back", home(id));
        m.put("single", prefix.isAddress());
        m.put("replaces", tunnels.findAll().stream().anyMatch(t -> t.getPrefixId() == id));
        return page("setup.html", m);
    }

    /**
     * Creates the code the obsinet client needs. The current tunnel keeps working until the code is used.
     */
    @POST(value = "/portal/:id/router", name = "portal.router.create")
    @CsrfProtect
    private Object newCode(Request req, Response res)
    {
        return attempt("/portal", () -> {
            long id = number(req.params(":id"), 0);
            if (mine().stream().noneMatch(p -> p.getId() == id)) throw new IllegalArgumentException("Prefix not found.");
            JoinCodes.create(clientId(), id);
            return new Done("Code ready.", "/portal/" + id + "/router?on=" + (isAddress(id) ? "machine" : place(req)));
        });
    }

    @GET(value = "/portal/:id/router", name = "portal.router")
    private Object router(Request req, Response res)
    {
        res.header("Cache-Control", "no-store");
        long id = number(req.params(":id"), 0);
        Prefix prefix = mine().stream().filter(p -> p.getId() == id).findFirst().orElse(null);
        if (prefix == null) return fail("Prefix not found.", "/portal");
        String code = JoinCodes.pending(clientId(), id);
        Map<String, Object> m = new HashMap<>();
        m.put("nav", "portal");
        m.put("id", id);
        m.put("cidr", prefix.getCidr());
        m.put("found", code != null);
        m.put("code", code == null ? "" : code);
        m.put("on", prefix.isAddress() ? "machine" : place(req));
        m.put("site", EnvConfig.get("SITE_URL").replaceAll("/+$", ""));
        return page("client.html", m);
    }

    /**
     * The router, or a client device: how it is doing and which ports are open.
     */
    @GET(value = "/portal/:id/gateway", name = "portal.gateway")
    private Object gateway(Request req, Response res)
    {
        res.header("Cache-Control", "no-store");
        long id = number(req.params(":id"), 0);
        Prefix prefix = mine().stream().filter(p -> p.getId() == id).findFirst().orElse(null);
        if (prefix == null) return fail("Prefix not found.", "/portal");

        GatewayService.Report report = gateways.report(id);
        boolean online = report != null && report.fresh();
        List<Map<String, Object>> ports = new ArrayList<>();
        for (Opening o : gateways.openings(id)) {
            ports.add(Map.of("id", o.getId(), "address", o.getAddress(), "proto", o.getProto().toUpperCase(), "port", o.getPort(),
                    "applied", online && report.applied().contains(o.line())));
        }
        Map<String, Object> m = prefixModel(prefix);
        m.put("nav", "portal");
        m.put("known", report != null);
        m.put("online", online);
        m.put("seen", report == null ? "" : ago(System.currentTimeMillis() - report.at()));
        m.put("lan", report == null ? "unknown" : report.lan());
        m.put("local", report == null ? List.of() : report.local());
        m.put("ports", ports);
        m.put("tab", "router");
        if (Boolean.TRUE.equals(m.get("tunnel"))) m.put("chart", traffic.chart(id, req.queryParams("range")));
        m.put("chartUrl", "/portal/" + id + "/gateway");
        m.put("router", parent(id) == 0);
        m.put("parent", parent(id));
        return page("gateway.html", m);
    }

    /**
     * What every page shows about a prefix.
     */
    private Map<String, Object> prefixModel(Prefix prefix)
    {
        long id = prefix.getId();
        Tunnel tunnel = tunnels.findAll().stream().filter(t -> t.getPrefixId() == id).findFirst().orElse(null);
        RouterMonitor.Link link = tunnel == null ? RouterMonitor.Link.UNKNOWN : RouterMonitor.link(TunnelService.tag(prefix));
        GatewayService.Report report = gateways.report(id);
        boolean linked = tunnel != null && gateways.isLinked(id);
        boolean single = prefix.isAddress() || !linked || report != null && report.lan().equals("none");

        Map<String, Object> m = new HashMap<>();
        m.put("id", id);
        m.put("name", IpamService.machineName(prefix));
        m.put("cidr", prefix.getCidr());
        m.put("address", Cidr6.parse(prefix.getCidr()).host());
        m.put("tunnel", tunnel != null);
        m.put("linked", linked);
        m.put("single", single);
        m.put("kind", tunnel == null ? "Not set up" : !linked ? "Phone or computer" : single ? "Server" : "Router");
        m.put("inbound", tunnel != null && tunnel.isInbound());
        m.put("state", tunnel == null ? "not set up" : link.state());
        m.put("down", link.received());
        m.put("sent", link.sent());
        m.put("hosts", report == null ? List.of() : report.hosts());
        return m;
    }

    @POST(value = "/portal/:id/ports", name = "portal.ports.open")
    @CsrfProtect
    private Object openPort(Request req, Response res)
    {
        return changeOwn(req, id -> {
            tunnels.openPort(id, req.queryParams("address"), req.queryParams("proto"), number(req.queryParams("port"), 0));
            return "Port added, it opens within 30 seconds.";
        });
    }

    @POST(value = "/portal/:id/ports/close", name = "portal.ports.close")
    @CsrfProtect
    private Object closePort(Request req, Response res)
    {
        return changeOwn(req, id -> {
            tunnels.closePort(id, number(req.queryParams("opening"), 0));
            return "Port removed, it closes within 30 seconds.";
        });
    }

    @GET(value = "/portal/config/:token", name = "portal.config")
    private Object config(Request req, Response res)
    {
        Map<String, Object> m = TunnelController.configModel(res, myConfig(req), device(req), "portal", "/portal");
        m.put("token", req.params(":token"));
        return page("tunnel.html", m);
    }

    /**
     * Same config as a file the WireGuard app can import.
     */
    @GET(value = "/portal/config/:token/file", name = "portal.config.file")
    private Object file(Request req, Response res)
    {
        ConfigVault.Entry entry = myConfig(req);
        if (entry == null) return fail("This config is gone, create a new one.", "/portal");
        res.header("Cache-Control", "no-store");
        res.header("Content-Disposition", "attachment; filename=\"obsinet.conf\"");
        res.type("application/octet-stream");
        return entry.app();
    }

    /**
     * Tells the client whether each tunnel works, from the router's side and from the address of this very visit.
     */
    @GET(value = "/portal/check", name = "portal.check")
    private Object check(Request req, Response res)
    {
        res.header("Refresh", "10");
        res.header("Cache-Control", "no-store");
        Set<Long> tunnelled = tunnels.findAll().stream().map(Tunnel::getPrefixId).collect(Collectors.toSet());
        String address = Visitor.address(req);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Prefix p : mine()) {
            if (!tunnelled.contains(p.getId())) continue;
            RouterMonitor.Link link = RouterMonitor.link(TunnelService.tag(p));
            Map<String, Object> r = new HashMap<>();
            r.put("name", IpamService.machineName(p));
            r.put("cidr", p.getCidr());
            r.put("state", link.state());
            r.put("down", link.received());
            r.put("sent", link.sent());
            r.put("inside", inside(address, p.getCidr()) && mine().stream().noneMatch(d -> d.isAddress() && !d.getId().equals(p.getId()) && inside(address, d.getCidr())));
            rows.add(r);
        }
        Map<String, Object> m = new HashMap<>();
        m.put("nav", "check");
        m.put("address", address);
        m.put("ipv6", address.contains(":"));
        m.put("tunnels", rows);
        return page("check.html", m);
    }

    /**
     * The router's own messages describe the network, clients get a neutral one.
     */
    @Override
    protected String routerMessage(RouterException e)
    {
        return "The network could not apply this change. Nothing was modified, try again later.";
    }

    /**
     * A suspended client still sees its pages, but changes nothing.
     */
    @Override
    protected Object attempt(String onError, Supplier<Done> action)
    {
        return super.attempt(onError, () -> {
            if (isSuspended()) throw new IllegalArgumentException("Your network is suspended, nothing can be changed.");
            return action.get();
        });
    }

    @Override
    protected String page(String template, Map<String, Object> model)
    {
        Map<String, Object> m = new HashMap<>(model);
        m.put("suspended", isSuspended());
        return super.page(template, m);
    }

    private boolean isSuspended()
    {
        long clientId = clientId();
        return ipam.findClients().stream().anyMatch(c -> c.getId() == clientId && c.isSuspended());
    }

    private Object change(Request req, LongFunction<Done> action)
    {
        long clientId = clientId();
        return attempt("/portal", () -> {
            long id = number(req.params(":id"), 0);
            if (mine().stream().noneMatch(p -> p.getId() == id)) throw new IllegalArgumentException("Prefix not found.");

            long now = System.currentTimeMillis();
            Long last = LAST_CHANGE.put(clientId, now);
            if (last != null && now - last < COOLDOWN_MS) throw new IllegalArgumentException("Wait a few seconds between two changes.");
            return action.apply(id);
        });
    }

    private Object changeOwn(Request req, LongFunction<String> action)
    {
        long id = number(req.params(":id"), 0);
        boolean owned = mine().stream().anyMatch(p -> p.getId() == id);
        String back = owned ? "/portal/" + id + "/gateway" : "/portal";
        return attempt(back, () -> {
            if (!owned) throw new IllegalArgumentException("Prefix not found.");
            return new Done(action.apply(id), back);
        });
    }

    private static String ago(long ms)
    {
        long s = ms / 1000;
        return s < 60 ? s + " s ago" : s < 3600 ? s / 60 + " min ago" : s < 86400 ? s / 3600 + " h ago" : s / 86400 + " d ago";
    }

    private List<Prefix> mine()
    {
        long clientId = clientId();
        return ipam.findPrefixes().stream().filter(p -> !p.isInfra() && p.getClientId() == clientId)
                .sorted(Comparator.comparing(Prefix::getId)).toList();
    }

    private ConfigVault.Entry myConfig(Request req)
    {
        ConfigVault.Entry entry = ConfigVault.find(req.params(":token"));
        return entry != null && entry.clientId() == clientId() ? entry : null;
    }

    private static String device(Request req)
    {
        String device = req.queryParams("device");
        return "computer".equals(device) || "linux".equals(device) ? device : "phone";
    }

    /**
     * "machine" for a single Linux machine, "router" for one that shares the prefix.
     */
    private static String place(Request req) { return "machine".equals(req.queryParams("on")) ? "machine" : "router"; }

    private boolean isAddress(long id) { return mine().stream().anyMatch(p -> p.getId() == id && p.isAddress()); }

    private static int maxDevices() { return (int) Math.max(0, number(RouterMonitor.setting("CLIENT_MAX_DEVICES", "20"), 20)); }

    private static int maxPrefixes() { return (int) Math.max(1, number(RouterMonitor.setting("CLIENT_MAX_PREFIXES", "5"), 5)); }

    private long parent(long id)
    {
        List<Prefix> mine = mine();
        return mine.stream().filter(p -> p.getId() == id).mapToLong(p -> IpamService.parentOf(p, mine)).findFirst().orElse(0);
    }

    private static List<Prefix> devicesOf(long routerId, List<Prefix> mine)
    {
        return mine.stream().filter(p -> IpamService.parentOf(p, mine) == routerId).toList();
    }

    private String home(long id) { return parent(id) == 0 ? "/portal" : "/portal/" + id + "/gateway"; }

    private static boolean inside(String address, String cidr)
    {
        try { return Cidr6.containing(address + "/128").overlaps(Cidr6.parse(cidr)); }
        catch (IllegalArgumentException e) { return false; }
    }

    /**
     * Client of the signed-in account. An account without one matches no prefix.
     */
    private static long clientId()
    {
        long id = currentUser() == null ? 0 : currentUser().getClientId();
        return id == 0 ? -1 : id;
    }
}
