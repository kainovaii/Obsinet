package fr.kainovaii.obsinet.app.wireguard;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Base64;

/**
 * WireGuard key pair, in the base64 form WireGuard uses.
 */
public record KeyPair25519(String privateKey, String publicKey)
{
    private static final int KEY_BYTES = 32;

    public static KeyPair25519 generate()
    {
        try {
            KeyPair pair = KeyPairGenerator.getInstance("X25519").generateKeyPair();
            return new KeyPair25519(raw(pair.getPrivate().getEncoded()), raw(pair.getPublic().getEncoded()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("X25519 is not available in this Java runtime.", e);
        }
    }

    /**
     * True for the canonical base64 form of 32 bytes that are not all zero.
     */
    public static boolean isPublicKey(String text)
    {
        if (text == null || !text.matches("[A-Za-z0-9+/]{43}=")) return false;
        byte[] bytes = Base64.getDecoder().decode(text);
        return !Arrays.equals(bytes, new byte[KEY_BYTES]) && Base64.getEncoder().encodeToString(bytes).equals(text);
    }

    /**
     * Both standard encodings end with the 32 raw key bytes.
     */
    private static String raw(byte[] encoded)
    {
        return Base64.getEncoder().encodeToString(Arrays.copyOfRange(encoded, encoded.length - KEY_BYTES, encoded.length));
    }

    @Override
    public String toString() { return "KeyPair25519[" + publicKey + "]"; }
}
