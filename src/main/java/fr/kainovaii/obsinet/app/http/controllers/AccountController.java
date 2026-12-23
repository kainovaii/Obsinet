package fr.kainovaii.obsinet.app.http.controllers;

import com.obsidian.core.database.DB;
import com.obsidian.core.di.annotations.Inject;
import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.auth.Auth;
import com.obsidian.core.security.auth.LoginLockedException;
import com.obsidian.core.security.csrf.annotations.CsrfProtect;
import com.obsidian.core.security.user.RequireLogin;
import fr.kainovaii.obsinet.app.models.User;
import fr.kainovaii.obsinet.app.repository.UserRepository;
import spark.Request;
import spark.Response;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Personal space: account info and password change. */
@Controller
@RequireLogin
public class AccountController extends ActionController
{
    @Inject
    UserRepository userRepository;

    @GET(value = "/account", name = "account.index")
    private Object index(Request req, Response res)
    {
        User me = currentUser();
        Map<String, Object> m = new HashMap<>();
        m.put("nav", "");
        if (me == null)
        {
            m.put("username", "");
            m.put("role", "");
            return page("account.html", m);
        }

        m.put("username", me.getUsername());
        m.put("role", me.getRole() == null ? "USER" : me.getRole());
        return page("account.html", m);
    }

    @POST(value = "/account/password", name = "account.password")
    @CsrfProtect
    private Object changePassword(Request req, Response res)
    {
        User me = currentUser();
        if (me == null) return fail("Not logged in.", "/login");

        String current = Optional.ofNullable(req.queryParams("current")).orElse("");
        String next = Optional.ofNullable(req.queryParams("password")).orElse("");
        String confirm = Optional.ofNullable(req.queryParams("password_confirmation")).orElse("");

        if (next.length() < 8)
            return fail("New password must be at least 8 characters.", "/account");
        if (!next.equals(confirm))
            return fail("Password confirmation does not match.", "/account");
        if (next.equals(current))
            return fail("New password must be different from the current one.", "/account");

        // Verify the current password through the normal login path (also counts toward the lockout).
        try
        {
            if (!Auth.login(me.getUsername(), current))
                return fail("Current password is incorrect.", "/account");
        }
        catch (LoginLockedException e)
        {
            return fail(e.getMessage(), "/account");
        }

        long myId = ((Number) me.getId()).longValue();
        DB.withTransaction(() -> {
            User fresh = userRepository.findById(myId);
            fresh.set("password", Auth.hashPassword(next));
            fresh.saveIt();
            return null;
        });
        return succeed("Password updated.", "/account");
    }
}
