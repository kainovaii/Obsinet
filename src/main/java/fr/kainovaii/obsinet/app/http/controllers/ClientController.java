package fr.kainovaii.obsinet.app.http.controllers;

import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.csrf.annotations.CsrfProtect;
import com.obsidian.core.security.role.HasRole;
import fr.kainovaii.obsinet.app.models.Block;
import fr.kainovaii.obsinet.app.models.Client;
import fr.kainovaii.obsinet.app.models.Job;
import fr.kainovaii.obsinet.app.models.Prefix;
import fr.kainovaii.obsinet.app.models.Tunnel;
import fr.kainovaii.obsinet.app.router.RouterMonitor;
import fr.kainovaii.obsinet.app.services.AccessService;
import fr.kainovaii.obsinet.app.services.GatewayService;
import fr.kainovaii.obsinet.app.services.IpamService;
import fr.kainovaii.obsinet.app.services.JobLog;
import fr.kainovaii.obsinet.app.services.TrafficService;
import fr.kainovaii.obsinet.app.services.TunnelService;
import spark.Request;
import spark.Response;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The list of clients, and the page where the admin manages one of them.
 */
@Controller
@HasRole("ADMIN")
public class ClientController extends ActionController
{
    /** The admin is not held to the limits a client has in its portal. */
    private static final int NO_LIMIT = Integer.MAX_VALUE;

    private static final int RECENT_JOBS = 8;

    private final IpamService ipam = new IpamService();
    private final TunnelService tunnels = new TunnelService();
    private final GatewayService gateways = new GatewayService();
    private final TrafficService traffic = new TrafficService();
    private final AccessService access = new AccessService();

    @GET(value = "/clients", name = "clients")
    private Object index(Request req, Response res)
    {
        List<Prefix> prefixes = ipam.findPrefixes();
        Map<Long, String> accounts = access.summary();
        Map<Long, Tunnel> tunnelled = tunnelled();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Client client : ipam.findClients()) {
            List<Prefix> owned = ownedBy(client.getId(), prefixes);
            long routers = owned.stream().filter(p -> IpamService.parentOf(p, owned) == 0).count();
            long connected = owned.stream().filter(p -> tunnelled.containsKey(p.getId()) && isConnected(p)).count();
            Map<String, Object> r = new HashMap<>();
            r.put("id", client.getId());
            r.put("name", client.getName());
            r.put("suspended", client.isSuspended());
            r.put("account", accounts.getOrDefault(client.getId(), "none"));
            r.put("routers", routers);
            r.put("devices", owned.size() - routers);
            r.put("connected", connected);
            r.put("total", owned.size());
            rows.add(r);
        }
        Map<String, Object> m = new HashMap<>();
        m.put("nav", "clients");
        m.put("clients", rows);
        m.put("blocks", blocks());
        return page("clients.html", m);
    }

    @GET(value = "/clients/:id", name = "clients.show")
    private Object show(Request req, Response res)
    {
        Client client = find(number(req.params(":id"), 0));
        if (client == null) return fail("Client not found.", "/clients");

        List<Prefix> owned = ownedBy(client.getId(), ipam.findPrefixes());
        Map<Long, Tunnel> tunnelled = tunnelled();
        List<Map<String, Object>> routers = new ArrayList<>();
        for (Prefix router : owned) {
            if (IpamService.parentOf(router, owned) != 0) continue;
            Map<String, Object> r = machine(router, tunnelled.get(router.getId()));
            r.put("devices", owned.stream().filter(p -> IpamService.parentOf(p, owned) == router.getId())
                    .map(p -> machine(p, tunnelled.get(p.getId()))).toList());
            routers.add(r);
        }

        String account = access.summary().get(client.getId());
        Map<String, Object> m = new HashMap<>();
        m.put("nav", "clients");
        m.put("id", client.getId());
        m.put("name", client.getName());
        m.put("clientSuspended", client.isSuspended());
        m.put("account", account == null ? "none" : account);
        m.put("hasAccess", account != null);
        m.put("routers", routers);
        m.put("blocks", blocks());
        m.put("top", traffic.top(owned, "day", owned.size()));
        m.put("jobs", jobsOf(client.getName()));
        return page("client-admin.html", m);
    }

    @POST(value = "/clients", name = "clients.create")
    @CsrfProtect
    private Object create(Request req, Response res)
    {
        return attempt("/clients", () -> {
            Prefix p = ipam.createClient(req.queryParams("name"), number(req.queryParams("block"), 0));
            return new Done(p.getLabel() + " created with " + p.getCidr() + ".", "/clients/" + p.getClientId());
        });
    }

    /**
     * Adds a router, or a device when "router" is given.
     */
    @POST(value = "/clients/:id/machines", name = "clients.machines.add")
    @CsrfProtect
    private Object addMachine(Request req, Response res)
    {
        long id = number(req.params(":id"), 0);
        long router = number(req.queryParams("router"), 0);
        String name = req.queryParams("name");
        return attempt(home(id), () -> {
            Prefix p = router == 0 ? ipam.addRouter(id, number(req.queryParams("block"), 0), name)
                    : "block".equals(req.queryParams("size")) ? ipam.addMachine(id, router, name, NO_LIMIT)
                    : ipam.addDevice(id, router, name, NO_LIMIT);
            return new Done(IpamService.machineName(p) + " added with " + p.getCidr() + ".", home(id));
        });
    }

    @POST(value = "/clients/:id/rename", name = "clients.rename")
    @CsrfProtect
    private Object rename(Request req, Response res)
    {
        long id = number(req.params(":id"), 0);
        return attempt(home(id), () -> new Done("Renamed to " + ipam.renameClient(id, req.queryParams("name")) + ".", home(id)));
    }

    /**
     * Switches off every tunnel of a client without losing anything, or switches them back on.
     */
    @POST(value = "/clients/:id/suspend", name = "clients.suspend")
    @CsrfProtect
    private Object suspend(Request req, Response res)
    {
        long id = number(req.params(":id"), 0);
        boolean suspended = !"active".equals(req.queryParams("state"));
        return attempt(home(id), () -> new Done(tunnels.setSuspended(id, suspended) + (suspended ? " suspended." : " is active again."), home(id)));
    }

    /**
     * Deletes the account and any pending invitation. The tunnels keep working.
     */
    @POST(value = "/clients/:id/access/remove", name = "clients.access.remove")
    @CsrfProtect
    private Object removeAccess(Request req, Response res)
    {
        long id = number(req.params(":id"), 0);
        return attempt(home(id), () -> {
            access.revoke(id);
            return new Done("Portal access removed.", home(id));
        });
    }

    /**
     * Cuts every tunnel of a client, then deletes it. Its name must be typed, since nothing brings it back.
     */
    @POST(value = "/clients/:id/delete", name = "clients.delete")
    @CsrfProtect
    private Object delete(Request req, Response res)
    {
        long id = number(req.params(":id"), 0);
        return attempt(home(id), () -> {
            Client client = find(id);
            if (client == null) throw new IllegalArgumentException("Client not found.");
            String typed = req.queryParams("confirm");
            if (typed == null || !typed.trim().equals(client.getName())) throw new IllegalArgumentException("Type " + client.getName() + " to confirm. Nothing was deleted.");
            Map<Long, Tunnel> tunnelled = tunnelled();
            for (Prefix p : ownedBy(id, ipam.findPrefixes())) {
                if (tunnelled.containsKey(p.getId())) tunnels.remove(p.getId());
            }
            return new Done(ipam.deleteClient(id) + " deleted, prefixes released.", "/clients");
        });
    }

    @POST(value = "/prefixes/:id/rename", name = "prefixes.rename")
    @CsrfProtect
    private Object renameMachine(Request req, Response res)
    {
        long id = number(req.params(":id"), 0);
        String home = homeOf(id);
        return attempt(home, () -> new Done("Renamed to " + ipam.renameMachine(id, req.queryParams("name")) + ".", home));
    }

    /**
     * Cuts a router or a device and gives its addresses back.
     */
    @POST(value = "/prefixes/:id/remove", name = "prefixes.remove")
    @CsrfProtect
    private Object removeMachine(Request req, Response res)
    {
        long id = number(req.params(":id"), 0);
        String home = homeOf(id);
        return attempt(home, () -> {
            Prefix prefix = ipam.findPrefixes().stream().filter(p -> p.getId() == id && !p.isInfra()).findFirst().orElse(null);
            if (prefix == null) throw new IllegalArgumentException("Prefix not found.");
            List<Prefix> owned = ownedBy(prefix.getClientId(), ipam.findPrefixes());
            if (owned.stream().anyMatch(p -> IpamService.parentOf(p, owned) == id)) throw new IllegalArgumentException("Remove its client devices first.");
            if (tunnelled().containsKey(id)) tunnels.remove(id);
            return new Done(ipam.release(id) + " removed.", home);
        });
    }

    /**
     * What the page shows about a router or a device. The machines a client has behind it, and the addresses it opened,
     * are its own business: only the number of open ports is shown.
     */
    private Map<String, Object> machine(Prefix prefix, Tunnel tunnel)
    {
        RouterMonitor.Link link = tunnel == null ? RouterMonitor.Link.UNKNOWN : RouterMonitor.link(TunnelService.tag(prefix));
        GatewayService.Report report = gateways.report(prefix.getId());
        Map<String, Object> m = new HashMap<>();
        m.put("id", prefix.getId());
        m.put("name", IpamService.machineName(prefix));
        m.put("cidr", prefix.getCidr());
        m.put("tunnel", tunnel != null);
        m.put("inbound", tunnel != null && tunnel.isInbound());
        m.put("state", tunnel == null ? "not set up" : link.state());
        m.put("down", link.received());
        m.put("sent", link.sent());
        m.put("linked", tunnel != null && gateways.isLinked(prefix.getId()));
        m.put("online", report != null && report.fresh());
        m.put("ports", gateways.openings(prefix.getId()).size());
        return m;
    }

    private static boolean isConnected(Prefix prefix) { return "connected".equals(RouterMonitor.link(TunnelService.tag(prefix)).state()); }

    private static List<Map<String, Object>> jobsOf(String client)
    {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Job j : JobLog.of(client, RECENT_JOBS)) rows.add(Map.of("id", j.getId(), "title", j.getTitle(), "ok", j.isOk()));
        return rows;
    }

    private List<Map<String, Object>> blocks()
    {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Block b : ipam.findBlocks()) rows.add(Map.of("id", b.getId(), "cidr", b.getCidr()));
        return rows;
    }

    private Client find(long id) { return ipam.findClients().stream().filter(c -> c.getId() == id).findFirst().orElse(null); }

    private Map<Long, Tunnel> tunnelled() { return tunnels.findAll().stream().collect(Collectors.toMap(Tunnel::getPrefixId, t -> t)); }

    private static List<Prefix> ownedBy(long clientId, List<Prefix> prefixes)
    {
        return prefixes.stream().filter(p -> !p.isInfra() && p.getClientId() == clientId).sorted(Comparator.comparing(Prefix::getId)).toList();
    }

    private static String home(long clientId) { return "/clients/" + clientId; }

    private String homeOf(long prefixId) { return ipam.clientOf(prefixId) == 0 ? "/clients" : home(ipam.clientOf(prefixId)); }
}
