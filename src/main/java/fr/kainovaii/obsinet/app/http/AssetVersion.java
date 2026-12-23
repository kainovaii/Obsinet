package fr.kainovaii.obsinet.app.http;

import java.io.IOException;
import java.io.InputStream;
import java.util.zip.CRC32;

/**
 * Short mark of the stylesheets, added to their address. It changes with their content,
 * so a browser or a proxy never mixes the files of two versions.
 */
public final class AssetVersion
{
    private static final String[] FILES = {"/assets/style.css", "/assets/chart.css", "/assets/tailwind.css"};
    private static final String VALUE = compute();

    private AssetVersion() {}

    public static String get() { return VALUE; }

    private static String compute()
    {
        CRC32 crc = new CRC32();
        for (String file : FILES) {
            try (InputStream in = AssetVersion.class.getResourceAsStream(file)) {
                if (in != null) crc.update(in.readAllBytes());
            } catch (IOException e) {
                return String.valueOf(System.currentTimeMillis());
            }
        }
        return Long.toHexString(crc.getValue());
    }
}
