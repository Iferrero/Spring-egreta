package com.example.demo.cvn;

import com.example.demo.cvn.duplicate.CvnVllmVerifier;
import com.example.demo.cvn.export.CvnExcelExporter;
import com.example.demo.cvn.model.CvnAnalyzedItem;
import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.CvnProfile;
import com.example.demo.cvn.model.DuplicateCandidate;
import com.example.demo.cvn.model.DuplicateStatus;
import com.example.demo.cvn.model.PureEntityType;
import com.example.demo.cvn.model.VllmVerificationResult;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CvnVllmAndExportTest {

    @Test
    void returnsUncertainWhenVllmDisabled() {
        CvnVllmVerifier verifier = new CvnVllmVerifier(WebClient.builder(), false, "http://localhost:8000/v1/chat/completions", "", "", 1000);
        CvnItem item = new CvnItem("1", "060.010.010.000", "Publicaciones", "Title", List.of(), "2025", 2025, Map.of(), null, null, null, null, Map.of());
        DuplicateCandidate cand = new DuplicateCandidate("u-1", "Title", "RESEARCH_OUTPUT", 2025, 0.85, List.of("Similitud"), "MONGODB");

        VllmVerificationResult result = verifier.verify(item, List.of(cand));
        assertThat(result.verdict()).isEqualTo("UNCERTAIN");
        assertThat(result.vllmUnavailable()).isTrue();
    }

    @Test
    void parsesStructuredJsonFromVllmContent() {
        CvnVllmVerifier verifier = new CvnVllmVerifier(WebClient.builder(), false, "http://localhost:8000/v1/chat/completions", "", "", 1000);
        String raw = "{\"verdict\":\"SAME_ENTITY\",\"confidence\":0.94,\"explanation\":\"Mismo artículo traducido\"}";
        VllmVerificationResult result = verifier.parseVerdictJson(raw);
        assertThat(result.verdict()).isEqualTo("SAME_ENTITY");
        assertThat(result.confidence()).isEqualTo(0.94);
        assertThat(result.explanation()).contains("Mismo artículo");
        assertThat(result.vllmUnavailable()).isFalse();
    }

    @Test
    void exportsExcelWithResumenAndItemsSheets() throws Exception {
        CvnExcelExporter exporter = new CvnExcelExporter();
        CvnProfile profile = new CvnProfile("Relmu Gedda", "Relmu", "Gedda", "0000-0002-9747-3220", "UAB", "Profesor", "p-uuid-1");
        CvnItem item = new CvnItem("1", "060.010.010.000", "Publicaciones", "Predicting university dropout",
                List.of("Relmu Gedda"), "2025", 2025, Map.of("doi", "10.14201/eks.31711"), null, null, null, null, Map.of());
        CvnAnalyzedItem analyzed = new CvnAnalyzedItem(item, PureEntityType.RESEARCH_OUTPUT, "article", true,
                "Publicación científica", DuplicateStatus.NEW, List.of());

        byte[] xlsx = exporter.export(profile, List.of(analyzed));
        assertThat(xlsx).isNotEmpty();

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(wb.getSheet("Resumen")).isNotNull();
            assertThat(wb.getSheet("Elementos CVN")).isNotNull();
            assertThat(wb.getSheet("Elementos CVN").getLastRowNum()).isEqualTo(1);
        }
    }

    @Test
    void parsesEscapedQuotesClampsConfidenceAndGuardsNullCandidates() {
        CvnVllmVerifier verifier = new CvnVllmVerifier(WebClient.builder(), true, "http://localhost:8000/v1/chat/completions", "", "", 1000);
        String raw = "```json\n{\"verdict\":\"SAME_ENTITY\",\"confidence\":1.5,\"explanation\":\"Coincide \\\"título\\\" exacto\"}\n```";
        VllmVerificationResult parsed = verifier.parseVerdictJson(raw);
        assertThat(parsed.verdict()).isEqualTo("SAME_ENTITY");
        assertThat(parsed.confidence()).isEqualTo(1.0);
        assertThat(parsed.explanation()).contains("título");

        VllmVerificationResult nullCandRes = verifier.verify(
                new CvnItem("1", "060.010.010.000", "Pub", "T", List.of(), "2025", 2025, Map.of(), null, null, null, null, Map.of()),
                java.util.Collections.singletonList(null)
        );
        assertThat(nullCandRes.verdict()).isEqualTo("UNCERTAIN");
    }

    @Test
    void exporterHandlesNullEntriesAndNullItemSafely() throws Exception {
        CvnExcelExporter exporter = new CvnExcelExporter();
        byte[] xlsx = exporter.export(null, java.util.Collections.singletonList(null));
        assertThat(xlsx).isNotEmpty();
    }

    @Test
    void suggestsPureFitOrDegradesWhenVllmDisabled() {
        CvnVllmVerifier disabled = new CvnVllmVerifier(WebClient.builder(), false, "http://localhost:8000/v1/chat/completions", "", "", 1000);
        CvnItem item = new CvnItem("9", "020.060.000.000", "Formación especializada", "Curso IA Gemini",
                List.of(), "2026", 2026, Map.of(), "UAB", null, null, null, Map.of());
        var unavailable = disabled.suggestPureFit(item);
        assertThat(unavailable.vllmUnavailable()).isTrue();
        assertThat(unavailable.fitsInEgreta()).isFalse();

        var parsed = disabled.parseFitJson("{\"suggestedPureType\":\"ACTIVITY\",\"suggestedSubtype\":\"course_attended\",\"fitsInEgreta\":true,\"confidence\":0.82,\"explanation\":\"Encaja como actividad formativa en Pure\"}");
        assertThat(parsed.suggestedPureType()).isEqualTo("ACTIVITY");
        assertThat(parsed.fitsInEgreta()).isTrue();
        assertThat(parsed.confidence()).isEqualTo(0.82);
        assertThat(parsed.vllmUnavailable()).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void buildsPureImportJsonGroupedByEntityWithUrisAndPersonUuid() {
        var exporter = new com.example.demo.cvn.export.CvnPurePayloadExporter();
        CvnProfile profile = new CvnProfile("Relmu Gedda", "Relmu", "Gedda", "0000-0002-9747-3220", "UAB", null, "person-uuid-123");

        CvnItem roItem = new CvnItem("1", "060.010.010.000", "Publicaciones", "Paper Title", List.of("Relmu Gedda"),
                "2025", 2025, Map.of("doi", "10.14201/eks.31711"), null, null, null, null, Map.of("060.010.010.030", "020"));
        CvnAnalyzedItem ro = new CvnAnalyzedItem(roItem, PureEntityType.RESEARCH_OUTPUT, "research_publication", true, "OK", DuplicateStatus.NEW, List.of());

        CvnItem prizeItem = new CvnItem("2", "060.030.050.000", "Premios", "Cum laude", List.of(),
                "2026", 2026, Map.of(), "UAB", null, null, null, Map.of("060.030.050.010", "010"));
        CvnAnalyzedItem prize = new CvnAnalyzedItem(prizeItem, PureEntityType.PRIZE, "prize_distinction", true, "OK", DuplicateStatus.NEW, List.of());

        CvnItem profItem = new CvnItem("3", "020.010.010.000", "Formación", "Sociología", List.of(),
                "2010", 2010, Map.of(), "UFRO", null, null, null, Map.of());
        CvnAnalyzedItem prof = new CvnAnalyzedItem(profItem, PureEntityType.PROFILE_ONLY, "education", false, "Perfil", DuplicateStatus.NOT_APPLICABLE, List.of());

        Map<String, Object> bundle = exporter.buildPureImportBundle(profile, List.of(ro, prize, prof));
        List<Map<String, Object>> ros = (List<Map<String, Object>>) bundle.get("researchOutputs");
        assertThat(ros).hasSize(1);
        assertThat(ros.get(0)).containsEntry("typeDiscriminator", "ContributionToJournal");
        assertThat(((Map<String, Object>) ros.get(0).get("type")).get("uri"))
                .isEqualTo("/dk/atira/pure/researchoutput/researchoutputtypes/contributiontojournal/article");

        List<Map<String, Object>> prizes = (List<Map<String, Object>>) bundle.get("prizes");
        assertThat(prizes).hasSize(1);
        assertThat(((Map<String, Object>) prizes.get(0).get("type")).get("uri"))
                .isEqualTo("/dk/atira/pure/prize/prizetypes/prize/prize");

        List<Map<String, Object>> skipped = (List<Map<String, Object>>) bundle.get("skipped");
        assertThat(skipped).hasSize(1);
    }
}
