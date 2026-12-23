package fr.kainovaii.obsinet.app.traffic;

import fr.kainovaii.obsinet.app.router.RouterMonitor;
import fr.kainovaii.obsinet.app.router.RouterReport;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns measures into what the chart view draws: SVG paths, ticks, and one column per point for the readout and the table.
 * Speeds are averages over each column. A column we did not watch is a gap, not a zero.
 */
public final class TrafficChart
{
    private static final int WIDTH = 1000;
    private static final int HEIGHT = 200;

    /** Period of the chart, cut into columns of the given number of seconds. */
    public enum Range
    {
        DAY("day", "24 hours", 900, 96),
        WEEK("week", "7 days", 7200, 84),
        MONTH("month", "30 days", 28800, 90);

        final String key;
        final String label;
        final int size;
        final int columns;

        Range(String key, String label, int size, int columns)
        {
            this.key = key;
            this.label = label;
            this.size = size;
            this.columns = columns;
        }

        public static Range of(String key)
        {
            for (Range r : values()) if (r.key.equals(key)) return r;
            return DAY;
        }

        /** First second shown, aligned on a column. */
        public long from(long now) { return (now / size + 1) * size - (long) size * columns; }
    }

    private TrafficChart() {}

    /**
     * @param own      measures of the prefix, or of the uplink
     * @param watching measures of the uplink, which tell when we were watching
     */
    public static Map<String, Object> model(Range range, long now, List<TrafficStore.Sample> own, List<TrafficStore.Sample> watching)
    {
        return model(range, now, own, watching, zone());
    }

    static Map<String, Object> model(Range range, long now, List<TrafficStore.Sample> own, List<TrafficStore.Sample> watching, ZoneId zone)
    {
        long from = range.from(now);
        long[] seconds = new long[range.columns];
        double[] down = new double[range.columns];
        double[] up = new double[range.columns];
        double totalDown = 0;
        double totalUp = 0;
        for (TrafficStore.Sample s : watching) {
            int i = column(range, from, s.at());
            if (i >= 0) seconds[i] += s.seconds();
        }
        for (TrafficStore.Sample s : own) {
            int i = column(range, from, s.at());
            if (i < 0) continue;
            down[i] += s.down();
            up[i] += s.up();
            totalDown += s.down();
            totalUp += s.up();
        }

        double peak = 0;
        for (int i = 0; i < range.columns; i++) {
            down[i] = seconds[i] == 0 ? -1 : down[i] * 8 / seconds[i];
            up[i] = seconds[i] == 0 ? -1 : up[i] * 8 / seconds[i];
            peak = Math.max(peak, Math.max(down[i], up[i]));
        }
        double step = step(peak);
        double top = Math.max(step, Math.ceil(peak / step) * step);

        List<Map<String, Object>> columns = new ArrayList<>();
        DateTimeFormatter format = DateTimeFormatter.ofPattern(range == Range.DAY ? "HH:mm" : "EEE d MMM, HH:mm", Locale.ENGLISH);
        for (int i = 0; i < range.columns; i++) {
            long at = from + (long) i * range.size;
            columns.add(Map.of(
                    "time", format.format(Instant.ofEpochSecond(at).atZone(zone)),
                    "known", seconds[i] > 0,
                    "down", speed(Math.max(0, down[i])),
                    "up", speed(Math.max(0, up[i])),
                    "right", i > range.columns / 2));
        }
        List<Map<String, Object>> vertical = new ArrayList<>();
        for (double v = 0; v <= top + step / 2; v += step) {
            vertical.add(Map.of("label", speed(v), "top", percent(100 - v * 100 / top), "y", percent(HEIGHT - v * HEIGHT / top)));
        }

        boolean watched = false;
        for (long s : seconds) watched |= s > 0;
        return Map.of(
                "range", range.key,
                "period", range.label,
                "ready", watched,
                "width", WIDTH,
                "height", HEIGHT,
                "paths", Map.of("downArea", path(down, top, true), "down", path(down, top, false), "up", path(up, top, false)),
                "vertical", vertical,
                "horizontal", horizontal(range, from, zone),
                "columns", columns,
                "totals", Map.of("down", RouterReport.bytes(String.valueOf(totalDown)), "up", RouterReport.bytes(String.valueOf(totalUp)), "zone", zone.getId()));
    }

    /**
     * Speed in decimal units, as providers advertise it.
     */
    static String speed(double bits)
    {
        String[] units = {"bit/s", "kbit/s", "Mbit/s", "Gbit/s"};
        int unit = 0;
        while (bits >= 999.5 && unit < units.length - 1) {
            bits /= 1000;
            unit++;
        }
        String number = bits >= 10 ? String.valueOf(Math.round(bits)) : String.format(Locale.ROOT, "%.1f", bits).replaceAll("\\.0$", "");
        return number + " " + units[unit];
    }

    /**
     * Round step that gives at most four intervals.
     */
    static double step(double peak)
    {
        if (peak <= 0) return 1000;
        double base = Math.pow(10, Math.floor(Math.log10(peak / 4)));
        for (double factor : new double[] {1, 2, 5, 10}) {
            if (peak / (base * factor) <= 4) return Math.max(1, base * factor);
        }
        return base * 10;
    }

    private static int column(Range range, long from, long at)
    {
        long i = at < from ? -1 : (at - from) / range.size;
        return i < range.columns ? (int) i : -1;
    }

    private static String path(double[] values, double top, boolean area)
    {
        StringBuilder out = new StringBuilder();
        double width = (double) WIDTH / values.length;
        for (int i = 0; i < values.length; i++) {
            if (values[i] < 0) continue;
            int start = i;
            while (i + 1 < values.length && values[i + 1] >= 0) i++;
            // A lone point has no neighbour to be joined to, so it is drawn as wide as its column.
            boolean alone = start == i;
            double left = alone ? start * width : (start + 0.5) * width;
            double right = alone ? (start + 1) * width : (i + 0.5) * width;
            out.append(area ? "M" + point(left, 0, top) + "L" : "M").append(point(left, values[start], top));
            for (int k = start + 1; k <= i; k++) out.append('L').append(point((k + 0.5) * width, values[k], top));
            if (alone) out.append('L').append(point(right, values[start], top));
            if (area) out.append('L').append(point(right, 0, top)).append('Z');
        }
        return out.toString();
    }

    private static String point(double x, double value, double top)
    {
        return percent(x) + " " + percent(HEIGHT - value * HEIGHT / top);
    }

    /**
     * Round local times under the chart: every six hours, every day, or every five days.
     */
    private static List<Map<String, Object>> horizontal(Range range, long from, ZoneId zone)
    {
        long end = from + (long) range.size * range.columns;
        DateTimeFormatter format = DateTimeFormatter.ofPattern(range == Range.DAY ? "HH:mm" : range == Range.WEEK ? "EEE d" : "d MMM", Locale.ENGLISH);
        List<Map<String, Object>> out = new ArrayList<>();
        ZonedDateTime t = Instant.ofEpochSecond(from).atZone(zone).truncatedTo(ChronoUnit.DAYS);
        while (t.toEpochSecond() < end) {
            double left = (t.toEpochSecond() - from) * 100.0 / (end - from);
            if (left >= 2 && left <= 96) out.add(Map.of("label", format.format(t), "left", percent(left)));
            t = switch (range) {
                case DAY -> t.plusHours(6);
                case WEEK -> t.plusDays(1);
                case MONTH -> t.plusDays(5);
            };
        }
        return out;
    }

    private static String percent(double value) { return String.format(Locale.ROOT, "%.2f", value); }

    private static ZoneId zone()
    {
        try { return ZoneId.of(RouterMonitor.setting("TIMEZONE", ZoneId.systemDefault().getId())); }
        catch (DateTimeException e) { return ZoneId.systemDefault(); }
    }
}
