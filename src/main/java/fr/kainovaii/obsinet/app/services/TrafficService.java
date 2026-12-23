package fr.kainovaii.obsinet.app.services;

import fr.kainovaii.obsinet.app.models.Prefix;
import fr.kainovaii.obsinet.app.router.RouterReport;
import fr.kainovaii.obsinet.app.traffic.TrafficChart;
import fr.kainovaii.obsinet.app.traffic.TrafficStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Traffic as the pages show it.
 */
public class TrafficService
{
    private final TrafficStore store = new TrafficStore();

    /**
     * Chart of a prefix, or of the uplink with {@link TrafficStore#UPLINK}.
     */
    public Map<String, Object> chart(long prefixId, String range)
    {
        long now = System.currentTimeMillis() / 1000;
        TrafficChart.Range r = TrafficChart.Range.of(range);
        List<TrafficStore.Sample> uplink = store.since(TrafficStore.UPLINK, r.from(now));
        return TrafficChart.model(r, now, prefixId == TrafficStore.UPLINK ? uplink : store.since(prefixId, r.from(now)), uplink);
    }

    /**
     * Prefixes that moved the most data over the period, with the length of their bar.
     */
    public List<Map<String, Object>> top(List<Prefix> prefixes, String range, int limit)
    {
        Map<Long, TrafficStore.Sample> totals = store.totals(TrafficChart.Range.of(range).from(System.currentTimeMillis() / 1000));
        List<Prefix> used = prefixes.stream()
                .filter(p -> totals.containsKey(p.getId()))
                .sorted(Comparator.comparingLong((Prefix p) -> sum(totals.get(p.getId()))).reversed())
                .limit(limit)
                .toList();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Prefix p : used) {
            TrafficStore.Sample s = totals.get(p.getId());
            long most = Math.max(1, sum(totals.get(used.get(0).getId())));
            rows.add(Map.of("id", p.getId(), "name", p.getLabel(), "cidr", p.getCidr(), "width", Math.max(1, sum(s) * 100 / most),
                    "total", RouterReport.bytes(String.valueOf(sum(s))),
                    "down", RouterReport.bytes(String.valueOf(s.down())), "up", RouterReport.bytes(String.valueOf(s.up()))));
        }
        return rows;
    }

    private static long sum(TrafficStore.Sample s) { return s.down() + s.up(); }
}
