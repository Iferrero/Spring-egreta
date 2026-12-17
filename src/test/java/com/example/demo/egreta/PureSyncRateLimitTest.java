package com.example.demo.egreta;

import com.example.demo.service.PureRequestGate;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PureSyncRateLimitTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HttpServer server;
    private final Map<String, AtomicInteger> pathHits = new ConcurrentHashMap<>();
    private final AtomicInteger budgetCalls = new AtomicInteger();
    private volatile boolean alwaysReturn429 = false;
    private volatile boolean injectTransient429 = true;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/ws/api/awards", exchange -> {
            try {
                String path = exchange.getRequestURI().getPath();
                String query = exchange.getRequestURI().getQuery();
                String key = path + (query != null ? "?" + query : "");
                int hit = pathHits.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();

                if (path.endsWith("/budgets")) {
                    budgetCalls.incrementAndGet();
                }

                if (alwaysReturn429 || (injectTransient429 && hit == 1)) {
                    exchange.getResponseHeaders().add("Retry-After", "0");
                    byte[] body = "{\"error\":\"too_many_requests\"}".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(429, body.length);
                    exchange.getResponseBody().write(body);
                    return;
                }

                Map<String, Object> payload;
                if (path.endsWith("/budgets")) {
                    payload = Map.of(
                            "count", 1,
                            "items", List.of(Map.of("pureId", 101, "budgets", List.of(Map.of("pureId", 555, "year", 2026))))
                    );
                } else if ("size=1".equals(query)) {
                    payload = Map.of("count", 300, "items", List.of(Map.of("uuid", "aw-0")));
                } else {
                    int size = query != null && query.contains("size=200") ? 200 : 100;
                    int offset = query != null && query.contains("offset=200") ? 200 : 0;
                    int count = offset == 0 ? Math.min(size, 200) : 100;
                    List<Map<String, Object>> items = new ArrayList<>();
                    for (int i = 0; i < count; i++) {
                        items.add(Map.of("uuid", "aw-" + (offset + i)));
                    }
                    payload = Map.of("count", 300, "items", items);
                }

                byte[] bytes = MAPPER.writeValueAsBytes(payload);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private String baseApiUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/ws/api";
    }

    @Test
    void awardsSyncDefaultsToPageSize200AndRecoversFrom429() {
        AwardsSyncService service = new AwardsSyncService();
        service.baseUrl = baseApiUrl();
        service.apiKey = "test-key";
        service.pureRequestGate = new PureRequestGate(2, 50.0, 3, 10, 50);

        assertEquals(200, service.getPageSize());
        assertEquals(4, service.getBudgetWorkers());

        int total = service.fetchTotalCount(null);
        assertEquals(300, total);

        List<Map<String, Object>> page0 = service.fetchPage(null, 0, service.getPageSize());
        List<Map<String, Object>> page1 = service.fetchPage(null, 200, service.getPageSize());

        assertEquals(200, page0.size());
        assertEquals(100, page1.size());
    }

    @Test
    void recoverRangeWithSubdivisionDoesNotSplitWhenRateLimited() {
        alwaysReturn429 = true;
        injectTransient429 = false;

        AwardsSyncService service = new AwardsSyncService();
        service.baseUrl = baseApiUrl();
        service.apiKey = "test-key";
        service.syncProgressRegistry = new SyncProgressRegistry();
        service.pureRequestGate = new PureRequestGate(2, 50.0, 2, 5, 10);

        List<Integer> unrecoverable = new ArrayList<>();
        int recovered = service.recoverRangeWithSubdivision(null, 0, 200, 10, "Awards_tmp", unrecoverable);

        assertEquals(0, recovered);
        assertEquals(List.of(0), unrecoverable);
        // Exactly 2 attempts for offset=0&size=200 from PureRequestGate, zero split calls for size=100/50/etc.
        assertEquals(1, pathHits.size(), "Should not subdivide on 429; paths hit: " + pathHits.keySet());
        assertEquals(2, pathHits.get("/ws/api/awards?size=200&offset=0").get());
    }

    @Test
    void budgetedSyncReusesCachedBudgetsForUnchangedItemsAndRetries429ForChangedItems() {
        class TestBudgetedSync extends AbstractBudgetedEgretaSyncService {
            @Override protected String getEndpoint() { return "awards"; }
            @Override protected String getCollectionName() { return "Awards"; }

            @Override
            protected Map<String, CachedBudgetEntry> loadCachedBudgets(List<String> uuids) {
                return Map.of(
                        "uuid-unchanged-with-budget",
                        new CachedBudgetEntry("2026-10-01T00:00:00Z", List.of(Map.of("pureId", 10))),
                        "uuid-unchanged-empty",
                        new CachedBudgetEntry("2026-10-02T00:00:00Z", null)
                );
            }
        }

        TestBudgetedSync service = new TestBudgetedSync();
        service.baseUrl = baseApiUrl();
        service.apiKey = "test-key";
        service.pureRequestGate = new PureRequestGate(2, 50.0, 3, 10, 50);

        List<Map<String, Object>> batch = List.of(
                new HashMap<>(Map.of("uuid", "uuid-unchanged-with-budget", "modifiedDate", "2026-10-01T00:00:00Z")),
                new HashMap<>(Map.of("uuid", "uuid-unchanged-empty", "modifiedDate", "2026-10-02T00:00:00Z")),
                new HashMap<>(Map.of("uuid", "uuid-changed", "modifiedDate", "2026-12-01T00:00:00Z"))
        );

        List<Map<String, Object>> result = service.normalizeBatch(batch);

        assertEquals(3, result.size());
        // Unchanged items reused from cache without hitting Pure
        assertEquals(List.of(Map.of("pureId", 10)), result.get(0).get("budgets"));
        assertNull(result.get(1).get("budgets"));
        // Changed item hit Pure (1st call 429, 2nd call 200 -> budgetCalls == 2)
        assertTrue(result.get(2).containsKey("budgets"));
        assertEquals(2, budgetCalls.get());
    }
}
