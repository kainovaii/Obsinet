package fr.kainovaii.obsinet.app.http.controllers;

import fr.kainovaii.obsinet.app.models.User;
import fr.kainovaii.obsinet.app.repository.UserRepository;
import fr.kainovaii.obsinet.app.security.LoginGuard;
import com.obsidian.core.di.annotations.Inject;
import com.obsidian.core.http.controller.annotations.Controller;
import com.obsidian.core.routing.methods.GET;
import com.obsidian.core.routing.methods.POST;
import com.obsidian.core.security.auth.Auth;
import com.obsidian.core.security.auth.LoginLockedException;
import com.obsidian.core.security.csrf.annotations.CsrfProtect;
import com.obsidian.core.security.user.RequireLogin;
import com.obsidian.core.validation.RequestValidator;
import com.obsidian.core.validation.ValidationResult;
import spark.Request;
import spark.Response;

import java.util.List;
import java.util.Map;

import static spark.Spark.halt;

@Controller
public class AuthController extends ActionController
{
    @Inject
    UserRepository userRepository;

    /** Serialises the "first account" check + creation so two concurrent requests can't both pass it. */
    private static final Object REGISTER_LOCK = new Object();

    private boolean hasUsers()
    {
        return !userRepository.findAll().isEmpty();
    }

    /**
     * Shows the login form.
     */
    @GET("/login")
    public String loginForm(Request req, Response res)
    {
        if (!hasUsers()) { res.redirect("/register"); halt(); }

        return page("auth/login.html", Map.of("nav", ""));
    }

    /**
     * Handles login form submission.
     * On success, redirects to the originally requested URL
     * On failure, redirects back with an error flash message.
     * Admin accounts only work without the reverse proxy, see LoginGuard.
     */
    @POST("/login")
    @CsrfProtect
    public String login(Request req, Response res)
    {
        try {
            if (new LoginGuard(userRepository).login(req, req.queryParams("username"), req.queryParams("password"))) {
                res.redirect(Auth.getRedirectAfterLogin("/"));
                halt();
            }
            fail("Invalid username or password.", "/login");
            return null;
        } catch (LoginLockedException e) {
            fail(e.getMessage(), "/login");
            return null;
        }
    }

    /**
     * Shows the registration form.
     */
    @GET("/register")
    public String registerForm(Request req, Response res)
    {
        if (hasUsers()) { res.redirect("/login"); halt(); }

        return page("auth/register.html", Map.of("nav", ""));
    }

    /**
     * Handles registration form submission.
     * Validates input, hashes the password, saves the user, then logs them in.
     * On failure, redirects back with validation errors.
     */
    @POST("/register")
    @CsrfProtect
    public String register(Request req, Response res) {

        // Registration is only a bootstrap for the first admin account.
        // Without this check anyone could POST here and get a logged-in session.
        if (hasUsers()) { res.redirect("/login"); halt(); }

        String username = req.queryParams("username");
        String password = req.queryParams("password");

        ValidationResult result = RequestValidator.validateSafe(req, Map.of(
                "username", "required|min:3|max:32",
                "password", "required|min:8|confirmed"
        ));

        if (result.fails()) {
            return page("auth/register.html", Map.of(
                    "nav",    "",
                    "errors", result.getErrors().getErrors(),
                    "old",    Map.of("username", username)
            ));
        }

        if (userRepository.findByUsername(username) != null) {
            return page("auth/register.html", Map.of(
                    "nav",    "",
                    "errors", List.of("This username is already taken."),
                    "old",    Map.of("username", username)
            ));
        }

        synchronized (REGISTER_LOCK)
        {
            if (hasUsers()) { res.redirect("/login"); halt(); }
            // First account = bootstrap admin, otherwise /admin would be unreachable.
            User first = userRepository.create(username, Auth.hashPassword(password));
            first.set("role", "ADMIN");
            first.saveIt();
        }

        Auth.login(username, password);
        res.redirect("/");
        halt();
        return null;
    }

    /**
     * Logs out the current user and redirects to the login page.
     */
    @GET("/logout")
    @RequireLogin
    public String logout(Request req, Response res) {
        Auth.logout();
        res.redirect("/login");
        halt();
        return null;
    }
}