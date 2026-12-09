package com.example.demo.cvn.controller;

import com.example.demo.cvn.duplicate.CvnDuplicateDetector;
import com.example.demo.cvn.duplicate.CvnVllmVerifier;
import com.example.demo.cvn.export.CvnExcelExporter;
import com.example.demo.cvn.export.CvnPurePayloadExporter;
import com.example.demo.cvn.extractor.CvnXmlExtractor;
import com.example.demo.cvn.model.CvnAnalysisResponse;
import com.example.demo.cvn.model.CvnAnalyzedItem;
import com.example.demo.cvn.model.CvnExtractionResult;
import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.CvnProfile;
import com.example.demo.cvn.model.DuplicateCandidate;
import com.example.demo.cvn.model.DuplicateStatus;
import com.example.demo.cvn.model.ExtractionSource;
import com.example.demo.cvn.model.ParsedCvn;
import com.example.demo.cvn.model.PureEntityType;
import com.example.demo.cvn.model.VllmFitSuggestion;
import com.example.demo.cvn.model.VllmVerificationResult;
import com.example.demo.cvn.parser.CvnCodeDictionary;
import com.example.demo.cvn.parser.CvnParseException;
import com.example.demo.cvn.parser.CvnXmlParser;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * REST endpoints for CVN extraction, Pure mapping, Egreta duplicate detection, vLLM verification, and Excel export.
 */
@RestController
@RequestMapping("/api/cvn")
public class CvnController {

    private static final MediaType XLSX_MEDIA_TYPE = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    );

    private final CvnXmlExtractor extractor;
    private final CvnXmlParser parser;
    private final CvnDuplicateDetector duplicateDetector;
    private final CvnVllmVerifier vllmVerifier;
    private final CvnExcelExporter excelExporter;
    private final CvnPurePayloadExporter purePayloadExporter = new CvnPurePayloadExporter();

    public CvnController(
            CvnXmlExtractor extractor,
            CvnXmlParser parser,
            CvnDuplicateDetector duplicateDetector,
            CvnVllmVerifier vllmVerifier,
            CvnExcelExporter excelExporter
    ) {
        this.extractor = extractor;
        this.parser = parser;
        this.duplicateDetector = duplicateDetector;
        this.vllmVerifier = vllmVerifier;
        this.excelExporter = excelExporter;
    }

    public record VerifyDuplicateRequest(CvnItem item, List<DuplicateCandidate> candidates) {
    }

    public record SuggestFitRequest(CvnItem item) {
    }

    public record ExportRequest(CvnProfile profile, List<CvnAnalyzedItem> items) {
    }

    @PostMapping(value = "/analyze", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> analyze(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "env", defaultValue = "prod") String env,
            @RequestParam(value = "livePureCheck", defaultValue = "false") boolean livePureCheck
    ) {
        try {
            CvnExtractionResult extraction = extractor.extract(file.getBytes(), file.getOriginalFilename());
            if (extraction.source() == ExtractionSource.NOT_FOUND || extraction.xmlContent() == null) {
                return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(Map.of(
                        "error", "No se encontró CVN-XML incrustado en el fichero",
                        "diagnostics", extraction.diagnostics()
                ));
            }

            ParsedCvn parsed = parser.parse(extraction.xmlContent());
            String personUuid = duplicateDetector.resolvePersonUuid(parsed.profile());
            CvnProfile enrichedProfile = parsed.profile() != null
                    ? parsed.profile().withEgretaPersonUuid(personUuid)
                    : null;

            List<String> warnings = new ArrayList<>();
            List<CvnAnalyzedItem> analyzed = duplicateDetector.detect(
                    enrichedProfile, parsed.items(), env, livePureCheck, warnings
            );

            Map<PureEntityType, Long> byPureType = new EnumMap<>(PureEntityType.class);
            Map<DuplicateStatus, Long> byDuplicateStatus = new EnumMap<>(DuplicateStatus.class);
            for (CvnAnalyzedItem item : analyzed) {
                byPureType.merge(item.pureType(), 1L, Long::sum);
                byDuplicateStatus.merge(item.duplicateStatus(), 1L, Long::sum);
            }

            return ResponseEntity.ok(new CvnAnalysisResponse(
                    enrichedProfile,
                    extraction.source(),
                    analyzed.size(),
                    byPureType,
                    byDuplicateStatus,
                    warnings,
                    analyzed
            ));
        } catch (CvnParseException e) {
            return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(Map.of(
                    "error", "Error al parsear CVN-XML: " + e.getMessage(),
                    "diagnostics", List.of()
            ));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                    "error", "Error procesando el CVN: " + e.getMessage(),
                    "diagnostics", List.of()
            ));
        }
    }

    @PostMapping("/verify-duplicate")
    public VllmVerificationResult verifyDuplicate(@RequestBody(required = false) VerifyDuplicateRequest request) {
        if (request == null) {
            return new VllmVerificationResult("UNCERTAIN", 0.0, "Petición vacía", true);
        }
        return vllmVerifier.verify(request.item(), request.candidates());
    }

    @PostMapping("/suggest-fit")
    public VllmFitSuggestion suggestFit(@RequestBody(required = false) SuggestFitRequest request) {
        if (request == null || request.item() == null) {
            return new VllmFitSuggestion("NONE", "", false, 0.0, "Petición vacía", true);
        }
        return vllmVerifier.suggestPureFit(request.item());
    }

    @GetMapping("/code-labels")
    public Map<String, Map<String, String>> codeLabels() {
        return Map.of(
                "sections", CvnCodeDictionary.SECTIONS,
                "fields", CvnCodeDictionary.FIELDS
        );
    }

    @PostMapping("/export")
    public ResponseEntity<byte[]> export(@RequestBody(required = false) ExportRequest request) throws IOException {
        CvnProfile profile = request != null ? request.profile() : null;
        List<CvnAnalyzedItem> items = request != null && request.items() != null ? request.items() : List.of();
        byte[] xlsx = excelExporter.export(profile, items);
        return ResponseEntity.ok()
                .contentType(XLSX_MEDIA_TYPE)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"cvn-analisis-pure.xlsx\"")
                .body(xlsx);
    }

    @PostMapping("/export-pure-json")
    public ResponseEntity<Map<String, Object>> exportPureJson(@RequestBody(required = false) ExportRequest request) {
        CvnProfile profile = request != null ? request.profile() : null;
        List<CvnAnalyzedItem> items = request != null && request.items() != null ? request.items() : List.of();
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"egreta-import.json\"")
                .body(purePayloadExporter.buildPureImportBundle(profile, items));
    }
}
