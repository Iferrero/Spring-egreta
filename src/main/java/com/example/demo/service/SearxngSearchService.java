package com.example.demo.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Web search through a SearXNG instance (JSON API: {@code GET <url>?q=...&format=json}).
 * Used as a fallback when the local model cannot answer on its own. The instance must have the "json" format
 * enabled in its settings.yml ({@code search.formats}). Disabled until {@code app.search.searxng.url} is set.
 */
@Component
public class SearxngSearchService {

    private static final Logger log = LoggerFactory.getLogger(SearxngSearchService.class);
    private static final int MAX_SNIPPET_CHARS = 300;

    @Value("${app.search.searxng.enabled:true}")
    private boolean enabled = true;

    /** Base URL of the instance, with or without "/search" (e.g. http://host:8888). */
    @Value("${app.search.searxng.url:}")
    private String url = "";

    @Value("${app.search.searxng.api-key:}")
    private String apiKey = "";

    @Value("${app.search.searxng.timeout-ms:8000}")
    private int timeoutMs = 8000;

    @Value("${app.search.searxng.max-results:5}")
    private int maxResults = 5;

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired
    public SearxngSearchService(@Autowired(required = false) ObjectMapper objectMapper) {
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    public boolean isEnabled() {
        return enabled && url != null && !url.isBlank();
    }

    /** One line per result ("title - snippet (host)"); empty when disabled, unreachable or without results. */
    public List<String> search(String query) {
        List<String> lines = new ArrayList<>();
        if (!isEnabled() || query == null || query.isBlank()) return lines;
        try {
            String base = url.trim().replaceAll("/+$", "");
            if (!base.endsWith("/search")) base += "/search";
            URI uri = URI.create(base + "?q=" + URLEncoder.encode(query.trim(), StandardCharsets.UTF_8)
                    + "&format=json&categories=general&safesearch=0");
            HttpRequest.Builder req = HttpRequest.newBuilder().uri(uri)
                    .timeout(Duration.ofMillis(timeoutMs)).header("Accept", "application/json").GET();
            if (apiKey != null && !apiKey.isBlank()) req.header("Authorization", "Bearer " + apiKey.trim());

            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200 || resp.body() == null) {
                log.warn("SearXNG answered HTTP {} for '{}' (is the json format enabled?)", resp.statusCode(), query);
                return lines;
            }
            for (JsonNode r : objectMapper.readTree(resp.body()).path("results")) {
                String title = r.path("title").asText("").trim();
                String content = r.path("content").asText("").replaceAll("\\s+", " ").trim();
                if (title.isEmpty() && content.isEmpty()) continue;
                if (content.length() > MAX_SNIPPET_CHARS) content = content.substring(0, MAX_SNIPPET_CHARS) + "...";
                String host = "";
                try {
                    host = URI.create(r.path("url").asText("")).getHost();
                } catch (Exception ignored) {
                    // result without a usable URL
                }
                lines.add(title + (content.isEmpty() ? "" : " - " + content) + (host == null || host.isBlank() ? "" : " (" + host + ")"));
                if (lines.size() >= Math.max(1, maxResults)) break;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("SearXNG search failed for '{}': {}", query, e.getMessage());
        }
        return lines;
    }
}
