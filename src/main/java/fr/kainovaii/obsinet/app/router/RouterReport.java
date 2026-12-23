package fr.kainovaii.obsinet.app.router;

import fr.kainovaii.obsinet.app.net.Cidr6;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns raw RouterOS rows into what the page shows. No network access here.
 */
public final class RouterReport
{
    static final long HANDSHAKE_LIMIT = 200;
    private static final Pattern DURATION = Pattern.compile("(\\d+)([wdhms])(?!s)");
    private static final Set<String> NEUTRAL = Set.of(".id", "chain", "action", "comment", "disabled", "dynamic", "invalid", "bytes", "packets", "log", "log-prefix", "in-interface", "reject-with", ".nextid", ".about");

    private RouterReport() {}

    /** One line of the checklist. Level is "ok", "warn" or "bad". */
    public record Check(String level, String title, String detail) {}

    /**
     * Builds the checklist: uplink, default route, one unused-space route per block, then the firewall.
     */
    public static List<Check> checks(String uplink, List<String> blocks, List<Map<String, String>> peers,
                                     List<Map<String, String>> routes, List<Map<String, String>> filters)
    {
        List<Check> out = new ArrayList<>();
        out.add(uplinkCheck(uplink, peers));

        boolean defaultRoute = routes.stream().anyMatch(r -> "::/0".equals(r.get("dst-address")) && flag(r, "active"));
        out.add(defaultRoute
                ? new Check("ok", "Default route", "::/0 is active.")
                : new Check("bad", "Default route", "No active ::/0 route, nothing can reach the internet over IPv6."));

        for (String block : blocks) {
            boolean covered = routes.stream().anyMatch(r -> flag(r, "blackhole") && !flag(r, "disabled") && samePrefix(block, r.get("dst-address")));
            out.add(covered
                    ? new Check("ok", "Unused space", block + " has its blackhole route.")
                    : new Check("warn", "Unused space", block + " has no blackhole route, traffic to unused prefixes can loop."));
        }

        out.add(firewallCheck("input", "The router itself is", uplink, filters));
        out.add(firewallCheck("forward", "Machines behind the router are", uplink, filters));
        return out;
    }

    /**
     * Checks that apply once a client interface exists: isolation, then one line per tunnel in the database.
     */
    public static List<Check> clientChecks(String uplink, String clients, Map<String, String> tunnels, Set<String> open, Set<String> suspended, List<Map<String, String>> peers,
                                           List<Map<String, String>> routes, List<Map<String, String>> filters)
    {
        List<Check> out = new ArrayList<>();
        out.add(isolated(uplink, clients, filters)
                ? new Check("ok", "Client isolation", "Clients can reach the internet, not your network or each other.")
                : new Check("bad", "Client isolation", "Missing drop rules for " + clients + ". Tunnels cannot be created until they exist."));

        for (Map.Entry<String, String> t : tunnels.entrySet()) {
            Map<String, String> peer = peers.stream().filter(p -> t.getKey().equals(p.get("comment"))).findFirst().orElse(null);
            boolean routed = routes.stream().anyMatch(r -> t.getKey().equals(r.get("comment")) && !flag(r, "disabled"));
            String title = "Tunnel " + t.getValue();
            boolean off = peer != null && flag(peer, "disabled");
            if (peer != null && routed && suspended.contains(t.getKey())) {
                out.add(off
                        ? new Check("ok", title, "Suspended, switched off on the router.")
                        : new Check("bad", title, "This client is suspended, but its peer is on. Resume it, then suspend it again."));
                continue;
            }
            if (off && routed) {
                out.add(new Check("bad", title, "Its peer is disabled on the router, but the client is not suspended. Enable it on the router."));
                continue;
            }
            if (peer == null || !routed) {
                out.add(new Check("bad", title, "Its peer or its route is missing on the router. Remove the tunnel and create it again."));
                continue;
            }
            if (!inboundMatches(t.getKey(), open.contains(t.getKey()), filters)) {
                out.add(new Check("bad", title, "Its inbound firewall rule does not match Obsinet. Close inbound, then open it again if needed."));
                continue;
            }
            long age = seconds(peer.get("last-handshake"));
            if (age < 0) out.add(new Check("warn", title, "Ready, the client has never connected."));
            else if (age <= HANDSHAKE_LIMIT) out.add(new Check("ok", title, "Connected, last handshake " + age + "s ago."));
            else out.add(new Check("warn", title, "Not connected, last handshake " + peer.get("last-handshake") + " ago."));
        }
        return out;
    }

    /**
     * Compares what the first deciding rule does with what Obsinet expects. A single address always needs its own rule,
     * since the one of its router covers it too.
     */
    static boolean inboundMatches(String tag, boolean open, List<Map<String, String>> filters)
    {
        Cidr6 own = Cidr6.parse(tag.substring("obsinet:".length()));
        for (Map<String, String> f : filters) {
            if (!f.getOrDefault("comment", "").startsWith("obsinet:") || flag(f, "disabled")) continue;
            Cidr6 target;
            try { target = Cidr6.containing(f.get("dst-address")); }
            catch (IllegalArgumentException e) { continue; }
            if (!target.contains(own)) continue;
            return tag.equals(f.get("comment")) && f.getOrDefault("action", "accept").equals(open ? "accept" : "drop");
        }
        return !open && !own.isSingleAddress();
    }

    /**
     * True for an enabled forward rule that drops traffic coming from the uplink towards any interface.
     */
    public static boolean dropsForward(Map<String, String> rule, String uplink)
    {
        String action = rule.getOrDefault("action", "accept");
        String in = rule.get("in-interface");
        return "forward".equals(rule.get("chain"))
                && (action.equals("drop") || action.equals("reject"))
                && !flag(rule, "disabled")
                && (in == null || in.equals(uplink))
                && NEUTRAL.containsAll(rule.keySet());
    }

    /**
     * True when clients can neither open connections to the router nor go anywhere but the uplink.
     */
    public static boolean isolated(String uplink, String clients, List<Map<String, String>> filters)
    {
        boolean input = false;
        boolean forward = false;
        for (Map<String, String> f : filters) {
            String action = f.getOrDefault("action", "accept");
            if (flag(f, "disabled") || !(action.equals("drop") || action.equals("reject"))) continue;
            if (!clients.equals(f.get("in-interface"))) continue;

            Set<String> keys = new HashSet<>(f.keySet());
            if ("input".equals(f.get("chain")) && NEUTRAL.containsAll(keys)) input = true;
            boolean elsewhere = ("!" + uplink).equals(f.get("out-interface"));
            keys.remove("out-interface");
            if ("forward".equals(f.get("chain")) && elsewhere && NEUTRAL.containsAll(keys)) forward = true;
        }
        return input && forward;
    }

    /**
     * Seconds in a RouterOS duration such as "1m32s", or -1 when there is none.
     */
    public static long seconds(String text)
    {
        if (text == null || text.isBlank()) return -1;
        Matcher m = DURATION.matcher(text);
        long total = 0;
        boolean found = text.endsWith("ms");
        while (m.find()) {
            if (m.group(2).equals("m") && text.startsWith("ms", m.start(2))) continue;
            found = true;
            total += Long.parseLong(m.group(1)) * switch (m.group(2)) {
                case "w" -> 604800;
                case "d" -> 86400;
                case "h" -> 3600;
                case "m" -> 60;
                default -> 1;
            };
        }
        return found ? total : -1;
    }

    /**
     * RouterOS flags are "true"/"false", "yes"/"no", or an empty value when merely present.
     */
    public static boolean flag(Map<String, String> row, String key)
    {
        String v = row.get(key);
        return v != null && !v.equals("false") && !v.equals("no");
    }

    public static String bytes(String text)
    {
        double value;
        try { value = Double.parseDouble(text); }
        catch (RuntimeException e) { return "0 B"; }
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return (unit == 0 ? String.valueOf((long) value) : String.format(java.util.Locale.ROOT, "%.1f", value)) + " " + units[unit];
    }

    private static Check uplinkCheck(String uplink, List<Map<String, String>> peers)
    {
        long best = -1;
        for (Map<String, String> p : peers) {
            if (!uplink.equals(p.get("interface")) || flag(p, "disabled")) continue;
            long age = seconds(p.get("last-handshake"));
            if (age >= 0 && (best < 0 || age < best)) best = age;
        }
        if (best < 0) return new Check("bad", "Uplink", uplink + " has never completed a handshake.");
        return best <= HANDSHAKE_LIMIT
                ? new Check("ok", "Uplink", uplink + " is up, last handshake " + best + "s ago.")
                : new Check("bad", "Uplink", uplink + " looks down, last handshake " + best + "s ago.");
    }

    /**
     * Looks for an enabled drop rule that catches everything coming from the uplink.
     */
    private static Check firewallCheck(String chain, String subject, String uplink, List<Map<String, String>> filters)
    {
        String title = "Firewall " + chain;
        boolean partial = false;
        for (Map<String, String> f : filters) {
            if (!chain.equals(f.get("chain")) || flag(f, "disabled")) continue;
            String action = f.getOrDefault("action", "accept");
            if (!action.equals("drop") && !action.equals("reject")) continue;

            String in = f.get("in-interface");
            boolean fromUplink = in == null || in.equals(uplink);
            boolean catchAll = NEUTRAL.containsAll(f.keySet());
            if (fromUplink && catchAll) return new Check("ok", title, "Unmatched traffic from " + uplink + " is dropped.");
            if (f.containsKey("in-interface-list")) partial = true;
        }
        return partial
                ? new Check("warn", title, "A drop rule uses an interface list. Check by hand that it covers " + uplink + ".")
                : new Check("bad", title, "No rule drops traffic from " + uplink + ". " + subject + " open to the internet.");
    }

    private static boolean samePrefix(String expected, String actual)
    {
        try { return Cidr6.parse(expected).equals(Cidr6.parse(actual)); }
        catch (IllegalArgumentException e) { return false; }
    }
}
