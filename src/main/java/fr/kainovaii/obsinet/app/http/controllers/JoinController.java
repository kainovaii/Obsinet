package fr.kainovaii.obsinet.app.http.controllers;

import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.POST;
import fr.kainovaii.obsinet.app.router.RouterException;
import fr.kainovaii.obsinet.app.services.GatewayService;
import fr.kainovaii.obsinet.app.services.TunnelService;
import fr.kainovaii.obsinet.app.wireguard.JoinCodes;
import spark.Request;
import spark.Response;

/**
 * Called by the obsinet client, which has no session: a one-time code to join, then the token of its router.
 * Answers in plain text, one "name=value" per line, or a single "error=" line.
 */
@Controller
public class JoinController extends ActionController
{
    private final TunnelService tunnels = new TunnelService();
    private final GatewayService gateways = new GatewayService();

    @POST(value = "/portal/join", name = "portal.join")
    private Object join(Request req, Response res)
    {
        res.type("text/plain; charset=utf-8");
        res.header("Cache-Control", "no-store");
        String code = req.queryParams("code");
        JoinCodes.Entry entry = JoinCodes.take(code);
        if (entry == null) return refuse(res, 403, "This code is wrong, expired or already used. Create a new one in your portal.");
        try {
            return tunnels.join(entry.clientId(), entry.prefixId(), req.queryParams("key"), "yes".equals(req.queryParams("lan")));
        } catch (IllegalArgumentException e) {
            JoinCodes.restore(code, entry);
            return refuse(res, 400, e.getMessage());
        } catch (RouterException e) {
            JoinCodes.restore(code, entry);
            return refuse(res, 503, "The network could not apply this change. Try again later with the same code.");
        }
    }

    /**
     * State of a client router. The answer only holds ports to open, never commands.
     */
    @POST(value = "/portal/report", name = "portal.report")
    private Object report(Request req, Response res)
    {
        res.type("text/plain; charset=utf-8");
        res.header("Cache-Control", "no-store");
        String answer = gateways.receive(req.queryParams("token"), req.queryParams("lan"), req.queryParams("hosts"),
                req.queryParams("local"), req.queryParams("applied"));
        return answer == null ? refuse(res, 403, "unlinked") : answer;
    }

    private static String refuse(Response res, int status, String message)
    {
        res.status(status);
        return "error=" + message + "\n";
    }
}
