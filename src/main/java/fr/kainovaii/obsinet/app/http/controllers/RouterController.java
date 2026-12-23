package fr.kainovaii.obsinet.app.http.controllers;

import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.security.role.HasRole;
import spark.Request;
import spark.Response;

import java.util.Map;

@Controller
@HasRole("ADMIN")
public class RouterController extends ActionController
{
    @GET(value = "/router", name = "router")
    private Object index(Request req, Response res)
    {
        return page("router.html", Map.of("nav", "router"));
    }
}
