package fr.kainovaii.obsinet.app.router;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RouterReportTest
{
    private static final Map<String, String> DROP_INPUT = Map.of("chain", "input", "action", "drop", "in-interface", "wg", ".id", "*1", "bytes", "0");

    private static String level(String title, List<Map<String, String>> filters)
    {
        return RouterReport.checks("wg", List.of(), List.of(), List.of(), filters).stream()
                .filter(c -> c.title().equals(title)).findFirst().orElseThrow().level();
    }

    @Test
    void readsDurations()
    {
        assertEquals(92, RouterReport.seconds("1m32s"));
        assertEquals(93784, RouterReport.seconds("1d2h3m4s"));
        assertEquals(12, RouterReport.seconds("12s340ms"));
        assertEquals(0, RouterReport.seconds("340ms"));
        assertEquals(-1, RouterReport.seconds(""));
        assertEquals(-1, RouterReport.seconds("never"));
        assertEquals(-1, RouterReport.seconds(null));
    }

    @Test
    void reportsAnEmptyFirewall()
    {
        assertEquals("bad", level("Firewall input", List.of()));
        assertEquals("bad", level("Firewall forward", List.of(DROP_INPUT)));
        assertEquals("ok", level("Firewall input", List.of(DROP_INPUT)));
    }

    @Test
    void doesNotTrustNarrowOrDisabledRules()
    {
        assertEquals("bad", level("Firewall input", List.of(Map.of("chain", "input", "action", "drop", "protocol", "tcp"))));
        assertEquals("bad", level("Firewall input", List.of(Map.of("chain", "input", "action", "drop", "disabled", "true"))));
        assertEquals("bad", level("Firewall input", List.of(Map.of("chain", "input", "action", "drop", "in-interface", "ether2"))));
        assertEquals("warn", level("Firewall input", List.of(Map.of("chain", "input", "action", "drop", "in-interface-list", "!LAN"))));
        assertEquals("ok", level("Firewall input", List.of(Map.of("chain", "input", "action", "drop", "disabled", "false"))));
    }
}
