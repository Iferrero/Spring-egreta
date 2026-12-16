package com.example.demo.curation;

import com.example.demo.curation.adapter.LocalAiMetadataProviderAdapter;
import com.example.demo.curation.model.MetadataInferenceResult;
import com.example.demo.curation.model.ProviderQueryContext;
import com.example.demo.service.SearxngSearchService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Web search (SearXNG) is only used when the model alone is unsure or fails. */
class LocalAiWebFallbackTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String UNSURE = "{\"country\":\"\",\"type\":\"\",\"funding\":\"\",\"confidence\":0.2,\"reason\":\"unknown\"}";
    private static final String SURE = "{\"country\":\"ES\",\"type\":\"Universitat\",\"funding\":\"Publica\",\"confidence\":0.9,\"reason\":\"Found on web\"}";

    private HttpServer model;
    private HttpServer search;
    private final AtomicInteger modelCalls = new AtomicInteger();
    private final AtomicInteger searchCalls = new AtomicInteger();
    private volatile String lastUserPrompt = "";
    private volatile String firstAnswer = UNSURE;
    private volatile int searchStatus = 200;
    private LocalAiMetadataProviderAdapter adapter;

    @BeforeEach
    void setUp() throws Exception {
        model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        model.createContext("/v1/chat/completions", ex -> {
            JsonNode req = JSON.readTree(ex.getRequestBody());
            lastUserPrompt = req.path("messages").path(1).path("content").asText();
            boolean withWeb = lastUserPrompt.contains("Web search results");
            modelCalls.incrementAndGet();
            String content = withWeb ? SURE : firstAnswer;
            respond(ex, 200, JSON.writeValueAsString(Map.of("choices",
                    List.of(Map.of("message", Map.of("role", "assistant", "content", content))))));
        });
        model.start();

        search = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        search.createContext("/search", ex -> {
            searchCalls.incrementAndGet();
            assertTrue(ex.getRequestURI().getQuery().contains("format=json"));
            respond(ex, searchStatus, "{\"results\":[{\"title\":\"UAB\",\"content\":\"Public university in Bellaterra, Spain\",\"url\":\"https://www.uab.cat/\"}]}");
        });
        search.start();

        adapter = new LocalAiMetadataProviderAdapter(JSON);
        ReflectionTestUtils.setField(adapter, "aiCountrySuggestEnabled", true);
        ReflectionTestUtils.setField(adapter, "aiCountrySuggestUrl",
                "http://127.0.0.1:" + model.getAddress().getPort() + "/v1/chat/completions");
        ReflectionTestUtils.setField(adapter, "aiCountrySuggestTimeoutMs", 5000);
        SearxngSearchService svc = new SearxngSearchService(JSON);
        ReflectionTestUtils.setField(svc, "url", "http://127.0.0.1:" + search.getAddress().getPort());
        ReflectionTestUtils.setField(adapter, "searxng", svc);
    }

    @AfterEach
    void tearDown() {
        model.stop(0);
        search.stop(0);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange ex, int status, String body) throws java.io.IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private Optional<MetadataInferenceResult> run() {
        return adapter.inferMetadata("Universitat Autonoma de Barcelona",
                new ProviderQueryContext(null, null, null, List.of(), List.of()));
    }

    @Test
    void searchesTheWebWhenTheModelIsUnsureAndAsksAgainWithTheResults() {
        Optional<MetadataInferenceResult> res = run();

        assertEquals(1, searchCalls.get());
        assertEquals(2, modelCalls.get());
        assertTrue(lastUserPrompt.contains("Public university in Bellaterra"));
        assertEquals("Spain", res.orElseThrow().country().countryLabel());
        assertTrue(res.get().country().reason().startsWith("local-ai:web"), res.get().country().reason());
    }

    @Test
    void doesNotSearchWhenTheModelIsSure() {
        // The first (web-less) call is already confident.
        firstAnswer = "{\"country\":\"ES\",\"type\":\"Universitat\",\"funding\":\"Publica\",\"confidence\":0.9,\"reason\":\"known\"}";

        Optional<MetadataInferenceResult> res = run();

        assertEquals(0, searchCalls.get());
        assertEquals(1, modelCalls.get());
        assertEquals("Spain", res.orElseThrow().country().countryLabel());
    }

    @Test
    void keepsTheModelAnswerWhenTheSearchFails() {
        searchStatus = 500;
        firstAnswer = "{\"country\":\"FR\",\"type\":\"\",\"funding\":\"\",\"confidence\":0.2,\"reason\":\"guess\"}";

        Optional<MetadataInferenceResult> res = run();

        assertEquals(1, searchCalls.get());
        assertEquals(1, modelCalls.get());
        assertTrue(res.isPresent());
        assertEquals(0.2, res.get().country().confidence(), 0.0001);
        assertFalse(res.get().country().reason().contains("web"));
    }

    @Test
    void behavesAsBeforeWhenSearxngIsNotConfigured() {
        ReflectionTestUtils.setField(adapter, "searxng", new SearxngSearchService(JSON));

        run();

        assertEquals(0, searchCalls.get());
        assertEquals(1, modelCalls.get());
    }
}
