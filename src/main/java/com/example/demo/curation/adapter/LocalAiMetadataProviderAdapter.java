package com.example.demo.curation.adapter;

import com.example.demo.curation.model.CountryAggregate;
import com.example.demo.curation.model.FundingInferenceResult;
import com.example.demo.curation.model.InferenceResult;
import com.example.demo.curation.model.MetadataInferenceResult;
import com.example.demo.curation.model.ProviderQueryContext;
import com.example.demo.curation.model.TypeAggregate;
import com.example.demo.curation.model.TypeInferenceResult;
import com.example.demo.curation.port.MetadataProviderPort;
import com.example.demo.curation.util.CurationTextNormalizer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * MetadataProviderPort adapter for local Ollama / vLLM inference models.
 * Used as a fallback when registry authorities (ROR, OpenAlex) fail to resolve metadata.
 */
@Component
public class LocalAiMetadataProviderAdapter implements MetadataProviderPort {

    private static final Logger log = LoggerFactory.getLogger(LocalAiMetadataProviderAdapter.class);

    @Value("${app.ai.country-suggest.enabled:false}")
    private boolean aiCountrySuggestEnabled;

    @Value("${app.ai.country-suggest.url:}")
    private String aiCountrySuggestUrl;

    @Value("${app.ai.country-suggest.model:}")
    private String aiCountrySuggestModel;

    @Value("${app.ai.country-suggest.api-key:}")
    private String aiCountrySuggestApiKey;

    @Value("${app.ai.country-suggest.timeout-ms:2000}")
    private int aiCountrySuggestTimeoutMs;

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    /** Shared limit + retry for every call to the AI agent (it answers 429 when flooded). */
    @Autowired(required = false)
    private com.example.demo.service.AiRequestGate aiRequestGate;

    /** Set while the last call could not reach the agent (rate limited, timeout): reported as "unavailable". */
    private volatile boolean lastCallUnavailable = false;

    @Autowired
    public LocalAiMetadataProviderAdapter(@Autowired(required = false) ObjectMapper objectMapper) {
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(800)).build();
    }

    @Override
    public String providerName() {
        return "local-ai";
    }

    @Override
    public int priority() {
        return 40;
    }

    @Override
    public boolean isUnavailable() {
        return lastCallUnavailable;
    }

    @Override
    public boolean isEnabled() {
        return aiCountrySuggestEnabled && aiCountrySuggestUrl != null && !aiCountrySuggestUrl.isBlank();
    }

    @Override
    public Optional<MetadataInferenceResult> inferMetadata(String organizationName, ProviderQueryContext context) {
        if (!isEnabled() || organizationName == null || organizationName.isBlank()) {
            return Optional.empty();
        }

        try {
            String systemPrompt =
                    "You are a data quality assistant for research organization metadata. "
                    + "Infer the organization's country, organization type and funding profile (Publica or Privada). "
                    + "You may perform web searches ONLY if uncertain, and at most 2 or 3 sources, to keep it fast. "
                    + "If uncertain, return a LOW confidence (below 0.5) instead of guessing from the name alone. "
                    + com.example.demo.curation.util.AiSuggestionGuard.TYPE_RULE
                    + com.example.demo.curation.util.AiSuggestionGuard.FUNDING_RULE
                    + com.example.demo.curation.util.AiSuggestionGuard.ACRONYM_RULE
                    + "Return ONLY a raw JSON object, no markdown: "
                    + "{\"country\": \"...\", \"type\": \"...\", \"funding\": \"Publica|Privada\", \"confidence\": 0.0-1.0}";

            StringBuilder userPrompt = new StringBuilder("Organization: '").append(organizationName.trim()).append("'");
            if (context != null && context.associatedPerson() != null && !context.associatedPerson().isBlank()) {
                userPrompt.append(" (Associated researcher: '").append(context.associatedPerson().trim()).append("')");
            }
            if (context != null && context.typeCatalog() != null && !context.typeCatalog().isEmpty()) {
                userPrompt.append(". Candidate types: ").append(context.typeCatalog().stream()
                        .limit(20).map(TypeAggregate::label).collect(java.util.stream.Collectors.joining(", ")));
            }

            // OpenAI chat-completions protocol: the agent rejects anything without "messages" (HTTP 400).
            Map<String, Object> reqPayload = new java.util.LinkedHashMap<>();
            reqPayload.put("model", (aiCountrySuggestModel != null && !aiCountrySuggestModel.isBlank()) ? aiCountrySuggestModel : "default");
            reqPayload.put("temperature", 0);
            reqPayload.put("messages", java.util.List.of(
                    Map.of("role", "system", "content", systemPrompt),
                    Map.of("role", "user", "content", userPrompt.toString())));
            reqPayload.put("response_format", Map.of("type", "json_object"));
            reqPayload.put("max_tokens", 800);
            reqPayload.put("stream", false);

            String bodyJson = objectMapper.writeValueAsString(reqPayload);

            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(aiCountrySuggestUrl))
                    .timeout(Duration.ofMillis(aiCountrySuggestTimeoutMs))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(bodyJson));

            if (aiCountrySuggestApiKey != null && !aiCountrySuggestApiKey.isBlank()) {
                reqBuilder.header("Authorization", "Bearer " + aiCountrySuggestApiKey.trim());
            }

            HttpResponse<String> resp = (aiRequestGate != null)
                    ? aiRequestGate.send(httpClient, reqBuilder.build())
                    : httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            lastCallUnavailable = false;
            if (resp.statusCode() != 200 || resp.body() == null || resp.body().isBlank()) {
                return Optional.empty();
            }

            JsonNode root = objectMapper.readTree(resp.body());
            // Chat-completions answer: choices[0].message.content (older "response"/"content" shapes kept as fallback)
            String textResponse = root.path("choices").path(0).path("message").path("content").asText("");
            if (textResponse.isBlank()) {
                textResponse = root.has("response") ? root.path("response").asText("") : root.path("content").asText("");
            }

            if (textResponse.isBlank()) return Optional.empty();

            // Extract embedded json
            int startIdx = textResponse.indexOf("{");
            int endIdx = textResponse.lastIndexOf("}");
            if (startIdx >= 0 && endIdx > startIdx) {
                String parsedJson = textResponse.substring(startIdx, endIdx + 1);
                JsonNode parsed = objectMapper.readTree(parsedJson);

                String country = parsed.path("country").asText("");
                String type = parsed.path("type").asText("");
                // Only "Publica"/"Privada" survive ("Priva" is repaired; "Altres", "Unknown"... become no signal)
                String funding = com.example.demo.curation.util.AiSuggestionGuard.normalizeFunding(parsed.path("funding").asText(""));
                String person = context != null ? context.associatedPerson() : null;
                double conf = com.example.demo.curation.util.AiSuggestionGuard.capConfidence(
                        parsed.path("confidence").asDouble(0.75), organizationName.trim(), person);

                InferenceResult cRes = !country.isBlank() ? new InferenceResult(country, conf, "local-ai") : InferenceResult.noSignal();
                TypeInferenceResult tRes = !type.isBlank() ? new TypeInferenceResult(type, conf, "local-ai") : TypeInferenceResult.noSignal();
                FundingInferenceResult fRes = !funding.isBlank() ? new FundingInferenceResult(funding, conf, "local-ai") : FundingInferenceResult.noSignal();

                return Optional.of(new MetadataInferenceResult(cRes, tRes, fRes));
            }
        } catch (com.example.demo.service.AiRequestGate.AiUnavailableException e) {
            // Not "no match": the organization was not evaluated. The auto-apply jobs read this flag on the worker
            // thread and leave the organization for the next run.
            lastCallUnavailable = true;
            com.example.demo.service.AiRequestGate.markUnavailableOnCurrentThread();
            log.warn("Local AI unavailable for '{}': {}", organizationName, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.debug("Local AI inference failed for '{}': {}", organizationName, e.getMessage());
        }

        return Optional.empty();
    }
}
