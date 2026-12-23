package fr.kainovaii.obsinet.app.net;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class Cidr6Test
{
    private final Cidr6 block = Cidr6.parse("2001:db8:1b00:dc00::/56");

    @Test
    void splitsA56Into256Networks()
    {
        assertEquals(256, block.childCount(64));
        assertEquals("2001:db8:1b00:dc00::/64", block.child(0, 64).toString());
        assertEquals("2001:db8:1b00:dc10::/64", block.child(16, 64).toString());
        assertEquals("2001:db8:1b00:dcff::/64", block.child(255, 64).toString());
        assertThrows(IllegalArgumentException.class, () -> block.child(256, 64));
    }

    @Test
    void givesTheGatewayAddress()
    {
        assertEquals("2001:db8:1b00:dc10::1", block.child(16, 64).address(1));
    }

    @Test
    void splitsA44Into56s()
    {
        Cidr6 big = Cidr6.parse("2001:db8:10::/44");
        assertEquals(4096, big.childCount(56));
        assertEquals("2001:db8:1f:ff00::/56", big.child(4095, 56).toString());
    }

    @Test
    void detectsOverlaps()
    {
        assertTrue(block.overlaps(Cidr6.parse("2001:db8:1b00:dc10::/64")));
        assertTrue(Cidr6.parse("2001:db8:1b00::/48").overlaps(block));
        assertFalse(block.overlaps(Cidr6.parse("2001:db8:1b00:dd00::/56")));
    }

    @Test
    void usesTheCanonicalForm()
    {
        assertEquals("2001:db8::/32", Cidr6.parse("2001:0DB8:0:0:0:0:0:0/32").toString());
        assertEquals("2001:db8:0:1::/64", Cidr6.parse("2001:db8:0:1::/64").toString());
        assertEquals("::/0", Cidr6.parse("::/0").toString());
        assertEquals("2001:db8::1:0:0:1/128", Cidr6.parse("2001:db8:0:0:1:0:0:1/128").toString());
        assertEquals("1:0:2:3:4:5:6:7/128", Cidr6.parse("1:0:2:3:4:5:6:7/128").toString());
    }

    @Test
    void rejectsBadInput()
    {
        for (String bad : new String[] {null, "", "dc00::", "192.168.0.0/24", "::ffff:1.2.3.4/96", "2a11:::/56", "2a11::/129", "example.com/64", "::ffff:102:304/128"}) {
            assertThrows(IllegalArgumentException.class, () -> Cidr6.parse(bad), String.valueOf(bad));
        }
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Cidr6.parse("2001:db8:1b00:dc01::/56"));
        assertTrue(e.getMessage().contains("2001:db8:1b00:dc00::/56"));
    }

    @Test
    void knowsUsableSpace()
    {
        assertTrue(block.isRoutableSpace());
        assertTrue(Cidr6.parse("fd00:1::/48").isRoutableSpace());
        assertFalse(Cidr6.parse("fe80::/64").isRoutableSpace());
        assertFalse(Cidr6.parse("ff02::/16").isRoutableSpace());
    }

    @Test
    void singleAddressIsItsOwnHost()
    {
        assertEquals("2001:db8:1:10::d001", Cidr6.parse("2001:db8:1:10::d001/128").host());
        assertEquals("2001:db8:1:10::1", Cidr6.parse("2001:db8:1:10::/64").host());
        assertTrue(Cidr6.parse("2001:db8:1:10::/64").contains(Cidr6.parse("2001:db8:1:10::d001/128")));
        assertFalse(Cidr6.parse("2001:db8:1:10::d001/128").contains(Cidr6.parse("2001:db8:1:10::/64")));
    }
}
