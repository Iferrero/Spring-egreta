package com.example.demo.cvn.duplicate;

import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.DuplicateCandidate;
import com.example.demo.cvn.model.VllmFitSuggestion;
import com.example.demo.cvn.model.VllmVerificationResult;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * On-demand vLLM semantic verifier for ambiguous CVN vs. Egreta duplicate candidates.
 */
@Service
public class CvnVllmVerifier {

    private static final Pattern VERDICT_PATTERN = Pattern.compile("\"verdict\"\\s*:\\s*\"(SAME_ENTITY|DIFFERENT|UNCERTAIN)\"");
    private static final Pattern PURE_TYPE_PATTERN = Pattern.compile("\"suggestedPureType\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern SUBTYPE_PATTERN = Pattern.compile("\"suggestedSubtype\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern FITS_PATTERN = Pattern.compile("\"fitsInEgreta\"\\s*:\\s*(true|false)");
    private static final Pattern CONFIDENCE_PATTERN = Pattern.compile("\"confidence\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern EXPLANATION_PATTERN = Pattern.compile("\"explanation\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");

    private final WebClient webClient;
    private final boolean enabled;
    private final String vllmUrl;
    private final String model;
    private final String apiKey;
    private final long timeoutMs;

    public CvnVllmVerifier(
            WebClient.Builder webClientBuilder,
            @Value("${app.vllm.enabled:true}") boolean enabled,
            @Value("${app.vllm.url:http://localhost:8000/v1/chat/completions}") String vllmUrl,
            @Value("${app.vllm.model:}") String model,
            @Value("${app.vllm.api-key:}") String apiKey,
            @Value("${app.vllm.timeout-ms:4000}") long timeoutMs
    ) {
        this.enabled = enabled;
        this.vllmUrl = vllmUrl;
        this.model = model;
        this.apiKey = apiKey;
        this.timeoutMs = timeoutMs;
        this.webClient = buildDedicatedClient(webClientBuilder, timeoutMs);
    }

    private WebClient buildDedicatedClient(WebClient.Builder builder, long timeoutMs) {
        try {
            SslContext sslContext = SslContextBuilder.forClient()
                    .trustManager(InsecureTrustManagerFactory.INSTANCE)
                    .build();
            HttpClient httpClient = HttpClient.create()
                    .responseTimeout(Duration.ofMillis(Math.max(1000, timeoutMs)))
                    .secure(t -> t.sslContext(sslContext));
            return builder.clone()
                    .clientConnector(new ReactorClientHttpConnector(httpClient))
                    .build();
        } catch (Exception e) {
            return builder.build();
        }
    }

    public VllmVerificationResult verify(CvnItem item, List<DuplicateCandidate> candidates) {
        List<DuplicateCandidate> validCandidates = candidates == null
                ? List.of()
                : candidates.stream().filter(Objects::nonNull).toList();
        if (!enabled || item == null || validCandidates.isEmpty()) {
            return new VllmVerificationResult("UNCERTAIN", 0.0, "vLLM deshabilitado o sin candidatos", true);
        }
        try {
            String content = callVllm(
                    "Eres un experto en gestión de investigación universitaria (CRIS Pure/Egreta). Responde SOLO con JSON válido: {\"verdict\":\"SAME_ENTITY|DIFFERENT|UNCERTAIN\",\"confidence\":0.0,\"explanation\":\"...\"}.",
                    buildPrompt(item, validCandidates)
            );
            return parseVerdictJson(content);
        } catch (Exception e) {
            return new VllmVerificationResult("UNCERTAIN", 0.0, "vLLM no disponible: " + e.getMessage(), true);
        }
    }

    public VllmFitSuggestion suggestPureFit(CvnItem item) {
        if (!enabled || item == null) {
            return new VllmFitSuggestion("NONE", "", false, 0.0, "vLLM deshabilitado o ítem vacío", true);
        }
        try {
            String systemPrompt = "Eres un experto en Elsevier Pure / Egreta (UAB) y CVN del FECYT. "
                    + "Dado un elemento curricular clasificado inicialmente como PROFILE_ONLY / no aplica, indica si podría encajar en alguna entidad de Pure "
                    + "(RESEARCH_OUTPUT, ACTIVITY, PROJECT, PRIZE, AWARD, STUDENT_THESIS, PERSON_PROFILE o NONE). "
                    + "Responde SOLO con JSON válido: {\"suggestedPureType\":\"...\",\"suggestedSubtype\":\"...\",\"fitsInEgreta\":true|false,\"confidence\":0.0,\"explanation\":\"...\"}.";
            String userPrompt = "Sección CVN: " + item.cvnSectionName() + " (" + item.cvnSectionCode() + ")\n"
                    + "Título: " + item.title() + "\n"
                    + "Entidad: " + item.organization() + "\n"
                    + "Año: " + item.year() + "\n"
                    + "Campos: " + item.rawFields();
            return parseFitJson(callVllm(systemPrompt, userPrompt));
        } catch (Exception e) {
            return new VllmFitSuggestion("NONE", "", false, 0.0, "vLLM no disponible: " + e.getMessage(), true);
        }
    }

    public VllmFitSuggestion parseFitJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return new VllmFitSuggestion("NONE", "", false, 0.0, "Respuesta vacía de vLLM", true);
        }
        Matcher tm = PURE_TYPE_PATTERN.matcher(raw);
        if (!tm.find()) {
            return new VllmFitSuggestion("NONE", "", false, 0.0, "Formato no estructurado: " + raw, false);
        }
        String pureType = tm.group(1);
        Matcher sm = SUBTYPE_PATTERN.matcher(raw);
        String subtype = sm.find() ? sm.group(1) : "";
        Matcher fm = FITS_PATTERN.matcher(raw);
        boolean fits = fm.find() ? Boolean.parseBoolean(fm.group(1)) : !"NONE".equalsIgnoreCase(pureType);
        double confidence = 0.5;
        Matcher cm = CONFIDENCE_PATTERN.matcher(raw);
        if (cm.find()) {
            confidence = Math.max(0.0, Math.min(1.0, Double.parseDouble(cm.group(1))));
        }
        String explanation = "";
        Matcher em = EXPLANATION_PATTERN.matcher(raw);
        if (em.find()) {
            explanation = em.group(1).replace("\\\"", "\"").replace("\\n", " ");
        }
        return new VllmFitSuggestion(pureType, subtype, fits, confidence, explanation, false);
    }

    private String callVllm(String systemPrompt, String userPrompt) {
        Map<String, Object> body = Map.of(
                "model", model == null ? "" : model,
                "temperature", 0.0,
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userPrompt)
                )
        );
        WebClient.RequestBodySpec req = webClient.post().uri(vllmUrl);
        if (apiKey != null && !apiKey.isBlank()) {
            req = req.header("Authorization", "Bearer " + apiKey);
        }
        Map<String, Object> resp = req.bodyValue(body)
                .retrieve()
                .bodyToMono(new ParameterizedTypeReference<Map<String, Object>>() {})
                .timeout(Duration.ofMillis(Math.max(500, timeoutMs)))
                .block();
        return extractMessageContent(resp);
    }

    public VllmVerificationResult parseVerdictJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return new VllmVerificationResult("UNCERTAIN", 0.0, "Respuesta vacía de vLLM", true);
        }
        Matcher vm = VERDICT_PATTERN.matcher(raw);
        if (!vm.find()) {
            return new VllmVerificationResult("UNCERTAIN", 0.0, "Formato no estructurado: " + raw, false);
        }
        String verdict = vm.group(1);
        double confidence = 0.5;
        Matcher cm = CONFIDENCE_PATTERN.matcher(raw);
        if (cm.find()) {
            confidence = Math.max(0.0, Math.min(1.0, Double.parseDouble(cm.group(1))));
        }
        String explanation = "";
        Matcher em = EXPLANATION_PATTERN.matcher(raw);
        if (em.find()) {
            explanation = em.group(1).replace("\\\"", "\"").replace("\\n", " ");
        }
        return new VllmVerificationResult(verdict, confidence, explanation, false);
    }

    private String buildPrompt(CvnItem item, List<DuplicateCandidate> candidates) {
        StringBuilder sb = new StringBuilder();
        sb.append("Elemento CVN:\n")
                .append("- Título: ").append(item.title()).append("\n")
                .append("- Sección: ").append(item.cvnSectionName()).append("\n")
                .append("- Año: ").append(item.year()).append("\n")
                .append("- Identificadores: ").append(item.identifiers()).append("\n\n")
                .append("Candidatos en Egreta:\n");
        for (DuplicateCandidate c : candidates) {
            sb.append("- [").append(c.uuid()).append("] ").append(c.title())
                    .append(" (año: ").append(c.year()).append(", motivos: ").append(c.matchReasons()).append(")\n");
        }
        return sb.toString();
    }

    private String extractMessageContent(Map<String, Object> resp) {
        if (resp == null) return "";
        Object choices = resp.get("choices");
        if (choices instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> first) {
            Object msg = first.get("message");
            if (msg instanceof Map<?, ?> m && m.get("content") != null) {
                return String.valueOf(m.get("content"));
            }
        }
        return "";
    }
}
