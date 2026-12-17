package com.example.demo.cvn.duplicate;

import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.DuplicateCandidate;
import com.example.demo.cvn.model.PureEntityType;
import com.example.demo.service.PureRequestGate;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight Pure REST API client for live duplicate checks inside the UAB network.
 * Routed through {@link PureRequestGate} with a short-TTL in-memory cache to avoid burst traffic.
 */
@Component
public class PureApiClient {

    private static final String PROD_BASE = "https://egreta.uab.cat/ws/api/";
    private static final String TEST_BASE = "https://egretat.uab.cat/ws/api/";
    private static final long CACHE_TTL_MS = 5 * 60 * 1000L;
    private static final int CACHE_MAX_ENTRIES = 500;

    private record CachedSearch(Map<String, Object> response, long expiresAtMillis) {}

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String prodApiKey;
    private final String testApiKey;
    private final ConcurrentHashMap<String, CachedSearch> searchCache = new ConcurrentHashMap<>();

    @Autowired(required = false)
    private PureRequestGate pureRequestGate;
    private volatile PureRequestGate fallbackGate;

    @Autowired
    public PureApiClient(
            WebClient.Builder webClientBuilder,
            @Value("${app.egreta.external-org.api-key:${app.api.key:}}") String prodApiKey,
            @Value("${egreta54.api.key:${app.egreta.external-org.api-key:}}") String testApiKey
    ) {
        this.prodApiKey = prodApiKey == null ? "" : prodApiKey;
        this.testApiKey = testApiKey == null ? "" : testApiKey;
    }

    public PureApiClient(PureRequestGate gate, String prodApiKey, String testApiKey) {
        this.pureRequestGate = gate;
        this.prodApiKey = prodApiKey == null ? "" : prodApiKey;
        this.testApiKey = testApiKey == null ? "" : testApiKey;
    }

    private PureRequestGate pureGate() {
        PureRequestGate gate = pureRequestGate;
        if (gate == null) {
            synchronized (this) {
                if (fallbackGate == null) {
                    fallbackGate = PureRequestGate.createDefault();
                }
                gate = fallbackGate;
            }
        }
        return gate;
    }

    public List<DuplicateCandidate> searchCandidates(PureEntityType type, CvnItem item, String personUuid, String env) {
        String endpoint = endpointFor(type);
        if (endpoint == null || item == null || item.title() == null || item.title().isBlank()) {
            return List.of();
        }
        boolean isTest = "test".equalsIgnoreCase(env);
        String baseUrl = isTest ? TEST_BASE : PROD_BASE;
        String apiKey = isTest ? testApiKey : prodApiKey;
        String query = item.identifiers() != null && item.identifiers().containsKey("doi")
                ? item.identifiers().get("doi")
                : item.title();

        String cacheKey = (isTest ? "test" : "prod") + "|" + endpoint + "|" + query.trim().toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        CachedSearch cached = searchCache.get(cacheKey);
        if (cached != null && cached.expiresAtMillis() > now) {
            return parsePureResponse(cached.response(), type, item);
        }

        Map<String, Object> response;
        try {
            String jsonBody = objectMapper.writeValueAsString(Map.of("searchString", query, "size", 5));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + endpoint + "/search"))
                    .timeout(Duration.ofSeconds(10))
                    .header("api-key", apiKey)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            HttpResponse<String> httpResp = pureGate().send(request);
            if (httpResp.statusCode() < 200 || httpResp.statusCode() >= 300 || httpResp.body() == null || httpResp.body().isBlank()) {
                throw new IllegalStateException("Pure API search returned HTTP " + httpResp.statusCode());
            }
            response = objectMapper.readValue(httpResp.body(), new TypeReference<Map<String, Object>>() {});
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while searching Pure API", ie);
        } catch (IOException e) {
            throw new IllegalStateException("Error querying Pure API search: " + e.getMessage(), e);
        }

        if (searchCache.size() >= CACHE_MAX_ENTRIES) {
            searchCache.entrySet().removeIf(e -> e.getValue().expiresAtMillis() <= now);
            if (searchCache.size() >= CACHE_MAX_ENTRIES) {
                searchCache.clear();
            }
        }
        searchCache.put(cacheKey, new CachedSearch(response, now + CACHE_TTL_MS));
        return parsePureResponse(response, type, item);
    }

    private String endpointFor(PureEntityType type) {
        return switch (type) {
            case RESEARCH_OUTPUT -> "research-outputs";
            case PROJECT -> "projects";
            case ACTIVITY -> "activities";
            case PRIZE -> "prizes";
            case AWARD -> "awards";
            case STUDENT_THESIS -> "student-theses";
            case PROFILE_ONLY -> null;
        };
    }

    private List<DuplicateCandidate> parsePureResponse(Map<String, Object> response, PureEntityType type, CvnItem item) {
        if (response == null) {
            return List.of();
        }
        Object itemsObj = response.get("items");
        if (!(itemsObj instanceof List<?> rawList)) {
            return List.of();
        }
        String normItemTitle = CvnDuplicateDetector.normalizeText(item.title());
        List<DuplicateCandidate> out = new ArrayList<>();
        for (Object entry : rawList) {
            if (entry instanceof Map<?, ?> map && map.get("uuid") != null) {
                String uuid = String.valueOf(map.get("uuid"));
                String title = extractTitle(map.get("title"));
                if (title.isBlank()) {
                    title = extractTitle(map.get("name"));
                }
                double sim = CvnDuplicateDetector.tokenSimilarity(normItemTitle, CvnDuplicateDetector.normalizeText(title));
                if (sim >= 0.70 || (item.identifiers() != null && item.identifiers().containsKey("doi"))) {
                    double score = Math.max(sim, item.identifiers() != null && item.identifiers().containsKey("doi") ? 0.90 : sim);
                    out.add(new DuplicateCandidate(
                            uuid, title, type.name(), null, score,
                            List.of(String.format(Locale.ROOT, "Pure API (%.0f%%)", score * 100)),
                            "PURE_API"
                    ));
                }
            }
        }
        return out;
    }

    private String extractTitle(Object titleObj) {
        if (titleObj instanceof String s) {
            return s;
        }
        if (titleObj instanceof Map<?, ?> m) {
            Object val = m.get("value");
            if (val != null) return String.valueOf(val);
            Object text = m.get("text");
            if (text instanceof Map<?, ?> tm && !tm.isEmpty()) {
                return String.valueOf(tm.values().iterator().next());
            }
            for (String lang : List.of("ca_ES", "es_ES", "en_GB")) {
                if (m.get(lang) != null) return String.valueOf(m.get(lang));
            }
            if (!m.isEmpty()) {
                Object first = m.values().iterator().next();
                if (first instanceof String s) return s;
            }
        }
        return "";
    }
}
