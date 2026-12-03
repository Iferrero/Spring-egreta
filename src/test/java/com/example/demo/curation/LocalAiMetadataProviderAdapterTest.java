package com.example.demo.curation;

import com.example.demo.curation.adapter.LocalAiMetadataProviderAdapter;
import com.example.demo.curation.model.MetadataInferenceResult;
import com.example.demo.curation.model.ProviderQueryContext;
import com.example.demo.curation.model.TypeAggregate;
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
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The AI agent speaks the OpenAI chat-completions protocol: it rejects a request without "messages" with HTTP 400
 * ("Missing or invalid 'messages' field") and puts the answer in choices[0].message.content.
 */
class LocalAiMetadataProviderAdapterTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private HttpServer server;
    private final AtomicReference<JsonNode> lastRequest = new AtomicReference<>();
    private volatile String assistantContent =
        "{\"country\": \"Spain\", \"type\": \"Universitat\", \"funding\": \"Publica\", \"confidence\": 0.9}";
    private LocalAiMetadataProviderAdapter adapter;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            JsonNode req = JSON.readTree(exchange.getRequestBody());
            lastRequest.set(req);
            String body;
            int status;
            if (!req.path("messages").isArray() || req.path("messages").isEmpty()) {
                status = 400;
                body = "{\"error\": {\"message\": \"Missing or invalid 'messages' field\", \"type\": \"invalid_request_error\"}}";
            } else {
                status = 200;
                body = JSON.writeValueAsString(java.util.Map.of("choices", List.of(
                    java.util.Map.of("message", java.util.Map.of("role", "assistant", "content", assistantContent)))));
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        adapter = new LocalAiMetadataProviderAdapter(JSON);
        ReflectionTestUtils.setField(adapter, "aiCountrySuggestEnabled", true);
        ReflectionTestUtils.setField(adapter, "aiCountrySuggestUrl",
            "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions");
        ReflectionTestUtils.setField(adapter, "aiCountrySuggestModel", "openai/gpt-oss-20b");
        ReflectionTestUtils.setField(adapter, "aiCountrySuggestTimeoutMs", 5000);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void sendsAChatCompletionsRequestAndReadsTheAssistantMessage() {
        ProviderQueryContext ctx = new ProviderQueryContext("Joan Garcia", null, null, List.of(),
            List.of(new TypeAggregate("Universitat", "universitat", 10)));

        Optional<MetadataInferenceResult> res = adapter.inferMetadata("Universitat Autonoma de Barcelona", ctx);

        JsonNode req = lastRequest.get();
        assertTrue(req.path("messages").isArray(), "request must carry a messages array");
        assertFalse(req.has("prompt"), "the legacy 'prompt' field is not part of the chat protocol");
        String userMsg = req.path("messages").get(req.path("messages").size() - 1).path("content").asText();
        assertTrue(userMsg.contains("Universitat Autonoma de Barcelona"));
        assertTrue(userMsg.contains("Joan Garcia"), "the associated researcher helps the agent disambiguate");

        assertTrue(res.isPresent(), "a 200 answer must be parsed");
        assertEquals("Spain", res.get().country().countryLabel());
        assertEquals("Universitat", res.get().type().typeLabel());
        assertEquals("Publica", res.get().funding().fundingLabel());
        assertEquals(0.9, res.get().country().confidence());
    }

    @Test
    void acceptsAnswersWrappedInMarkdownFences() {
        assistantContent = "```json\n{\"country\": \"France\", \"confidence\": 0.8}\n```";

        Optional<MetadataInferenceResult> res = adapter.inferMetadata("CNRS", ProviderQueryContext.empty());

        assertTrue(res.isPresent());
        assertEquals("France", res.get().country().countryLabel());
    }

    @Test
    void sendsTheFundingTypeAndAcronymRulesInTheSystemPrompt() {
        adapter.inferMetadata("Universitat Autonoma de Barcelona", ProviderQueryContext.empty());

        String systemMsg = lastRequest.get().path("messages").get(0).path("content").asText();
        assertTrue(systemMsg.contains(com.example.demo.curation.util.AiSuggestionGuard.FUNDING_RULE));
        assertTrue(systemMsg.contains(com.example.demo.curation.util.AiSuggestionGuard.TYPE_RULE));
        assertTrue(systemMsg.contains(com.example.demo.curation.util.AiSuggestionGuard.ACRONYM_RULE));
    }

    @Test
    void repairsATruncatedFundingAnswer() {
        assistantContent = "{\"country\": \"Spain\", \"type\": \"Altres\", \"funding\": \"Priva\", \"confidence\": 0.2}";

        Optional<MetadataInferenceResult> res = adapter.inferMetadata("Zorblax Research Collective Institute", ProviderQueryContext.empty());

        assertTrue(res.isPresent());
        assertEquals("Privada", res.get().funding().fundingLabel());
    }

    @Test
    void dropsAFundingAnswerThatIsATypeLabel() {
        assistantContent = "{\"country\": \"Austria\", \"type\": \"Congres\", \"funding\": \"Altres\", \"confidence\": 0.6}";

        Optional<MetadataInferenceResult> res = adapter.inferMetadata("International Conference on Machine Learning", ProviderQueryContext.empty());

        assertTrue(res.isPresent());
        assertEquals("", res.get().funding().fundingLabel(), "'Altres' is not a funding value: no signal");
        assertEquals("Austria", res.get().country().countryLabel(), "the rest of the answer is kept");
    }

    @Test
    void capsConfidenceForABareAcronymWithoutContext() {
        assistantContent = "{\"country\": \"Switzerland\", \"type\": \"Associacio\", \"funding\": \"Privada\", \"confidence\": 0.9}";

        MetadataInferenceResult res = adapter.inferMetadata("IFAC", ProviderQueryContext.empty()).orElseThrow();

        assertEquals(0.3, res.country().confidence(), 1e-9);
        assertEquals(0.3, res.type().confidence(), 1e-9);
        assertEquals(0.3, res.funding().confidence(), 1e-9);
    }

    @Test
    void keepsConfidenceForAnAcronymWhenAResearcherGivesContext() {
        assistantContent = "{\"country\": \"Switzerland\", \"type\": \"Associacio\", \"funding\": \"Privada\", \"confidence\": 0.9}";
        ProviderQueryContext ctx = new ProviderQueryContext("Joan Garcia", null, null, List.of(), List.of());

        MetadataInferenceResult res = adapter.inferMetadata("IFAC", ctx).orElseThrow();

        assertEquals(0.9, res.country().confidence(), 1e-9);
    }
}
