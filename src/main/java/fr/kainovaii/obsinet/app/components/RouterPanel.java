package fr.kainovaii.obsinet.app.components;

import com.obsidian.core.livecomponents.annotations.Action;
import com.obsidian.core.livecomponents.annotations.LiveComponentImpl;
import com.obsidian.core.livecomponents.core.LiveComponent;
import com.obsidian.core.security.auth.Auth;
import fr.kainovaii.obsinet.app.router.RouterException;
import fr.kainovaii.obsinet.app.router.RouterMonitor;
import fr.kainovaii.obsinet.app.services.ImportService;

import java.util.Map;

@LiveComponentImpl
public class RouterPanel extends LiveComponent
{
    private String message = "";

    @Action
    public void refresh() {}

    /**
     * Records the prefixes the router already uses as infrastructure. Only the database changes.
     */
    @Action
    public void importUsed()
    {
        if (!Auth.hasRole("ADMIN")) return;
        try {
            new ImportService().importAll();
        } catch (IllegalArgumentException | RouterException e) {
            message = e.getMessage();
        }
        RouterMonitor.expire();
    }

    public String getMessage() { return message; }

    /**
     * Components can be mounted from any page, so the role is checked here and not only on the route.
     */
    public Map<String, Object> getRouter()
    {
        return Auth.hasRole("ADMIN")
                ? RouterMonitor.view()
                : Map.of("configured", true, "connected", false, "error", "Sign in as an admin to see the router.");
    }

    @Override
    public String template() { return "components/router-panel.html"; }
}
