package com.example.demo.service;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiRequestGateTest {

    private HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger maxInFlight = new AtomicInteger();
    private volatile IntSupplier statusForCall = () -> 200;
    private volatile long serverDelayMs = 0;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/v1/chat/completions", exchange -> {
            int now = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(now, Math::max);
            try {
                calls.incrementAndGet();
                if (serverDelayMs > 0) Thread.sleep(serverDelayMs);
                int status = statusForCall.getAsInt();
                byte[] body = (status == 200 ? "{\"ok\":true}" : "{\"error\":\"busy\"}").getBytes(StandardCharsets.UTF_8);
                if (status == 429) exchange.getResponseHeaders().add("Retry-After", "0");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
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
        AiRequestGate.takeUnavailableFlag();
    }

    private HttpRequest request() {
        return HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions"))
            .timeout(Duration.ofSeconds(5))
            .POST(HttpRequest.BodyPublishers.ofString("{}"))
            .build();
    }

    /** Small backoff so the tests stay fast. */
    private AiRequestGate gate(int maxConcurrency, int maxAttempts) {
        return new AiRequestGate(maxConcurrency, maxAttempts, 10, 50, 10_000);
    }

    @Test
    void retriesRateLimitedCallsUntilTheServerAnswers() throws Exception {
        AtomicInteger n = new AtomicInteger();
        statusForCall = () -> n.incrementAndGet() <= 2 ? 429 : 200;

        HttpResponse<String> resp = gate(2, 4).send(client, request());

        assertEquals(200, resp.statusCode());
        assertEquals("{\"ok\":true}", resp.body());
        assertEquals(3, calls.get());
    }

    @Test
    void reportsUnavailableWhenTheServerKeepsRateLimiting() {
        statusForCall = () -> 429;

        AiRequestGate.AiUnavailableException ex = assertThrows(AiRequestGate.AiUnavailableException.class,
            () -> gate(2, 3).send(client, request()));

        assertEquals(429, ex.status());
        assertEquals(3, calls.get());
    }

    @Test
    void nonRetryableErrorsAreReturnedNotReportedAsUnavailable() throws Exception {
        statusForCall = () -> 400;

        HttpResponse<String> resp = gate(2, 4).send(client, request());

        assertEquals(400, resp.statusCode());
        assertEquals(1, calls.get());
    }

    @Test
    void neverSendsMoreConcurrentCallsThanAllowed() throws Exception {
        serverDelayMs = 150;
        AiRequestGate gate = gate(2, 1);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) futures.add(pool.submit(() -> gate.send(client, request())));
            for (Future<HttpResponse<String>> f : futures) assertEquals(200, f.get().statusCode());
        } finally {
            pool.shutdownNow();
        }
        assertEquals(8, calls.get());
        assertTrue(maxInFlight.get() <= 2, "max in flight was " + maxInFlight.get());
    }

    @Test
    void unavailableFlagIsPerThreadAndClearedWhenTaken() {
        assertFalse(AiRequestGate.wasUnavailableOnCurrentThread());
        AiRequestGate.markUnavailableOnCurrentThread();
        assertTrue(AiRequestGate.wasUnavailableOnCurrentThread());
        assertTrue(AiRequestGate.takeUnavailableFlag());
        assertFalse(AiRequestGate.wasUnavailableOnCurrentThread());
    }

    /** Stopping an auto-apply job interrupts its workers: a call waiting for the agent's answer must end at once. */
    @Test
    void interruptingACallInFlightEndsItAtOnce() throws Exception {
        serverDelayMs = 4000;
        AiRequestGate gate = gate(1, 1);
        Thread worker = Thread.currentThread();
        ExecutorService ex = Executors.newSingleThreadExecutor();
        try {
            ex.submit(() -> { Thread.sleep(300); worker.interrupt(); return null; });
            long start = System.nanoTime();
            assertThrows(InterruptedException.class, () -> gate.send(client, request()));
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertTrue(ms < 2000, "took " + ms + " ms");
        } finally {
            Thread.interrupted();
            ex.shutdownNow();
        }
    }

    /** ...and so must a call still waiting for a free slot. */
    @Test
    void interruptingACallWaitingForASlotEndsItAtOnce() throws Exception {
        serverDelayMs = 3000;
        AiRequestGate gate = gate(1, 1);
        ExecutorService ex = Executors.newFixedThreadPool(2);
        try {
            ex.submit(() -> gate.send(client, request())); // holds the only slot
            Thread.sleep(200);
            AtomicInteger elapsed = new AtomicInteger(-1);
            Future<?> waiting = ex.submit(() -> {
                long start = System.nanoTime();
                try {
                    gate.send(client, request());
                } catch (InterruptedException e) {
                    elapsed.set((int) ((System.nanoTime() - start) / 1_000_000));
                }
                return null;
            });
            Thread.sleep(300);
            waiting.cancel(true); // interrupts the waiting thread
            Thread.sleep(300);
            assertTrue(elapsed.get() >= 0 && elapsed.get() < 1500, "elapsed " + elapsed.get() + " ms");
        } finally {
            ex.shutdownNow();
        }
    }
}
