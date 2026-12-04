package com.example.demo.cvn.duplicate;

import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.DuplicateCandidate;
import com.example.demo.cvn.model.PureEntityType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lightweight Pure REST API client for live duplicate checks inside the UAB network.
 */
@Component
public class PureApiClient {

    private static final String PROD_BASE = "https://egreta.uab.cat/ws/api/";
    private static final String TEST_BASE = "https://egretat.uab.cat/ws/api/";

    private final WebClient webClient;
    private final String prodApiKey;
    private final String testApiKey;

    public PureApiClient(
            WebClient.Builder webClientBuilder,
            @Value("${app.egreta.external-org.api-key:${app.api.key:}}") String prodApiKey,
            @Value("${egreta54.api.key:${app.egreta.external-org.api-key:}}") String testApiKey
    ) {
        this.webClient = webClientBuilder.build();
        this.prodApiKey = prodApiKey == null ? "" : prodApiKey;
        this.testApiKey = testApiKey == null ? "" : testApiKey;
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

        Map<String, Object> response = webClient.post()
                .uri(baseUrl + endpoint + "/search")
                .header("api-key", apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("searchString", query, "size", 5))
                .retrieve()
                .bodyToMono(new ParameterizedTypeReference<Map<String, Object>>() {})
                .timeout(Duration.ofSeconds(5))
                .block();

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
