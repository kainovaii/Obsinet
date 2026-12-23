package fr.kainovaii.obsinet.app.traffic;

import com.obsidian.core.database.DB;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Traffic history. Prefix 0 is the uplink: it gets a row for every measure, so it also tells when we were watching.
 * Five-minute rows become hourly after three days, and everything is forgotten after forty.
 */
public class TrafficStore
{
    public static final long UPLINK = 0;
    public static final int SPAN = 300;
    private static final int HOUR = 3600;
    private static final int DAY = 86400;

    /** Bytes as the client sees them. Seconds is how long the measure covers, zero for anything but the uplink. */
    public record Sample(long prefixId, long at, long seconds, long down, long up) {}

    /**
     * Saves one round of measures, then tidies up old ones.
     */
    public void save(long now, List<Sample> samples)
    {
        DB.withTransaction(() -> {
            for (Sample s : samples) {
                DB.exec("INSERT INTO samples (prefix_id, at, span, seconds, down, up) VALUES (?, ?, ?, ?, ?, ?)"
                                + " ON CONFLICT (prefix_id, at, span) DO UPDATE SET seconds = samples.seconds + excluded.seconds,"
                                + " down = samples.down + excluded.down, up = samples.up + excluded.up",
                        s.prefixId(), s.at() / SPAN * SPAN, SPAN, s.seconds(), s.down(), s.up());
            }
            long recent = (now - 3 * DAY) / HOUR * HOUR;
            DB.exec("INSERT INTO samples (prefix_id, at, span, seconds, down, up)"
                    + " SELECT prefix_id, at / 3600 * 3600, 3600, SUM(seconds), SUM(down), SUM(up) FROM samples"
                    + " WHERE span = 300 AND at < ? GROUP BY prefix_id, at / 3600 * 3600", recent);
            DB.exec("DELETE FROM samples WHERE span = 300 AND at < ?", recent);
            DB.exec("DELETE FROM samples WHERE at < ?", now - 40 * DAY);
            return null;
        });
    }

    public List<Sample> since(long prefixId, long from)
    {
        return rows("SELECT prefix_id, at, seconds, down, up FROM samples WHERE prefix_id = ? AND at >= ? ORDER BY at", prefixId, from);
    }

    /**
     * Total of every prefix, uplink left out.
     */
    public Map<Long, Sample> totals(long from)
    {
        Map<Long, Sample> out = new HashMap<>();
        for (Sample s : rows("SELECT prefix_id, 0 AS at, 0 AS seconds, SUM(down) AS down, SUM(up) AS up FROM samples WHERE prefix_id <> 0 AND at >= ? GROUP BY prefix_id", from)) {
            out.put(s.prefixId(), s);
        }
        return out;
    }

    /**
     * Forgets a prefix, so its next owner never sees this traffic. Runs inside the caller's transaction.
     */
    public static void forget(long prefixId) { DB.exec("DELETE FROM samples WHERE prefix_id = ?", prefixId); }

    private static List<Sample> rows(String sql, Object... params)
    {
        return DB.withConnection(() -> {
            List<Sample> out = new ArrayList<>();
            for (Map<String, Object> r : DB.findAll(sql, params)) {
                out.add(new Sample(number(r, "prefix_id"), number(r, "at"), number(r, "seconds"), number(r, "down"), number(r, "up")));
            }
            return out;
        });
    }

    private static long number(Map<String, Object> row, String key)
    {
        return row.get(key) instanceof Number n ? n.longValue() : 0;
    }
}
