package fr.kainovaii.obsinet.app.traffic;

import fr.kainovaii.obsinet.app.config.EnvConfig;
import fr.kainovaii.obsinet.app.models.Prefix;
import fr.kainovaii.obsinet.app.router.RouterException;
import fr.kainovaii.obsinet.app.router.RouterMonitor;
import fr.kainovaii.obsinet.app.services.IpamService;
import fr.kainovaii.obsinet.app.services.TunnelService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Reads the traffic counters of the router every five minutes and stores what was added since the last time.
 */
public final class TrafficSampler
{
    private static final Logger LOGGER = LoggerFactory.getLogger(TrafficSampler.class);
    private static final long LONGEST_GAP = 3600;

    private final TrafficStore store = new TrafficStore();
    private final IpamService ipam = new IpamService();
    private Map<String, long[]> previous;
    private long previousAt;
    private boolean failing;

    /**
     * Starts measuring in the background. Does nothing without a router.
     */
    public static void start()
    {
        if (EnvConfig.get("ROUTER_URL").isEmpty()) return;
        TrafficSampler sampler = new TrafficSampler();
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "traffic-sampler");
            thread.setDaemon(true);
            return thread;
        });
        timer.scheduleAtFixedRate(sampler::tick, 5, TrafficStore.SPAN, TimeUnit.SECONDS);
    }

    private void tick()
    {
        try {
            measure(System.currentTimeMillis() / 1000, RouterMonitor.client().get("/interface/wireguard/peers"));
            failing = false;
        } catch (RuntimeException e) {
            if (!failing) LOGGER.warn("Traffic was not measured: {}", e instanceof RouterException ? e.getMessage() : e.toString());
            failing = true;
        }
    }

    /**
     * Compares the counters with the previous ones. The first reading, and one after more than an hour, only set the starting point.
     */
    void measure(long now, List<Map<String, String>> peers)
    {
        Map<String, long[]> current = new HashMap<>();
        for (Map<String, String> p : peers) {
            String tag = p.getOrDefault("comment", "");
            boolean uplink = RouterMonitor.uplink().equals(p.get("interface"));
            if (!uplink && !tag.startsWith("obsinet:")) continue;
            String key = (uplink ? "uplink" : tag) + " " + p.get(".id");
            long rx = counter(p.get("rx"));
            long tx = counter(p.get("tx"));
            current.put(key, uplink ? new long[] {rx, tx} : new long[] {tx, rx});
        }

        long elapsed = now - previousAt;
        if (previous != null && elapsed > 0 && elapsed <= LONGEST_GAP) {
            Map<String, long[]> added = new HashMap<>();
            current.forEach((key, value) -> {
                long[] before = previous.getOrDefault(key, new long[] {0, 0});
                long[] sum = added.computeIfAbsent(key.substring(0, key.lastIndexOf(' ')), k -> new long[2]);
                for (int i = 0; i < 2; i++) sum[i] += value[i] >= before[i] ? value[i] - before[i] : value[i];
            });
            store.save(now, samples(now - 1, elapsed, added));
        }
        previous = current;
        previousAt = now;
    }

    private List<TrafficStore.Sample> samples(long at, long elapsed, Map<String, long[]> added)
    {
        List<TrafficStore.Sample> out = new ArrayList<>();
        long[] uplink = added.getOrDefault("uplink", new long[2]);
        out.add(new TrafficStore.Sample(TrafficStore.UPLINK, at, elapsed, uplink[0], uplink[1]));
        for (Prefix p : ipam.findPrefixes()) {
            long[] bytes = added.get(TunnelService.tag(p));
            if (bytes != null && bytes[0] + bytes[1] > 0) out.add(new TrafficStore.Sample(p.getId(), at, 0, bytes[0], bytes[1]));
        }
        return out;
    }

    private static long counter(String text)
    {
        try { return Long.parseLong(text); }
        catch (NumberFormatException e) { return 0; }
    }
}
