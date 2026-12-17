package com.example.demo.service;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PureRequestGateTest {

    private record MockReply(int status, Map<String, String> headers, String body) {
        static MockReply json(int status, String body) {
            return new MockReply(status, Map.of("Content-Type", "application/json"), body);
        }
    }

    private HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger maxInFlight = new AtomicInteger();
    private final List<Long> requestTimestampsNanos = new CopyOnWriteArrayList<>();
    private final List<String> receivedBodies = new CopyOnWriteArrayList<>();
    private volatile Function<Integer, MockReply> responder = idx -> MockReply.json(200, "{\"ok\":true}");
    private volatile long serverDelayMs = 0L;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/ws/api/test", exchange -> {
            int nowInFlight = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(nowInFlight, Math::max);
            try {
                requestTimestampsNanos.add(System.nanoTime());
                int callIdx = calls.incrementAndGet();
                byte[] reqBytes = exchange.getRequestBody().readAllBytes();
                receivedBodies.add(new String(reqBytes, StandardCharsets.UTF_8));
                if (serverDelayMs > 0) {
                    Thread.sleep(serverDelayMs);
                }
                MockReply reply = responder.apply(callIdx);
                reply.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
                byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(reply.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                inFlight.decrementAndGet();
                exchange.close();
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private String endpointUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/ws/api/test";
    }

    private HttpRequest getRequest() {
        return HttpRequest.newBuilder()
                .uri(URI.create(endpointUrl()))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
    }

    @Test
    void parsesNumericAndHttpDateRetryAfterHeaders() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-17T10:00:00Z"), ZoneOffset.UTC);

        assertEquals(2000L, PureRequestGate.parseRetryAfterMs("2", 120_000L, fixedClock).orElseThrow());
        assertEquals(1500L, PureRequestGate.parseRetryAfterMs("1.5", 120_000L, fixedClock).orElseThrow());
        assertEquals(120_000L, PureRequestGate.parseRetryAfterMs("999", 120_000L, fixedClock).orElseThrow());
        assertEquals(5000L, PureRequestGate.parseRetryAfterMs("Thu, 17 Dec 2026 10:00:05 GMT", 120_000L, fixedClock).orElseThrow());
        assertTrue(PureRequestGate.parseRetryAfterMs("not-a-date", 120_000L, fixedClock).isEmpty());
        assertTrue(PureRequestGate.parseRetryAfterMs(" ", 120_000L, fixedClock).isEmpty());
    }

    @Test
    void retries429WithNumericRetryAfterHeader() throws Exception {
        responder = idx -> idx == 1
                ? new MockReply(429, Map.of("Retry-After", "1"), "{\"error\":\"rate_limited\"}")
                : MockReply.json(200, "{\"ok\":true}");

        PureRequestGate gate = new PureRequestGate(2, 50.0, 3, 10, 50);
        long startNanos = System.nanoTime();
        HttpResponse<String> resp = gate.send(client, getRequest());
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

        assertEquals(200, resp.statusCode());
        assertEquals(2, calls.get());
        assertTrue(elapsedMs >= 900L, "Expected >= 900 ms honoring Retry-After: 1, got " + elapsedMs);
    }

    @Test
    void retries429WithHttpDateRetryAfterHeader() throws Exception {
        responder = idx -> {
            if (idx == 1) {
                String httpDate = DateTimeFormatter.RFC_1123_DATE_TIME
                        .format(ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(2));
                return new MockReply(429, Map.of("Retry-After", httpDate), "{\"error\":\"rate_limited\"}");
            }
            return MockReply.json(200, "{\"ok\":true}");
        };

        PureRequestGate gate = new PureRequestGate(2, 50.0, 3, 10, 50);
        long startNanos = System.nanoTime();
        HttpResponse<String> resp = gate.send(client, getRequest());
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

        assertEquals(200, resp.statusCode());
        assertEquals(2, calls.get());
        assertTrue(elapsedMs >= 900L, "Expected >= 900 ms honoring HTTP-date Retry-After, got " + elapsedMs);
    }

    @Test
    void retries429WithoutRetryAfterUsingExponentialBackoffWithJitter() throws Exception {
        responder = idx -> idx <= 2
                ? MockReply.json(429, "{\"error\":\"rate_limited\"}")
                : MockReply.json(200, "{\"ok\":true}");

        PureRequestGate gate = new PureRequestGate(2, 50.0, 4, 80, 500);
        long startNanos = System.nanoTime();
        HttpResponse<String> resp = gate.send(client, getRequest());
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

        assertEquals(200, resp.statusCode());
        assertEquals(3, calls.get());
        // Attempt 1 -> >=80ms, Attempt 2 -> >=160ms => >=240ms total
        assertTrue(elapsedMs >= 200L, "Expected exponential backoff >= 200 ms, got " + elapsedMs);
    }

    @Test
    void globalPauseHaltsConcurrentCallersOn429() throws Exception {
        // First response returns 429 with Retry-After: 1; all subsequent calls return 200.
        responder = idx -> idx == 1
                ? new MockReply(429, Map.of("Retry-After", "1"), "{\"error\":\"rate_limited\"}")
                : MockReply.json(200, "{\"ok\":true}");

        PureRequestGate gate = new PureRequestGate(4, 20.0, 4, 10, 50);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        long t0 = System.nanoTime();
        try {
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            // Trigger first 429, then fire 3 concurrent calls right after
            futures.add(pool.submit(() -> gate.send(client, getRequest())));
            Thread.sleep(60);
            for (int i = 0; i < 3; i++) {
                futures.add(pool.submit(() -> gate.send(client, getRequest())));
            }
            for (Future<HttpResponse<String>> f : futures) {
                assertEquals(200, f.get().statusCode());
            }
        } finally {
            pool.shutdownNow();
        }
        long totalMs = (System.nanoTime() - t0) / 1_000_000L;
        assertTrue(totalMs >= 950L, "Expected all callers to honor global 1s pause, got " + totalMs + " ms");
    }

    @Test
    void enforcesMaxConcurrencyCap() throws Exception {
        serverDelayMs = 80L;
        PureRequestGate gate = new PureRequestGate(3, 100.0, 2, 10, 50);
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                futures.add(pool.submit(() -> gate.send(client, getRequest())));
            }
            for (Future<HttpResponse<String>> f : futures) {
                assertEquals(200, f.get().statusCode());
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(12, calls.get());
        assertTrue(maxInFlight.get() <= 3, "Expected max in flight <= 3, was " + maxInFlight.get());
    }

    @Test
    void enforcesRequestsPerSecondPacing() throws Exception {
        PureRequestGate gate = new PureRequestGate(4, 10.0, 2, 10, 50);
        long startNanos = System.nanoTime();
        for (int i = 0; i < 6; i++) {
            HttpResponse<String> resp = gate.send(client, getRequest());
            assertEquals(200, resp.statusCode());
        }
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        // 6 requests at 10 req/s => at least 5 * 100ms = 500ms spacing
        assertTrue(elapsedMs >= 450L, "Expected >= 450 ms for 6 reqs at 10 req/s, got " + elapsedMs);
    }

    @Test
    void doesNotRetryNonRetryable4xxErrors() throws Exception {
        for (int status : List.of(400, 401, 403, 404)) {
            calls.set(0);
            responder = idx -> MockReply.json(status, "{\"error\":\"client_error\"}");
            PureRequestGate gate = new PureRequestGate(2, 50.0, 4, 10, 50);
            HttpResponse<String> resp = gate.send(client, getRequest());
            assertEquals(status, resp.statusCode());
            assertEquals(1, calls.get(), "Expected 1 attempt for non-retryable HTTP " + status);
        }
    }

    @Test
    void retriesCloudflare403Challenge() throws Exception {
        responder = idx -> idx == 1
                ? new MockReply(403, Map.of("cf-mitigated", "challenge"), "Just a moment...")
                : MockReply.json(200, "{\"ok\":true}");

        PureRequestGate gate = new PureRequestGate(2, 50.0, 3, 20, 50);
        HttpResponse<String> resp = gate.send(client, getRequest());

        assertEquals(200, resp.statusCode());
        assertEquals(2, calls.get());
    }

    @Test
    void restTemplateHonors429AndRetryAfterAndReplaysBody() {
        responder = idx -> idx == 1
                ? new MockReply(429, Map.of("Retry-After", "0", "Content-Type", "application/json"), "{\"error\":\"busy\"}")
                : MockReply.json(200, "{\"updated\":true}");

        PureRequestGate gate = new PureRequestGate(2, 50.0, 3, 10, 50);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("api-key", "test-key");
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(Map.of("title", "Example"), headers);

        ResponseEntity<Map> resp = gate.restTemplate().exchange(endpointUrl(), HttpMethod.PUT, entity, Map.class);

        assertEquals(200, resp.getStatusCode().value());
        assertEquals(Boolean.TRUE, resp.getBody().get("updated"));
        assertEquals(2, calls.get());
        assertEquals("{\"title\":\"Example\"}", receivedBodies.get(0));
        assertEquals("{\"title\":\"Example\"}", receivedBodies.get(1));
    }
}
