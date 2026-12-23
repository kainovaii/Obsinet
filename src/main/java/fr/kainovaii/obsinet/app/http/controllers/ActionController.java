package fr.kainovaii.obsinet.app.http.controllers;

import com.obsidian.core.http.RequestContext;
import com.obsidian.core.http.ResponseContext;
import com.obsidian.core.http.controller.BaseController;
import com.obsidian.core.security.auth.Auth;
import fr.kainovaii.obsinet.app.http.AssetVersion;
import fr.kainovaii.obsinet.app.models.User;
import fr.kainovaii.obsinet.app.router.RouterException;
import spark.Session;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import static spark.Spark.halt;

/**
 * Shared page rendering and form handling.
 * The user and the messages shown on a page are read from the visitor's own session on each render,
 * because the framework keeps its versions in variables shared by every visitor (core 4.0.1).
 */
public abstract class ActionController extends BaseController
{
    private static final String MESSAGES = "obsinet_messages";

    protected record Done(String message, String location) {}

    protected String page(String template, Map<String, Object> model)
    {
        User user = currentUser();
        Map<String, Object> m = new HashMap<>(model);
        m.put("isLogged", user != null);
        m.put("loggedUser", user == null
                ? Map.of("username", "", "role", "")
                : Map.of("username", user.getUsername(), "role", user.getRole()));
        m.put("flashes", takeMessages());
        m.put("assets", AssetVersion.get());
        m.put("theme", ThemeController.current(RequestContext.get()));
        m.put("here", ThemeController.here(RequestContext.get()));
        return render(template, m);
    }

    protected static User currentUser()
    {
        Object user = Auth.user();
        return user instanceof User u ? u : null;
    }

    protected static Object succeed(String message, String location) { return redirect("success", message, location); }

    protected static Object fail(String message, String location) { return redirect("error", message, location); }

    /**
     * Runs an action and redirects with its result. Redirects throw, so they stay outside the try block.
     */
    protected Object attempt(String onError, Supplier<Done> action)
    {
        Done done = null;
        String refused = "";
        try {
            done = action.get();
        } catch (IllegalArgumentException e) {
            refused = e.getMessage();
        } catch (RouterException e) {
            refused = routerMessage(e);
        }
        return done != null ? succeed(done.message(), done.location()) : fail(refused, onError);
    }

    /**
     * Text shown when the router refuses. Overridden where the details must stay private.
     */
    protected String routerMessage(RouterException e) { return e.getMessage(); }

    protected static long number(String text, long fallback)
    {
        try { return Long.parseLong(text.trim()); }
        catch (RuntimeException e) { return fallback; }
    }

    private static Object redirect(String type, String message, String location)
    {
        RequestContext.get().session(true).attribute(MESSAGES, new HashMap<>(Map.of(type, message)));
        ResponseContext.get().redirect(location);
        halt();
        return null;
    }

    private static Map<String, String> takeMessages()
    {
        Session session = RequestContext.get().session(false);
        if (session == null) return Map.of();
        Map<String, String> messages = session.attribute(MESSAGES);
        if (messages == null) return Map.of();
        session.removeAttribute(MESSAGES);
        return messages;
    }
}
