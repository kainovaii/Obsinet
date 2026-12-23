package fr.kainovaii.obsinet.app.http.controllers;

import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.csrf.annotations.CsrfProtect;
import com.obsidian.core.security.role.HasRole;
import fr.kainovaii.obsinet.app.config.EnvConfig;
import fr.kainovaii.obsinet.app.services.AccessService;
import spark.Request;
import spark.Response;

import java.util.HashMap;
import java.util.Map;

/**
 * Invitations: the admin creates a link, the client opens it to choose a password.
 */
@Controller
public class InviteController extends ActionController
{
    private final AccessService access = new AccessService();

    @POST(value = "/clients/:id/invite", name = "invites.create")
    @HasRole("ADMIN")
    @CsrfProtect
    private Object create(Request req, Response res)
    {
        res.header("Cache-Control", "no-store");
        String token;
        try {
            token = access.invite(number(req.params(":id"), 0));
        } catch (IllegalArgumentException e) {
            token = null;
        }
        if (token == null) return fail("Client not found.", "/clients");

        String site = EnvConfig.get("SITE_URL").replaceAll("/+$", "");
        Map<String, Object> m = new HashMap<>();
        m.put("nav", "clients");
        m.put("clientId", number(req.params(":id"), 0));
        m.put("name", access.invitedName(token));
        m.put("link", site + "/invite/" + token);
        m.put("local", site.isEmpty() || site.contains("localhost") || site.contains("127.0.0.1"));
        return page("invite-link.html", m);
    }

    @GET(value = "/invite/:token", name = "invites.show")
    private Object show(Request req, Response res)
    {
        res.header("Cache-Control", "no-store");
        String name = access.invitedName(req.params(":token"));
        Map<String, Object> m = new HashMap<>();
        m.put("nav", "");
        m.put("valid", name != null);
        m.put("name", name == null ? "" : name);
        m.put("token", name == null ? "" : req.params(":token"));
        return page("invite.html", m);
    }

    @POST(value = "/invite/:token", name = "invites.accept")
    @CsrfProtect
    private Object accept(Request req, Response res)
    {
        String token = req.params(":token");
        String here = access.invitedName(token) == null ? "/login" : "/invite/" + token;
        return attempt(here, () -> {
            access.accept(token, req.queryParams("username"), req.queryParams("password"), req.queryParams("password_confirmation"));
            return new Done("Account ready, you can sign in.", "/login");
        });
    }
}
