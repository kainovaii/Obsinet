package fr.kainovaii.obsinet.app.http.controllers;

import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.csrf.annotations.CsrfProtect;
import spark.Request;
import spark.Response;

/**
 * Dark or light colors, kept in a cookie so the choice also applies before signing in.
 * The route is under /account because reverse proxies already let that path through.
 */
@Controller
public class ThemeController extends ActionController
{
    private static final String COOKIE = "obsinet_theme";
    private static final String LIGHT = "light";
    private static final String DARK = "dark";
    private static final int ONE_YEAR = 365 * 24 * 3600;

    @POST(value = "/account/theme", name = "account.theme")
    @CsrfProtect
    private Object change(Request req, Response res)
    {
        String theme = LIGHT.equals(req.queryParams("theme")) ? LIGHT : DARK;
        res.header("Set-Cookie", COOKIE + "=" + theme + "; Path=/; Max-Age=" + ONE_YEAR + "; HttpOnly; SameSite=Lax");
        res.redirect(safe(req.queryParams("back")));
        return "";
    }

    static String current(Request req) { return LIGHT.equals(req.cookie(COOKIE)) ? LIGHT : DARK; }

    /**
     * Address to come back to after a change, or nothing when the page was the answer to a form.
     */
    static String here(Request req)
    {
        if (!"GET".equals(req.requestMethod())) return "";
        String query = req.queryString();
        return safe(query == null ? req.pathInfo() : req.pathInfo() + "?" + query);
    }

    /**
     * Only paths of this site, so the form cannot send a visitor elsewhere.
     */
    static String safe(String path) { return path != null && path.matches("/([A-Za-z0-9_-][A-Za-z0-9/_?=&.-]*)?") ? path : "/"; }
}
