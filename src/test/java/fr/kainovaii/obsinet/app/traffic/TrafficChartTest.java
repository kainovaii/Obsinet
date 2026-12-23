package fr.kainovaii.obsinet.app.traffic;

import org.junit.jupiter.api.Test;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TrafficChartTest
{
    @Test
    void speedsAreReadable()
    {
        assertEquals("0 bit/s", TrafficChart.speed(0));
        assertEquals("1.5 kbit/s", TrafficChart.speed(1500));
        assertEquals("1 Mbit/s", TrafficChart.speed(999_900));
        assertEquals("940 Mbit/s", TrafficChart.speed(940_000_000));
    }

    @Test
    void axisStaysReadable()
    {
        for (double peak : new double[] {3, 99, 1001, 42_000, 7.7e6, 9.4e8}) {
            double intervals = Math.ceil(peak / TrafficChart.step(peak));
            assertEquals(true, intervals >= 1 && intervals <= 4);
        }
    }

    @Test
    void unwatchedTimeIsAGapNotAZero()
    {
        long now = 1_000_000_800L;
        TrafficStore.Sample uplink = new TrafficStore.Sample(0, now - 1000, 300, 0, 0);
        TrafficStore.Sample own = new TrafficStore.Sample(5, now - 1000, 0, 37_500_000, 0);
        Map<String, Object> m = TrafficChart.model(TrafficChart.Range.DAY, now, List.of(own), List.of(uplink), ZoneOffset.UTC);
        List<?> known = ((List<?>) m.get("columns")).stream().filter(c -> Boolean.TRUE.equals(((Map<?, ?>) c).get("known"))).toList();
        assertEquals(1, known.size());
        assertEquals("1 Mbit/s", ((Map<?, ?>) known.get(0)).get("down"));
    }
}
