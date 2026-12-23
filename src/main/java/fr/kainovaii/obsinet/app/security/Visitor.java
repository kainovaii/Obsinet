package fr.kainovaii.obsinet.app.security;

import spark.Request;

/**
 * Real address of a visitor when the app sits behind Cloudflare and a reverse proxy.
 */
public final class Visitor
{
    private Visitor() {}

    /**
     * True when the request came through the reverse proxy, which always adds these headers.
     */
    public static boolean isProxied(Request request)
    {
        return request.headers("X-Forwarded-For") != null || request.headers("X-Real-IP") != null;
    }

    /**
     * Address of the visitor: Cloudflare's header, else the address the proxy saw, else the connection itself.
     * Returns "unknown" when the header is not an address.
     */
    public static String address(Request request)
    {
        String cloudflare = request.headers("CF-Connecting-IP");
        String forwarded = request.headers("X-Forwarded-For");
        String address = !isProxied(request) ? request.ip()
                : cloudflare != null ? cloudflare
                : forwarded != null ? forwarded.substring(forwarded.lastIndexOf(',') + 1)
                : request.headers("X-Real-IP");
        String clean = address == null ? "" : address.replaceAll("[\\[\\]]", "").trim();
        return clean.matches("[0-9a-fA-F:.]{2,45}") ? clean : "unknown";
    }
}
