package onestep.io;

import onestep.core.GameException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Small async-only HTTP client with manual redirects, timeouts and a response size cap. */
public final class Http {
    private static final int MAX_REDIRECTS = 5;
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final byte[] EMPTY = new byte[0];
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(TIMEOUT)
            .build();

    /** Global cap for a single response body; defaults to 64 MiB (and never above IoLimits). */
    public static volatile long maxResponseBytes = Math.min(IoLimits.maxDecodedBytes, 64L << 20);

    private Http() { }

    /** Status, case-insensitive header view and the bounded response body. */
    public record Response(int status, Map<String, List<String>> headers, byte[] body) {
        public String bodyAsString() { return bodyAsString(StandardCharsets.UTF_8); }

        public String bodyAsString(Charset charset) {
            return new String(body, charset == null ? StandardCharsets.UTF_8 : charset);
        }

        public String header(String name) {
            if (name == null) return null;
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) {
                    List<String> values = entry.getValue();
                    return values == null || values.isEmpty() ? null : values.get(0);
                }
            }
            return null;
        }
    }

    /** Alias namespace so callers can write {@code Http.Url.fetch(url)}. */
    public static final class Url {
        private Url() { }

        public static CompletableFuture<Response> fetch(String url) { return Http.fetch(url); }
    }

    public static CompletableFuture<Response> get(String url) { return request(url, "GET", null); }

    public static CompletableFuture<Response> post(String url, byte[] body) { return request(url, "POST", body); }

    /** Convenience alias for {@link #get(String)}. */
    public static CompletableFuture<Response> fetch(String url) { return get(url); }

    private static CompletableFuture<Response> request(String url, String method, byte[] body) {
        URI uri = parse(url);
        if (body != null && body.length > IoLimits.maxDecodedBytes) {
            throw new GameException(url + ": request body " + body.length + " bytes exceeds limit "
                    + IoLimits.maxDecodedBytes);
        }
        return CompletableFuture.supplyAsync(() -> execute(uri, method, body, url.trim()), IO.workerPool());
    }

    private static Response execute(URI initial, String method, byte[] body, String original) {
        URI uri = initial;
        int redirects = 0;
        while (true) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .timeout(TIMEOUT)
                    .header("User-Agent", "OneStep/1.0");
            if ("POST".equals(method)) {
                builder.POST(HttpRequest.BodyPublishers.ofByteArray(body == null ? EMPTY : body));
            } else {
                builder.GET();
            }
            HttpResponse<InputStream> response;
            try {
                response = CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException e) {
                throw new GameException(original + ": request failed: " + e.getMessage(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GameException(original + ": request interrupted", e);
            }

            try (InputStream in = response.body()) {
                long cap = responseCap(original);
                long declared = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
                if (declared > cap) {
                    throw new GameException(original + ": response size " + declared
                            + " exceeds limit " + cap);
                }
                byte[] bytes = readBody(in, original, cap);
                int status = response.statusCode();
                if (status >= 300 && status < 400 && status != 304) {
                    String location = response.headers().firstValue("Location").orElse(null);
                    if (location == null || location.isBlank()) {
                        throw new GameException(original + ": redirect " + status + " without Location header");
                    }
                    if (++redirects > MAX_REDIRECTS) {
                        throw new GameException(original + ": too many redirects (limit " + MAX_REDIRECTS + ")");
                    }
                    URI next;
                    try {
                        next = uri.resolve(location.trim());
                    } catch (IllegalArgumentException e) {
                        throw new GameException(original + ": invalid redirect URL " + location + ": "
                                + e.getMessage(), e);
                    }
                    uri = parse(next.toString());
                    continue;
                }
                Map<String, List<String>> headers = Map.copyOf(response.headers().map());
                return new Response(status, headers, bytes);
            } catch (IOException e) {
                throw new GameException(original + ": cannot read response: " + e.getMessage(), e);
            }
        }
    }

    private static byte[] readBody(InputStream in, String url, long cap) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8 * 1024);
        byte[] buffer = new byte[8 * 1024];
        int n;
        while ((n = in.read(buffer)) != -1) {
            if (n > 0) {
                if ((long) out.size() + n > cap) {
                    throw new GameException(url + ": response exceeds size limit " + cap);
                }
                out.write(buffer, 0, n);
            }
        }
        return out.toByteArray();
    }

    private static long responseCap(String url) {
        long cap = Math.min(maxResponseBytes, IoLimits.maxDecodedBytes);
        if (cap <= 0) throw new GameException(url + ": invalid response size limit " + cap);
        return cap;
    }

    private static URI parse(String url) {
        if (url == null || url.isBlank()) throw new GameException("Http: empty URL");
        String text = url.trim();
        URI uri;
        try {
            uri = new URI(text);
        } catch (URISyntaxException e) {
            throw new GameException(text + ": invalid URL: " + e.getMessage(), e);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new GameException(text + ": unsupported URL scheme " + scheme);
        }
        if (uri.getHost() == null) throw new GameException(text + ": URL has no host");
        return uri;
    }
}
