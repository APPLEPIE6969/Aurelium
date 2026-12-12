package com.aureleconomy.web;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.webstore.PurchaseQueue;
import com.aureleconomy.webstore.WebSnapshotCache;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Cross-origin access to the dashboard API (L8).
 *
 * <p>{@code web.local.cors-allowed-origins} shipped in the config and was read
 * nowhere, so an owner who listed an origin was still refused by the browser:
 * the preflight answered without an {@code Access-Control-Allow-Origin}
 * header. The list is now the allowlist it says it is.
 */
class DashboardCorsTest {

    private DashboardApiHandler handler;
    private WebSessionManager sessions;

    @BeforeEach
    void setUp() {
        AurelEconomy plugin = mock(AurelEconomy.class);
        YamlConfiguration config = new YamlConfiguration();
        config.set("web.local.cors-allowed-origins",
                List.of("https://dash.example", "http://localhost:5173"));
        when(plugin.getConfig()).thenReturn(config);

        sessions = mock(WebSessionManager.class);
        when(sessions.validate("t")).thenReturn(UUID.randomUUID());
        WebSnapshotCache cache = mock(WebSnapshotCache.class);
        when(cache.categoriesJson()).thenReturn("[]");
        handler = new DashboardApiHandler(plugin, sessions, cache,
                mock(PurchaseQueue.class), "test");
    }

    @Test
    @DisplayName("an allowed origin is answered with the header the browser needs")
    void allowedOriginIsAnswered() throws Exception {
        HttpExchange exchange = exchange("GET", "/api/test/categories", "t",
                "https://dash.example");

        handler.handle(exchange);

        assertEquals("https://dash.example",
                exchange.getResponseHeaders().getFirst("Access-Control-Allow-Origin"),
                "the browser needs this header to let the calling page read the response");
        assertEquals("Origin", exchange.getResponseHeaders().getFirst("Vary"),
                "the answer depends on the origin, so a cache must not reuse it");
    }

    @Test
    @DisplayName("an origin that is not on the list is not answered")
    void unknownOriginIsRefused() throws Exception {
        HttpExchange exchange = exchange("GET", "/api/test/categories", "t",
                "https://evil.example");

        handler.handle(exchange);

        assertNull(exchange.getResponseHeaders().getFirst("Access-Control-Allow-Origin"),
                "an origin the owner did not list must not be able to read the API");
    }

    @Test
    @DisplayName("the preflight carries the header too, or the request never starts")
    void preflightCarriesTheHeader() throws Exception {
        HttpExchange exchange = exchange("OPTIONS", "/api/test/categories", null,
                "https://dash.example");

        handler.handle(exchange);

        assertEquals("https://dash.example",
                exchange.getResponseHeaders().getFirst("Access-Control-Allow-Origin"),
                "the browser checks the preflight first and gives up if it has no header");
    }

    @Test
    @DisplayName("a request without an origin gets no cross-origin header")
    void sameOriginRequestGetsNoHeader() throws Exception {
        HttpExchange exchange = exchange("GET", "/api/test/categories", "t", null);

        handler.handle(exchange);

        assertNull(exchange.getResponseHeaders().getFirst("Access-Control-Allow-Origin"),
                "a same-origin request does not need a cross-origin header");
    }

    private static HttpExchange exchange(String method, String uri, String bearerToken, String origin) {
        HttpExchange exchange = mock(HttpExchange.class);
        Headers requestHeaders = new Headers();
        if (bearerToken != null) {
            requestHeaders.set("Authorization", "Bearer " + bearerToken);
        }
        if (origin != null) {
            requestHeaders.set("Origin", origin);
        }
        Headers responseHeaders = new Headers();
        when(exchange.getRequestHeaders()).thenReturn(requestHeaders);
        when(exchange.getResponseHeaders()).thenReturn(responseHeaders);
        when(exchange.getRequestURI()).thenReturn(URI.create(uri));
        when(exchange.getRequestMethod()).thenReturn(method);
        when(exchange.getRequestBody()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(exchange.getResponseBody()).thenReturn(new ByteArrayOutputStream());
        return exchange;
    }
}
