package fr.kainovaii.obsinet.app.http.controllers;

import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.csrf.annotations.CsrfProtect;
import com.obsidian.core.security.role.HasRole;
import fr.kainovaii.obsinet.app.models.Job;
import fr.kainovaii.obsinet.app.services.IpamService;
import fr.kainovaii.obsinet.app.services.JobLog;
import fr.kainovaii.obsinet.app.services.TunnelService;
import fr.kainovaii.obsinet.app.wireguard.ConfigVault;
import fr.kainovaii.obsinet.app.wireguard.QrCode;
import spark.Request;
import spark.Response;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Controller
@HasRole("ADMIN")
public class TunnelController extends ActionController
{
    private final TunnelService tunnels = new TunnelService();
    private final IpamService ipam = new IpamService();

    @POST(value = "/prefixes/:id/tunnel", name = "tunnels.create")
    @CsrfProtect
    private Object create(Request req, Response res)
    {
        return attempt(home(req), () -> new Done("Tunnel created.", "/tunnels/" + tunnels.create(number(req.params(":id"), 0))));
    }

    @POST(value = "/prefixes/:id/tunnel/key", name = "tunnels.key")
    @CsrfProtect
    private Object newKey(Request req, Response res)
    {
        return attempt(home(req), () -> new Done("New key active.", "/tunnels/" + tunnels.newKey(number(req.params(":id"), 0))));
    }

    @POST(value = "/prefixes/:id/tunnel/delete", name = "tunnels.delete")
    @CsrfProtect
    private Object delete(Request req, Response res)
    {
        return attempt(home(req), () -> new Done("Tunnel of " + tunnels.remove(number(req.params(":id"), 0)) + " removed.", home(req)));
    }

    @POST(value = "/prefixes/:id/inbound", name = "tunnels.inbound")
    @CsrfProtect
    private Object inbound(Request req, Response res)
    {
        boolean open = "open".equals(req.queryParams("state"));
        return attempt(home(req), () -> new Done("Inbound " + (open ? "open" : "closed") + " for " + tunnels.setInbound(number(req.params(":id"), 0), open) + ".", home(req)));
    }

    @GET(value = "/tunnels/:token", name = "tunnels.config")
    private Object config(Request req, Response res)
    {
        ConfigVault.Entry entry = ConfigVault.find(req.params(":token"));
        return page("tunnel.html", configModel(res, entry, "all", "clients", entry == null ? "/clients" : "/clients/" + entry.clientId()));
    }

    private String home(Request req)
    {
        long client = ipam.clientOf(number(req.params(":id"), 0));
        return client == 0 ? "/clients" : "/clients/" + client;
    }

    /**
     * Model of the page showing a client config, shared with the client portal.
     * Device is "phone", "computer", "linux", or "all".
     */
    static Map<String, Object> configModel(Response res, ConfigVault.Entry entry, String device, String nav, String back)
    {
        res.header("Cache-Control", "no-store");
        Map<String, Object> m = new HashMap<>();
        m.put("nav", nav);
        m.put("back", back);
        m.put("found", entry != null);
        m.put("name", entry == null ? "" : entry.name());
        boolean all = device.equals("all");
        m.put("phone", all || device.equals("phone"));
        m.put("computer", all || device.equals("computer"));
        m.put("linux", all || device.equals("linux"));
        m.put("portal", !all);
        m.put("app", entry == null ? "" : entry.app());
        m.put("quick", entry == null ? "" : entry.quick());
        m.put("qr", entry == null ? "" : QrCode.svg(entry.app()));
        return m;
    }

    @GET(value = "/jobs", name = "jobs")
    private Object jobs(Request req, Response res)
    {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Job j : JobLog.latest(50)) {
            rows.add(Map.of("id", j.getId(), "title", j.getTitle(), "ok", j.isOk(), "lines", List.of(j.getLog().split("\n"))));
        }
        Map<String, Object> m = new HashMap<>();
        m.put("nav", "jobs");
        m.put("jobs", rows);
        return page("jobs.html", m);
    }
}
