package fr.kainovaii.obsinet.app.router;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Client for the RouterOS 7 REST API.
 */
public class RouterClient
{
    private static final Duration TIMEOUT = Duration.ofSeconds(4);

    private final String baseUrl;
    private final String authorization;
    private final HttpClient http;

    /**
     * @param url    router address, https only since the password travels with every request
     * @param caFile PEM certificate to trust, or blank to use the system ones
     */
    public RouterClient(String url, String user, String password, String caFile)
    {
        if (!url.startsWith("https://")) {
            throw new RouterException("ROUTER_URL must start with https://");
        }
        this.baseUrl = url.replaceAll("/+$", "") + "/rest";
        this.authorization = "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));

        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(TIMEOUT).version(HttpClient.Version.HTTP_1_1);
        if (!caFile.isBlank()) builder.sslContext(trustOnly(Path.of(caFile)));
        this.http = builder.build();
    }

    /**
     * Reads a menu such as "/ipv6/route". Single objects are returned as a one-item list.
     */
    public List<Map<String, String>> get(String path)
    {
        JsonElement json = parse(path, call("GET", path, null));
        List<Map<String, String>> rows = new ArrayList<>();
        try {
            if (json.isJsonArray()) {
                for (JsonElement row : json.getAsJsonArray()) rows.add(toMap(row.getAsJsonObject()));
            } else {
                rows.add(toMap(json.getAsJsonObject()));
            }
        } catch (IllegalStateException e) {
            throw unexpected(path);
        }
        return rows;
    }

    /**
     * Adds an object and returns its id.
     */
    public String add(String path, Map<String, String> values)
    {
        JsonElement json = parse(path, call("PUT", path, values));
        if (!json.isJsonObject() || !json.getAsJsonObject().has(".id")) throw unexpected(path);
        return json.getAsJsonObject().get(".id").getAsString();
    }

    public void update(String path, String id, Map<String, String> values)
    {
        call("PATCH", path + "/" + id, values);
    }

    public void remove(String path, String id)
    {
        call("DELETE", path + "/" + id, null);
    }

    private String call(String method, String path, Map<String, String> values)
    {
        HttpResponse<String> response = send(method, path, values);
        int status = response.statusCode();
        if (status == 401) {
            throw new RouterException("Login refused by the router. Check ROUTER_USER, ROUTER_PASSWORD and the user's allowed address.");
        }
        if (status < 200 || status > 299) {
            throw new RouterException("The router refused " + method + " " + path + " (" + status + ")" + detail(response.body()));
        }
        return response.body();
    }

    private HttpResponse<String> send(String method, String path, Map<String, String> values)
    {
        try {
            HttpRequest.BodyPublisher body = values == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(new Gson().toJson(values));
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(TIMEOUT)
                    .header("Authorization", authorization)
                    .header("Content-Type", "application/json")
                    .method(method, body)
                    .build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (SSLException e) {
            throw new RouterException("The router certificate is not trusted. Check ROUTER_CA, and that the certificate contains the address used in ROUTER_URL.");
        } catch (IOException e) {
            throw new RouterException("Router unreachable. Check ROUTER_URL and that www-ssl allows this machine.");
        } catch (IllegalArgumentException e) {
            throw new RouterException("ROUTER_URL is not a valid address.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RouterException("Interrupted while talking to the router.");
        }
    }

    private static JsonElement parse(String path, String body)
    {
        try { return JsonParser.parseString(body); }
        catch (JsonParseException e) { throw unexpected(path); }
    }

    private static RouterException unexpected(String path)
    {
        return new RouterException("Unexpected answer for " + path + ". Is this a RouterOS 7 REST API?");
    }

    private static String detail(String body)
    {
        try {
            JsonObject error = JsonParser.parseString(body).getAsJsonObject();
            return error.has("detail") ? ": " + error.get("detail").getAsString() : ".";
        } catch (RuntimeException e) {
            return ".";
        }
    }

    private static Map<String, String> toMap(JsonObject object)
    {
        Map<String, String> row = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : object.entrySet()) {
            row.put(e.getKey(), e.getValue().isJsonPrimitive() ? e.getValue().getAsString() : e.getValue().toString());
        }
        return row;
    }

    private static SSLContext trustOnly(Path pem)
    {
        try (InputStream in = Files.newInputStream(pem)) {
            Certificate ca = CertificateFactory.getInstance("X.509").generateCertificate(in);
            KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null, null);
            store.setCertificateEntry("router", ca);
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(store);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trust.getTrustManagers(), null);
            return context;
        } catch (IOException | GeneralSecurityException e) {
            throw new RouterException("Cannot read the certificate file set in ROUTER_CA.");
        }
    }
}
