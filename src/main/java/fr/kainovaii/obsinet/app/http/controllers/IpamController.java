package fr.kainovaii.obsinet.app.http.controllers;

import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.csrf.annotations.CsrfProtect;
import com.obsidian.core.security.role.HasRole;
import com.obsidian.core.security.user.RequireLogin;
import fr.kainovaii.obsinet.app.models.Block;
import fr.kainovaii.obsinet.app.models.Client;
import fr.kainovaii.obsinet.app.models.Prefix;
import fr.kainovaii.obsinet.app.models.Tunnel;
import fr.kainovaii.obsinet.app.net.Cidr6;
import fr.kainovaii.obsinet.app.services.AccessService;
import fr.kainovaii.obsinet.app.services.GatewayService;
import fr.kainovaii.obsinet.app.services.IpamService;
import fr.kainovaii.obsinet.app.services.TunnelService;
import spark.Request;
import spark.Response;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Overview, prefixes and clients. Plain links and forms, no JavaScript.
 */
@Controller
@HasRole("ADMIN")
public class IpamController extends ActionController
{
    private static final int PAGE = 256;

    private final IpamService ipam = new IpamService();
    private final TunnelService tunnels = new TunnelService();
    private final GatewayService gateways = new GatewayService();
    private final AccessService access = new AccessService();

    /**
     * Home page. Clients are sent to their portal, so this route only requires a login.
     */
    @GET(value = "/", name = "overview")
    @RequireLogin
    private Object overview(Request req, Response res)
    {
        if (currentUser() == null || !"ADMIN".equals(currentUser().getRole())) {
            res.redirect(currentUser() == null ? "/login" : "/portal");
            return "";
        }
        List<Prefix> prefixes = ipam.findPrefixes();
        Map<String, Object> m = model("overview");
        m.put("blocks", blockRows(prefixes));
        m.put("clientCount", ipam.findClients().size());
        m.put("prefixCount", prefixes.size());
        m.put("tunnelCount", tunnels.findAll().size());
        m.put("infraCount", prefixes.stream().filter(Prefix::isInfra).count());
        return page("overview.html", m);
    }

    @GET(value = "/prefixes", name = "prefixes")
    private Object prefixes(Request req, Response res)
    {
        List<Prefix> all = ipam.findPrefixes();
        List<Block> blocks = ipam.findBlocks();
        Map<String, Object> m = model("prefixes");
        m.put("blocks", blockRows(all));
        m.put("hasBlock", !blocks.isEmpty());
        if (blocks.isEmpty()) return page("prefixes.html", m);

        long wanted = number(req.queryParams("block"), 0);
        Block block = blocks.stream().filter(b -> b.getId() == wanted).findFirst().orElse(blocks.get(0));
        Cidr6 network = block.network();
        long slots = block.slots();

        Map<Long, Prefix> used = new HashMap<>();
        for (Prefix p : all) {
            if (p.getBlockId() == block.getId()) used.put(p.getSlot(), p);
        }
        long next = IpamService.nextFreeSlot(slots, used.keySet());

        long selected = number(req.queryParams("slot"), next < 0 ? 0 : next);
        if (selected < 0 || selected >= slots) selected = 0;
        long lastPage = (slots - 1) / PAGE;
        long page = Math.max(0, Math.min(lastPage, number(req.queryParams("page"), selected / PAGE)));

        List<Map<String, Object>> cells = new ArrayList<>();
        int width = Math.max(2, Long.toHexString(slots - 1).length());
        for (long slot = page * PAGE; slot < Math.min(slots, (page + 1) * PAGE); slot++) {
            Prefix p = used.get(slot);
            Map<String, Object> c = new HashMap<>();
            c.put("slot", slot);
            c.put("hex", String.format("%0" + width + "x", slot));
            c.put("title", p == null ? "free" : p.getLabel());
            c.put("infra", p != null && p.isInfra());
            c.put("client", p != null && !p.isInfra());
            c.put("selected", slot == selected);
            cells.add(c);
        }

        Prefix current = used.get(selected);
        Cidr6 cidr = network.child(selected, block.getAssignLength());

        m.put("blockId", block.getId());
        m.put("blockName", block.getName());
        m.put("blockCidr", block.getCidr());
        m.put("assignLength", block.getAssignLength());
        m.put("slots", slots);
        m.put("usedCount", used.size());
        m.put("freeCount", slots - used.size());
        m.put("next", next < 0 ? "full" : network.child(next, block.getAssignLength()).toString());
        m.put("cells", cells);
        m.put("paged", lastPage > 0);
        m.put("page", page);
        m.put("pageLabel", (page + 1) + " / " + (lastPage + 1));
        m.put("hasPrevious", page > 0);
        m.put("hasNext", page < lastPage);
        m.put("previousPage", page - 1);
        m.put("nextPage", page + 1);
        m.put("canDelete", used.isEmpty());
        m.put("selectedSlot", selected);
        m.put("selectedCidr", cidr.toString());
        m.put("selectedGateway", cidr.address(1));
        m.put("assigned", current != null);
        m.put("prefixId", current == null ? 0L : current.getId());
        m.put("label", current == null ? "" : current.getLabel());
        m.put("infra", current != null && current.isInfra());
        return page("prefixes.html", m);
    }

    @GET(value = "/clients", name = "clients")
    private Object clients(Request req, Response res)
    {
        List<Prefix> prefixes = ipam.findPrefixes();
        Map<Long, String> accounts = access.summary();
        Map<Long, Tunnel> tunnelled = tunnels.findAll().stream().collect(Collectors.toMap(Tunnel::getPrefixId, t -> t));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Client client : ipam.findClients()) {
            List<Map<String, Object>> owned = new ArrayList<>();
            for (Prefix p : prefixes) {
                if (p.getClientId() != client.getId()) continue;
                owned.add(Map.of("id", p.getId(), "cidr", p.getCidr(), "block", p.getBlockId(), "slot", p.getSlot(), "tunnel", tunnelled.containsKey(p.getId()),
                        "inbound", tunnelled.containsKey(p.getId()) && tunnelled.get(p.getId()).isInbound(), "gateway", gatewayState(p.getId())));
            }
            Map<String, Object> r = new HashMap<>();
            r.put("id", client.getId());
            r.put("name", client.getName());
            r.put("prefixes", owned);
            r.put("account", accounts.getOrDefault(client.getId(), "none"));
            r.put("hasAccount", accounts.containsKey(client.getId()));
            rows.add(r);
        }

        List<Map<String, Object>> blocks = blockRows(prefixes);
        Map<String, Object> m = model("clients");
        m.put("clients", rows);
        m.put("blocks", blocks);
        m.put("hasBlock", !blocks.isEmpty());
        return page("clients.html", m);
    }

    @POST(value = "/blocks", name = "blocks.create")
    @CsrfProtect
    private Object createBlock(Request req, Response res)
    {
        return attempt("/prefixes", () -> {
            Block b = ipam.addBlock(req.queryParams("name"), req.queryParams("cidr"), (int) number(req.queryParams("assign_length"), 64));
            return new Done(b.getCidr() + " added.", "/prefixes?block=" + b.getId());
        });
    }

    @POST(value = "/blocks/:id/delete", name = "blocks.delete")
    @CsrfProtect
    private Object deleteBlock(Request req, Response res)
    {
        long id = number(req.params(":id"), 0);
        return attempt("/prefixes?block=" + id, () -> {
            ipam.deleteBlock(id);
            return new Done("Block deleted.", "/prefixes");
        });
    }

    @POST(value = "/prefixes", name = "prefixes.assign")
    @CsrfProtect
    private Object assign(Request req, Response res)
    {
        long block = number(req.queryParams("block"), 0);
        long slot = number(req.queryParams("slot"), -1);
        String here = "/prefixes?block=" + block + "&slot=" + slot;
        return attempt(here, () -> {
            Prefix p = "client".equals(req.queryParams("kind"))
                    ? ipam.assignClient(block, slot, req.queryParams("label"))
                    : ipam.assignInfra(block, slot, req.queryParams("label"));
            return new Done(p.getCidr() + " assigned to " + p.getLabel() + ".", here);
        });
    }

    @POST(value = "/prefixes/:id/release", name = "prefixes.release")
    @CsrfProtect
    private Object release(Request req, Response res)
    {
        String here = "/prefixes?block=" + number(req.queryParams("block"), 0) + "&slot=" + number(req.queryParams("slot"), 0);
        return attempt(here, () -> new Done(ipam.release(number(req.params(":id"), 0)) + " released.", here));
    }

    @POST(value = "/clients", name = "clients.create")
    @CsrfProtect
    private Object createClient(Request req, Response res)
    {
        return attempt("/clients", () -> {
            Prefix p = ipam.createClient(req.queryParams("name"), number(req.queryParams("block"), 0));
            return new Done(p.getLabel() + " created with " + p.getCidr() + ".", "/clients");
        });
    }

    @POST(value = "/clients/:id/delete", name = "clients.delete")
    @CsrfProtect
    private Object deleteClient(Request req, Response res)
    {
        return attempt("/clients", () -> new Done(ipam.deleteClient(number(req.params(":id"), 0)) + " deleted, prefixes released.", "/clients"));
    }

    private List<Map<String, Object>> blockRows(List<Prefix> prefixes)
    {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Block b : ipam.findBlocks()) {
            long used = prefixes.stream().filter(p -> p.getBlockId() == b.getId()).count();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", b.getId());
            r.put("name", b.getName());
            r.put("cidr", b.getCidr());
            r.put("assignLength", b.getAssignLength());
            r.put("used", used);
            r.put("slots", b.slots());
            rows.add(r);
        }
        return rows;
    }

    private static Map<String, Object> model(String nav)
    {
        Map<String, Object> m = new HashMap<>();
        m.put("nav", nav);
        return m;
    }

    /**
     * Whether the client's router is online. What is behind it is the client's business, so it is not shown here.
     */
    private String gatewayState(long prefixId)
    {
        if (!gateways.isLinked(prefixId)) return "";
        GatewayService.Report report = gateways.report(prefixId);
        return report != null && report.fresh() ? "online" : "offline";
    }
}
