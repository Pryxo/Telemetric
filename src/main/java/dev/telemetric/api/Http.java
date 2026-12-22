package dev.telemetric.api;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * The HTTP client the plain web requests share (10 s connect timeout, follows normal redirects). The JVM's first client
 * takes over 100 ms to create (TLS set-up), so client init never waits for it: {@link #warmUp} creates it off-thread
 * and {@link #async} sends from there.
 */
public final class Http {

    private Http() {}

    private static final class Holder {
        static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    /** Creates the client on the calling thread if nothing has yet. During client init use {@link #async}. */
    public static HttpClient client() {
        return Holder.CLIENT;
    }

    /** Creates the client off-thread. */
    public static void warmUp() {
        CompletableFuture.runAsync(Http::client);
    }

    /** Builds and sends a request without the calling thread ever waiting for the client. */
    public static <T> CompletableFuture<HttpResponse<T>> async(Supplier<HttpRequest> request, HttpResponse.BodyHandler<T> body) {
        return CompletableFuture.supplyAsync(() -> client().sendAsync(request.get(), body)).thenCompose(f -> f);
    }
}
