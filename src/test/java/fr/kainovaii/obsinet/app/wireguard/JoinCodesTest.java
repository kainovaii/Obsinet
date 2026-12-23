package fr.kainovaii.obsinet.app.wireguard;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JoinCodesTest
{
    @Test
    void codeWorksOnce()
    {
        String code = JoinCodes.create(1, 101);
        assertEquals(101, JoinCodes.take(code).prefixId());
        assertNull(JoinCodes.take(code));
    }

    @Test
    void newCodeReplacesThePendingOne()
    {
        String first = JoinCodes.create(1, 102);
        String second = JoinCodes.create(1, 102);
        assertNull(JoinCodes.take(first));
        assertEquals(second, JoinCodes.pending(1, 102));
        assertNull(JoinCodes.pending(2, 102));
    }

    @Test
    void publicKeysAreChecked()
    {
        assertTrue(KeyPair25519.isPublicKey(KeyPair25519.generate().publicKey()));
        assertFalse(KeyPair25519.isPublicKey(null));
        assertFalse(KeyPair25519.isPublicKey("A".repeat(43) + "="));
        assertFalse(KeyPair25519.isPublicKey("x\nPostUp = id"));
    }
}
