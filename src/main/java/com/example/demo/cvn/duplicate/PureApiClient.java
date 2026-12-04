package com.example.demo.cvn.duplicate;

import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.DuplicateCandidate;
import com.example.demo.cvn.model.PureEntityType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lightweight Pure REST API client for live duplicate checks inside the UAB network.
 */
@Component
public class PureApiClient {

    private static final String PROD_BASE = "https://egreta.uab.cat/ws/api/";
    private static final String TEST_BASE = "https://egretat.uab.cat/ws/api/";

    private final WebClient webClient;
    private final String apiKey;

    public PureApiClient(
            WebClient.Builder webClientBuilder,
            @Value("${egreta54.api.key:${app.egreta.external-org.api-key:}}") String apiKey
    ) {
        this.webClient = webClientBuilder.build();
        this.apiKey = apiKey == null ? "" : apiKey;
    }

    public List<DuplicateCandidate> searchCandidates(PureEntityType type, CvnItem item, String personUuid, String env) {
        String endpoint = endpointFor(type);
        if (endpoint == null || item == null || item.title() == null || item.title().isBlank()) {
            return List.of();
        }
        String baseUrl = "test".equalsIgnoreCase(env) ? TEST_BASE : PROD_BASE;
        String query = item.identifiers() != null && item.identifiers().containsKey("doi")
                ? item.identifiers().get("doi")
                : item.title();

        Map<String, Object> response = webClient.get()
                .uri(baseUrl + endpoint + "?q={q}&size=5", query)
                .header("api-key", apiKey)
                .header("Accept", "application/json")
                .retrieve()
                .bodyToMono(new ParameterizedTypeReference<Map<String, Object>>() {})
                .timeout(Duration.ofSeconds(5))
                .block();

        return parsePureResponse(response, type);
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

    @SuppressWarnings("unchecked")
    private List<DuplicateCandidate> parsePureResponse(Map<String, Object> response, PureEntityType type) {
        if (response == null) {
            return List.of();
        }
        Object itemsObj = response.get("items");
        if (!(itemsObj instanceof List<?> rawList)) {
            return List.of();
        }
        List<DuplicateCandidate> out = new ArrayList<>();
        for (Object entry : rawList) {
            if (entry instanceof Map<?, ?> map) {
                String uuid = String.valueOf(map.get("uuid"));
                String title = extractTitle(map.get("title"));
                out.add(new DuplicateCandidate(uuid, title, type.name(), null, 0.75, List.of("Pure API"), "PURE_API"));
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
        }
        return "";
    }
}
