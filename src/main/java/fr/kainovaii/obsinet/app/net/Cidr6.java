package fr.kainovaii.obsinet.app.net;

import java.math.BigInteger;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Immutable IPv6 prefix. Pure arithmetic, no database and no router.
 */
public final class Cidr6
{
    private static final int BITS = 128;

    private final BigInteger base;
    private final int length;

    private Cidr6(BigInteger base, int length)
    {
        this.base = base;
        this.length = length;
    }

    /**
     * Parses "2001:db8:1b00:dc00::/56".
     *
     * @throws IllegalArgumentException with a user-facing message on invalid input
     */
    public static Cidr6 parse(String text)
    {
        String t = text == null ? "" : text.trim();
        if (!t.matches("[0-9a-fA-F:]*:[0-9a-fA-F:]*/[0-9]{1,3}")) {
            throw new IllegalArgumentException("Invalid IPv6 prefix, expected something like 2001:db8::/56.");
        }
        int slash = t.indexOf('/');
        int length = Integer.parseInt(t.substring(slash + 1));
        if (length > BITS) {
            throw new IllegalArgumentException("Prefix length must be between 0 and 128.");
        }

        BigInteger address = toNumber(t.substring(0, slash));
        BigInteger base = address.shiftRight(BITS - length).shiftLeft(BITS - length);
        Cidr6 cidr = new Cidr6(base, length);
        if (!base.equals(address)) {
            throw new IllegalArgumentException("This address is inside a prefix, not its start. Did you mean " + cidr + "?");
        }
        return cidr;
    }

    /**
     * Prefix that contains the given interface address, e.g. "2001:db8::1/64" gives "2001:db8::/64".
     */
    public static Cidr6 containing(String text)
    {
        String t = text == null ? "" : text.trim();
        int slash = t.indexOf('/');
        if (!t.matches("[0-9a-fA-F:]*:[0-9a-fA-F:]*/[0-9]{1,3}") || Integer.parseInt(t.substring(slash + 1)) > BITS) {
            throw new IllegalArgumentException("Invalid IPv6 address: " + t);
        }
        int length = Integer.parseInt(t.substring(slash + 1));
        return new Cidr6(toNumber(t.substring(0, slash)).shiftRight(BITS - length).shiftLeft(BITS - length), length);
    }

    public int length() { return length; }

    public boolean isSingleAddress() { return length == BITS; }

    /**
     * First address a machine can use: the address itself, or the one after the start of a network.
     */
    public String host() { return address(isSingleAddress() ? 0 : 1); }

    /**
     * True when every address of the other prefix is in this one.
     */
    public boolean contains(Cidr6 other) { return length <= other.length && overlaps(other); }

    /**
     * Index of the child of the given length that holds the other prefix, or -1 when it is not inside a single one.
     */
    public long slotOf(Cidr6 other, int childLength)
    {
        if (other.length < childLength || childLength < length || !overlaps(other)) return -1;
        return other.base.subtract(base).shiftRight(BITS - childLength).longValueExact();
    }

    /**
     * Number of prefixes of the given length inside this one.
     */
    public long childCount(int childLength)
    {
        int bits = childLength - length;
        if (bits < 0 || bits > 62) {
            throw new IllegalArgumentException("Cannot split a /" + length + " into /" + childLength + ".");
        }
        return 1L << bits;
    }

    /**
     * The index-th prefix of the given length inside this one, starting at 0.
     */
    public Cidr6 child(long index, int childLength)
    {
        if (index < 0 || index >= childCount(childLength)) {
            throw new IllegalArgumentException("This slot is outside the block.");
        }
        return new Cidr6(base.add(BigInteger.valueOf(index).shiftLeft(BITS - childLength)), childLength);
    }

    public boolean overlaps(Cidr6 other)
    {
        int shift = BITS - Math.min(length, other.length);
        return base.shiftRight(shift).equals(other.base.shiftRight(shift));
    }

    /**
     * True for global unicast (2000::/3) and unique local (fc00::/7) space.
     */
    public boolean isRoutableSpace()
    {
        if (length < 3) return false;
        boolean global = base.shiftRight(125).intValue() == 1;
        boolean local = length >= 7 && base.shiftRight(121).intValue() == 0x7e;
        return global || local;
    }

    /**
     * Address at the given offset from the start of the prefix, e.g. 1 for the gateway.
     */
    public String address(long offset)
    {
        return format(base.add(BigInteger.valueOf(offset)));
    }

    @Override
    public String toString() { return format(base) + "/" + length; }

    @Override
    public boolean equals(Object o)
    {
        return o instanceof Cidr6 c && c.length == length && c.base.equals(base);
    }

    @Override
    public int hashCode() { return base.hashCode() * 31 + length; }

    private static BigInteger toNumber(String literal)
    {
        try {
            InetAddress a = InetAddress.getByName(literal);
            if (a instanceof Inet6Address) return new BigInteger(1, a.getAddress());
        } catch (UnknownHostException ignored) {
        }
        throw new IllegalArgumentException("Invalid IPv6 address: " + literal);
    }

    /**
     * RFC 5952 text form: lowercase, no leading zeros, longest run of zeros compressed.
     */
    private static String format(BigInteger value)
    {
        int[] groups = new int[8];
        for (int i = 0; i < 8; i++) {
            groups[i] = value.shiftRight(112 - 16 * i).intValue() & 0xffff;
        }

        int bestStart = -1;
        int bestLength = 1;
        for (int i = 0; i < 8; i++) {
            int j = i;
            while (j < 8 && groups[j] == 0) j++;
            if (j - i > bestLength) {
                bestStart = i;
                bestLength = j - i;
            }
            if (j > i) i = j;
        }

        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (i == bestStart) {
                out.append("::");
                i += bestLength - 1;
                continue;
            }
            if (out.length() > 0 && out.charAt(out.length() - 1) != ':') out.append(':');
            out.append(Integer.toHexString(groups[i]));
        }
        return out.toString();
    }
}
