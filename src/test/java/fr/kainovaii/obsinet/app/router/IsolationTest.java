package fr.kainovaii.obsinet.app.router;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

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

    private static Map<String, String> inbound(String cidr, String action)
    {
        return Map.of("chain", "forward", "action", action, "in-interface", "wan", "out-interface", "clients", "dst-address", cidr, "comment", "obsinet:" + cidr);
    }

    @Test
    void singleAddressNeedsItsOwnRuleFirst()
    {
        String device = "obsinet:2001:db8:1:10::d001/128";
        Map<String, String> router = inbound("2001:db8:1:10::/64", "accept");
        Map<String, String> closed = inbound("2001:db8:1:10::d001/128", "drop");
        assertTrue(RouterReport.inboundMatches(device, false, List.of(closed, router)));
        assertFalse(RouterReport.inboundMatches(device, false, List.of(router, closed)));
        assertFalse(RouterReport.inboundMatches(device, false, List.of(router)));
        assertFalse(RouterReport.inboundMatches(device, false, List.of()));
        assertTrue(RouterReport.inboundMatches("obsinet:2001:db8:1:10::/64", true, List.of(closed, router)));
        assertTrue(RouterReport.inboundMatches("obsinet:2001:db8:1:10::/64", false, List.of(closed)));
    }

    private static String level(String disabled, Set<String> suspended)
    {
        String tag = "obsinet:2001:db8:1:10::/64";
        Map<String, String> peer = Map.of("comment", tag, "disabled", disabled, "last-handshake", "10s");
        Map<String, String> route = Map.of("comment", tag);
        List<RouterReport.Check> checks = RouterReport.clientChecks("wan", "clients", Map.of(tag, "bob"), Set.of(), suspended, List.of(peer), List.of(route), List.of());
        return checks.get(1).level();
    }

    @Test
    void suspendedPeersMustBeOffAndOthersOn()
    {
        Set<String> bob = Set.of("obsinet:2001:db8:1:10::/64");
        assertEquals("ok", level("true", bob));
        assertEquals("bad", level("false", bob));
        assertEquals("bad", level("true", Set.of()));
        assertEquals("ok", level("false", Set.of()));
    }
}
