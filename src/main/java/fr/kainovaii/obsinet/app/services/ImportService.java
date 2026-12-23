package fr.kainovaii.obsinet.app.services;

import fr.kainovaii.obsinet.app.models.Block;
import fr.kainovaii.obsinet.app.models.Prefix;
import fr.kainovaii.obsinet.app.net.Cidr6;
import fr.kainovaii.obsinet.app.router.RouterClient;
import fr.kainovaii.obsinet.app.router.RouterMonitor;
import fr.kainovaii.obsinet.app.router.RouterReport;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds prefixes the router already uses but the database does not know.
 */
public class ImportService
{
    private final IpamService ipam = new IpamService();

    public record Found(long blockId, long slot, String cidr, String label) {}

    /**
     * Records everything found as infrastructure.
     */
    public int importAll()
    {
        RouterClient router = RouterMonitor.client();
        List<Found> found = find(ipam.findBlocks(), ipam.findPrefixes(), router.get("/ipv6/address"), router.get("/ipv6/route"));
        for (Found f : found) ipam.assignInfra(f.blockId(), f.slot(), f.label());
        return found.size();
    }

    /**
     * Compares router addresses and routes with the assigned prefixes.
     */
    public static List<Found> find(List<Block> blocks, List<Prefix> prefixes, List<Map<String, String>> addresses, List<Map<String, String>> routes)
    {
        Map<String, Found> out = new LinkedHashMap<>();
        for (Block block : blocks) {
            for (Map<String, String> a : addresses) {
                collect(out, block, a, a.get("address"), a.getOrDefault("interface", "router"));
            }
            for (Map<String, String> r : routes) {
                if (RouterReport.flag(r, "blackhole")) continue;
                collect(out, block, r, r.get("dst-address"), "routed");
            }
        }
        for (Prefix p : prefixes) out.remove(p.getCidr());
        return List.copyOf(out.values());
    }

    private static void collect(Map<String, Found> out, Block block, Map<String, String> row, String text, String label)
    {
        if (RouterReport.flag(row, "disabled")) return;
        Cidr6 used;
        try { used = Cidr6.containing(text); }
        catch (IllegalArgumentException e) { return; }

        long slot = block.network().slotOf(used, block.getAssignLength());
        if (slot < 0) return;
        String cidr = block.network().child(slot, block.getAssignLength()).toString();
        String name = label.replaceAll("[^A-Za-z0-9 ._-]", "-").replaceAll("^[^A-Za-z0-9]+", "");
        String safe = name.isEmpty() ? "router" : name.substring(0, Math.min(48, name.length()));
        out.putIfAbsent(cidr, new Found(block.getId(), slot, cidr, safe));
    }
}
