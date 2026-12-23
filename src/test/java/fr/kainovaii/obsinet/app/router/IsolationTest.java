package fr.kainovaii.obsinet.app.router;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class IsolationTest
{
    private static final Map<String, String> INPUT = Map.of("chain", "input", "action", "drop", "in-interface", "clients");
    private static final Map<String, String> FORWARD = Map.of("chain", "forward", "action", "drop", "in-interface", "clients", "out-interface", "!wan");

    @Test
    void needsBothRules()
    {
        assertTrue(RouterReport.isolated("wan", "clients", List.of(INPUT, FORWARD)));
        assertFalse(RouterReport.isolated("wan", "clients", List.of(INPUT)));
        assertFalse(RouterReport.isolated("wan", "clients", List.of(FORWARD)));
    }

    @Test
    void refusesPartialRules()
    {
        Map<String, String> wrongSide = Map.of("chain", "forward", "action", "drop", "in-interface", "clients", "out-interface", "wan");
        Map<String, String> tcpOnly = Map.of("chain", "forward", "action", "drop", "in-interface", "clients", "out-interface", "!wan", "protocol", "tcp");
        Map<String, String> off = Map.of("chain", "forward", "action", "drop", "in-interface", "clients", "out-interface", "!wan", "disabled", "true");
        for (Map<String, String> bad : List.of(wrongSide, tcpOnly, off)) {
            assertFalse(RouterReport.isolated("wan", "clients", List.of(INPUT, bad)));
        }
    }
}
