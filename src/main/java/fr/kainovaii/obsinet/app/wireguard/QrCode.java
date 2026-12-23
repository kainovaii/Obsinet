package fr.kainovaii.obsinet.app.wireguard;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

/**
 * Renders text as an inline SVG QR code.
 */
public final class QrCode
{
    private QrCode() {}

    public static String svg(String text)
    {
        BitMatrix code;
        try {
            code = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0);
        } catch (WriterException e) {
            throw new IllegalStateException("Cannot draw the QR code.", e);
        }

        StringBuilder path = new StringBuilder();
        for (int y = 0; y < code.getHeight(); y++) {
            for (int x = 0; x < code.getWidth(); x++) {
                if (code.get(x, y)) path.append('M').append(x).append(' ').append(y).append("h1v1h-1z");
            }
        }
        String box = "0 0 " + code.getWidth() + " " + code.getHeight();
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"" + box + "\" shape-rendering=\"crispEdges\" role=\"img\" aria-label=\"QR code of the config\">"
                + "<rect width=\"100%\" height=\"100%\" fill=\"#fff\"/><path fill=\"#000\" d=\"" + path + "\"/></svg>";
    }
}
