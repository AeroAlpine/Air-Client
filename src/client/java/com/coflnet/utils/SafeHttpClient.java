package com.coflnet.utils;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;

/**
 * A JDK {@link HttpClient} that heals itself. When the client's internal selector thread dies
 * (it does not come back; every later request fails with "selector manager closed"), the
 * client is thrown away and a new one is built, and the request is tried once more.
 * Before this, one dead client stopped the AH flipper and the bid macro for hours.
 */
public final class SafeHttpClient {
    private final String name;
    private final Duration connectTimeout;
    private volatile HttpClient client;

    public SafeHttpClient(String name, Duration connectTimeout) {
        this.name = name;
        this.connectTimeout = connectTimeout;
        this.client = build();
    }

    private HttpClient build() {
        return HttpClient.newBuilder().connectTimeout(connectTimeout).build();
    }

    public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException {
        HttpClient used = client;
        try {
            return used.send(request, handler);
        } catch (IOException | IllegalStateException e) {
            if (!isDead(e)) {
                throw e;
            }
            renew(used, e);
            return client.send(request, handler);
        }
    }

    public WebSocket.Builder newWebSocketBuilder() {
        return client.newWebSocketBuilder();
    }

    /** Call after a failed WebSocket connect: renews the client if it is the dead-selector case. */
    public void check(Throwable error) {
        HttpClient used = client;
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (isDead(t)) {
                renew(used, t);
                return;
            }
        }
    }

    private static boolean isDead(Throwable e) {
        String message = e.getMessage();
        if (message == null) {
            return false;
        }
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("selector manager closed") || lower.contains("selectormanager closed")
                || lower.contains("client") && (lower.contains("terminated") || lower.contains("shut down"));
    }

    private synchronized void renew(HttpClient dead, Throwable why) {
        if (client != dead) {
            return; // another thread already built a new one
        }
        client = build();
        System.out.println("[Http] " + name + ": client dead (" + why.getMessage() + ") - built a new one");
    }
}
