# CVN Analyzer & Egreta Duplicate Detector Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build an internal Kraken module that extracts CVN-XML from FECYT CVN PDFs (or direct XML uploads), maps every item to its target Pure entity type, detects potential duplicates in Egreta (MongoDB + Pure REST API + on-demand vLLM), and exports selected items to JSON/Excel.

**Architecture:** Self-contained `com.example.demo.cvn` backend package in `Spring-egreta` using Apache PDFBox for dual PDF extraction (`/EmbeddedFiles` + XMP `PDMetadata`), Java DOM with XXE hardening for CVN-XML parsing, deterministic two-layer duplicate detection (MongoDB collections first, optional live Pure REST API), on-demand vLLM verification reusing `app.vllm.*` properties, and a `src/main/webapp/cvn-analyzer.html` + `cvn-analyzer.js` UI styled with `uab-theme.css`.

**Tech Stack:** Java 21, Spring Boot 4.1.2, Apache PDFBox, Apache POI, MongoDB (`MongoTemplate`), Spring `WebClient`, JUnit 5 + Mockito + MockMvc, Vanilla JS + `uab-theme.css`.

**Spec:** [2026-12-04-cvn-analyzer-design.md](file:///c:/Users/1000788/OneDrive%20-%20UAB/Documentos/GitHub/Spring-egreta/docs/superpowers/specs/2026-12-04-cvn-analyzer-design.md)

## Global Constraints

- Runs inside Kraken (`Spring-egreta`, Java 21, Spring Boot 4.1.2) on the UAB internal network.
- XML parsing must disable DOCTYPE and external entities (`disallow-doctype-decl=true`) to prevent XXE.
- PDF without embedded XML must return HTTP `422 Unprocessable Entity` with diagnostic details (attachment names / XMP presence), never a raw 500 stacktrace.
- Pure REST API (`https://egreta.uab.cat/ws/api/` for `prod`, `https://egretat.uab.cat/ws/api/` for `test`) and vLLM (`app.vllm.*`) failures/timeouts must degrade gracefully without breaking deterministic MongoDB analysis.
- Duplicate thresholds: `LIKELY_IN_EGRETA` (exact identifier or title similarity `>= 0.90` + matching year), `POSSIBLE_DUPLICATE` (`0.70–0.89` or partial match), `NEW` (`< 0.70`), `NOT_APPLICABLE` (`PROFILE_ONLY`).

## Review Focus

- **Plain/scanned PDF with no embedded XML**: `CvnXmlExtractor` returns `NOT_FOUND` with attachment/XMP diagnostics and `CvnController` returns `422` cleanly. (Pinned in Task 1 & Task 6)
- **XXE / malformed XML payload**: `CvnXmlParser` rejects DOCTYPE/external entities and throws a controlled `CvnParseException` mapped to `422`. (Pinned in Task 2)
- **Missing ORCID, missing year, or empty identifiers in CVN items**: `CvnDuplicateDetector` falls back to normalized name lookup in `Persons` and title-only matching without `NullPointerException`. (Pinned in Task 4)
- **Pure API or vLLM unreachable / timeout**: `CvnDuplicateDetector` records a warning and keeps MongoDB results; `CvnVllmVerifier` returns `UNCERTAIN` with `vllmUnavailable=true`. (Pinned in Task 4 & Task 5)
- **Accents, punctuation, and case differences in titles**: Title normalization strips diacritics and punctuation so Egreta records still match. (Pinned in Task 4)

---

### Task 1: Domain Models & `CvnXmlExtractor`

**Files:**
- Create: `src/main/java/com/example/demo/cvn/model/ExtractionSource.java`
- Create: `src/main/java/com/example/demo/cvn/model/CvnExtractionResult.java`
- Create: `src/main/java/com/example/demo/cvn/model/PureEntityType.java`
- Create: `src/main/java/com/example/demo/cvn/model/DuplicateStatus.java`
- Create: `src/main/java/com/example/demo/cvn/model/CvnProfile.java`
- Create: `src/main/java/com/example/demo/cvn/model/CvnItem.java`
- Create: `src/main/java/com/example/demo/cvn/model/DuplicateCandidate.java`
- Create: `src/main/java/com/example/demo/cvn/model/CvnAnalyzedItem.java`
- Create: `src/main/java/com/example/demo/cvn/model/CvnAnalysisResponse.java`
- Create: `src/main/java/com/example/demo/cvn/model/VllmVerificationResult.java`
- Create: `src/main/java/com/example/demo/cvn/extractor/CvnXmlExtractor.java`
- Test: `src/test/java/com/example/demo/cvn/CvnXmlExtractorTest.java`

**Interfaces:**
- Produces:
  - `ExtractionSource`: `EMBEDDED_FILE`, `XMP_METADATA`, `DIRECT_XML`, `NOT_FOUND`
  - `CvnExtractionResult(ExtractionSource source, String xmlContent, List<String> diagnostics)`
  - `CvnXmlExtractor.extract(byte[] content, String filename) -> CvnExtractionResult`
  - `PureEntityType`: `RESEARCH_OUTPUT`, `PROJECT`, `ACTIVITY`, `PRIZE`, `AWARD`, `STUDENT_THESIS`, `PROFILE_ONLY`
  - `DuplicateStatus`: `NEW`, `POSSIBLE_DUPLICATE`, `LIKELY_IN_EGRETA`, `NOT_APPLICABLE`

- [ ] **Step 1: Write the failing test `CvnXmlExtractorTest`**

```java
package com.example.demo.cvn;

import com.example.demo.cvn.extractor.CvnXmlExtractor;
import com.example.demo.cvn.model.CvnExtractionResult;
import com.example.demo.cvn.model.ExtractionSource;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CvnXmlExtractorTest {

    private final CvnXmlExtractor extractor = new CvnXmlExtractor();

    @Test
    void extractsDirectXml() {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><cvn:CVN xmlns:cvn=\"http://codes.fecyt.es/cvn\"/>";
        CvnExtractionResult res = extractor.extract(xml.getBytes(StandardCharsets.UTF_8), "cvn.xml");
        assertThat(res.source()).isEqualTo(ExtractionSource.DIRECT_XML);
        assertThat(res.xmlContent()).contains("<cvn:CVN");
    }

    @Test
    void extractsFromPdfEmbeddedFiles() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><CVN><Item/></CVN>";
        byte[] pdfBytes = createPdfWithEmbeddedXml("cvn.xml", xml);
        CvnExtractionResult res = extractor.extract(pdfBytes, "cvn.pdf");
        assertThat(res.source()).isEqualTo(ExtractionSource.EMBEDDED_FILE);
        assertThat(res.xmlContent()).contains("<CVN><Item/></CVN>");
    }

    @Test
    void extractsFromPdfXmpMetadata() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><CVN><Meta/></CVN>";
        byte[] pdfBytes = createPdfWithXmp(xml);
        CvnExtractionResult res = extractor.extract(pdfBytes, "cvn.pdf");
        assertThat(res.source()).isEqualTo(ExtractionSource.XMP_METADATA);
        assertThat(res.xmlContent()).contains("<Meta/>");
    }

    @Test
    void returnsNotFoundWithDiagnosticsForPlainPdf() throws Exception {
        byte[] pdfBytes;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            doc.save(out);
            pdfBytes = out.toByteArray();
        }
        CvnExtractionResult res = extractor.extract(pdfBytes, "plain.pdf");
        assertThat(res.source()).isEqualTo(ExtractionSource.NOT_FOUND);
        assertThat(res.xmlContent()).isNull();
        assertThat(res.diagnostics()).isNotEmpty();
    }
    // helpers createPdfWithEmbeddedXml / createPdfWithXmp in test class
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=CvnXmlExtractorTest`
Expected: FAIL with compilation error (`CvnXmlExtractor` does not exist).

- [ ] **Step 3: Create the CVN model records/enums and `CvnXmlExtractor`**

Create the enums and Java records in `src/main/java/com/example/demo/cvn/model/` and implement `CvnXmlExtractor.extract(byte[] content, String filename)` using `Loader.loadPDF(content)` to inspect `PDDocumentNameDictionary.getEmbeddedFiles()`, page `PDAnnotationFileAttachment` entries, and catalog `PDMetadata` streams.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\mvnw.cmd test -Dtest=CvnXmlExtractorTest`
Expected: PASS (4 tests).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/demo/cvn/model/ src/main/java/com/example/demo/cvn/extractor/ src/test/java/com/example/demo/cvn/CvnXmlExtractorTest.java
git commit -m "feat(cvn): add domain models and dual PDF/XML extractor"
```

---

### Task 2: `CvnXmlParser`

**Files:**
- Create: `src/main/java/com/example/demo/cvn/parser/CvnParseException.java`
- Create: `src/main/java/com/example/demo/cvn/parser/CvnXmlParser.java`
- Test: `src/test/java/com/example/demo/cvn/CvnXmlParserTest.java`

**Interfaces:**
- Consumes: `CvnProfile`, `CvnItem`
- Produces:
  - `ParsedCvn(CvnProfile profile, List<CvnItem> items)` (record inside `com.example.demo.cvn.model`)
  - `CvnXmlParser.parse(String xmlContent) -> ParsedCvn` (throws `CvnParseException`)

- [ ] **Step 1: Write the failing test `CvnXmlParserTest`**

Test parsing a representative FECYT CVN-XML fixture containing researcher profile (name + ORCID), a journal article with DOI, a conference contribution, a competitive R&D project with amount, a teaching seminar, and a fellowship/prize, plus asserting that a `<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>` payload throws `CvnParseException`.

- [ ] **Step 2: Run test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=CvnXmlParserTest`
Expected: FAIL with compilation error (`CvnXmlParser` does not exist).

- [ ] **Step 3: Implement `CvnXmlParser.parse(String xmlContent)` and `CvnParseException`**

Configure `DocumentBuilderFactory` with `http://apache.org/xml/features/disallow-doctype-decl=true`, external entities disabled, and namespace awareness enabled. Extract FECYT CVN beans/sections (both standard `CvnRootBean` / `CvnItemBean` codes like `060.010.010.000` and generic `<CvnItem>` / `<Item>` structures), populating `CvnProfile` and `List<CvnItem>` with `rawFields`.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\mvnw.cmd test -Dtest=CvnXmlParserTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/demo/cvn/model/ src/main/java/com/example/demo/cvn/parser/ src/test/java/com/example/demo/cvn/CvnXmlParserTest.java
git commit -m "feat(cvn): add XXE-safe CVN-XML parser"
```

---

### Task 3: `CvnPureMapper`

**Files:**
- Create: `src/main/java/com/example/demo/cvn/mapper/PureMappingResult.java`
- Create: `src/main/java/com/example/demo/cvn/mapper/CvnPureMapper.java`
- Test: `src/test/java/com/example/demo/cvn/CvnPureMapperTest.java`

**Interfaces:**
- Consumes: `CvnItem`, `PureEntityType`
- Produces:
  - `PureMappingResult(PureEntityType pureType, String suggestedSubtype, boolean loadable, String mappingReason)`
  - `CvnPureMapper.map(CvnItem item) -> PureMappingResult`

- [ ] **Step 1: Write the failing test `CvnPureMapperTest`**

Assert mappings for:
- Journal article (`060.010.010.000`) → `RESEARCH_OUTPUT`, `loadable=true`
- Competitive R&D project (`050.020.010.000`) → `PROJECT`, `loadable=true`
- Unpublished conference / seminar / scientific society (`060.010.020.000` / `030.040.000.000` / `060.030.020.000`) → `ACTIVITY`, `loadable=true`
- Prize (`060.030.010.000`) → `PRIZE`, `loadable=true`
- Fellowship/grant (`060.030.030.000`) → `AWARD`, `loadable=true`
- Languages / regulated degree (`020.*`) → `PROFILE_ONLY`, `loadable=false`

- [ ] **Step 2: Run test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=CvnPureMapperTest`
Expected: FAIL with compilation error.

- [ ] **Step 3: Implement `CvnPureMapper.map(CvnItem item)`**

Use a declarative rule table matching `cvnSectionCode` prefixes and keyword/type fallbacks on `cvnSectionName` and `rawFields`.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\mvnw.cmd test -Dtest=CvnPureMapperTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/demo/cvn/mapper/ src/test/java/com/example/demo/cvn/CvnPureMapperTest.java
git commit -m "feat(cvn): add declarative CVN-to-Pure entity mapper"
```

---

### Task 4: `CvnDuplicateDetector`

**Files:**
- Create: `src/main/java/com/example/demo/cvn/duplicate/PureApiClient.java`
- Create: `src/main/java/com/example/demo/cvn/duplicate/CvnDuplicateDetector.java`
- Test: `src/test/java/com/example/demo/cvn/CvnDuplicateDetectorTest.java`

**Interfaces:**
- Consumes: `CvnProfile`, `CvnItem`, `PureMappingResult`, `PureEntityType`, `DuplicateStatus`, `DuplicateCandidate`, `CvnAnalyzedItem`
- Produces:
  - `PureApiClient.searchCandidates(PureEntityType type, CvnItem item, String personUuid, String env) -> List<DuplicateCandidate>`
  - `CvnDuplicateDetector.detect(CvnProfile profile, List<CvnItem> items, String env, boolean livePureCheck, List<String> warningsOut) -> List<CvnAnalyzedItem>`

- [ ] **Step 1: Write the failing test `CvnDuplicateDetectorTest`**

Using Mockito for `MongoTemplate` and `PureApiClient`, test:
1. Exact DOI match in `Researchoutputs` → `LIKELY_IN_EGRETA` with candidate UUID.
2. Accented/punctuated title match (`"Análisis: BCI & Neurofeedback"` vs `"analisis bci neurofeedback"`) + same year → `LIKELY_IN_EGRETA` or `POSSIBLE_DUPLICATE` per threshold.
3. Missing ORCID and missing year → falls back to normalized name in `Persons` and title-only matching without NPE.
4. `PROFILE_ONLY` item → `NOT_APPLICABLE`.
5. `PureApiClient` throwing `RuntimeException` when `livePureCheck=true` → adds warning to `warningsOut` and still returns MongoDB results.

- [ ] **Step 2: Run test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=CvnDuplicateDetectorTest`
Expected: FAIL with compilation error.

- [ ] **Step 3: Implement `PureApiClient` and `CvnDuplicateDetector`**

- `PureApiClient` uses `WebClient` against `https://egreta.uab.cat/ws/api/` (`prod`) or `https://egretat.uab.cat/ws/api/` (`test`) with configured `egreta54.api.key` / `app.egreta.external-org.api-key` and a short timeout.
- `CvnDuplicateDetector` normalizes titles (NFD diacritic strip, lowercase, punctuation removal), computes token/Jaro-Winkler similarity, queries `Persons`, `Researchoutputs`, `Awards`, `Applications`, `Activities`, `StudentTheses` in MongoDB, and caps candidates at 3 sorted by `matchScore` descending.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\mvnw.cmd test -Dtest=CvnDuplicateDetectorTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/demo/cvn/duplicate/ src/test/java/com/example/demo/cvn/CvnDuplicateDetectorTest.java
git commit -m "feat(cvn): add two-layer Egreta duplicate detector"
```

---

### Task 5: `CvnVllmVerifier` & `CvnExcelExporter`

**Files:**
- Create: `src/main/java/com/example/demo/cvn/duplicate/CvnVllmVerifier.java`
- Create: `src/main/java/com/example/demo/cvn/export/CvnExcelExporter.java`
- Test: `src/test/java/com/example/demo/cvn/CvnVllmAndExportTest.java`

**Interfaces:**
- Consumes: `CvnItem`, `DuplicateCandidate`, `VllmVerificationResult`, `CvnProfile`, `CvnAnalyzedItem`
- Produces:
  - `CvnVllmVerifier.verify(CvnItem item, List<DuplicateCandidate> candidates) -> VllmVerificationResult`
  - `CvnExcelExporter.export(CvnProfile profile, List<CvnAnalyzedItem> items) -> byte[]`

- [ ] **Step 1: Write the failing test `CvnVllmAndExportTest`**

Test:
1. `CvnVllmVerifier` when `enabled=false` or endpoint unreachable → returns `VllmVerificationResult("UNCERTAIN", 0.0, ..., true)`.
2. `CvnVllmVerifier` parsing a valid JSON response from vLLM into `SAME_ENTITY` / `DIFFERENT`.
3. `CvnExcelExporter.export(...)` produces a non-empty `.xlsx` readable with Apache POI `XSSFWorkbook` containing `Resumen` and `Elementos CVN` sheets.

- [ ] **Step 2: Run test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=CvnVllmAndExportTest`
Expected: FAIL with compilation error.

- [ ] **Step 3: Implement `CvnVllmVerifier` and `CvnExcelExporter`**

Reuse `app.vllm.enabled`, `app.vllm.url`, `app.vllm.model`, `app.vllm.api-key`, `app.vllm.timeout-ms` in `CvnVllmVerifier`. Implement `CvnExcelExporter` with Apache POI `XSSFWorkbook`.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\mvnw.cmd test -Dtest=CvnVllmAndExportTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/demo/cvn/duplicate/CvnVllmVerifier.java src/main/java/com/example/demo/cvn/export/CvnExcelExporter.java src/test/java/com/example/demo/cvn/CvnVllmAndExportTest.java
git commit -m "feat(cvn): add on-demand vLLM verifier and Excel exporter"
```

---

### Task 6: `CvnController` & `cvn-analyzer.html` / `cvn-analyzer.js`

**Files:**
- Create: `src/main/java/com/example/demo/cvn/controller/CvnController.java`
- Create: `src/main/webapp/cvn-analyzer.html`
- Create: `src/main/webapp/cvn-analyzer.js`
- Test: `src/test/java/com/example/demo/cvn/CvnControllerTest.java`

**Interfaces:**
- Consumes: `CvnXmlExtractor`, `CvnXmlParser`, `CvnDuplicateDetector`, `CvnVllmVerifier`, `CvnExcelExporter`
- Produces:
  - `POST /api/cvn/analyze` (`file`, `env`, `livePureCheck`) → `200 CvnAnalysisResponse` or `422`
  - `POST /api/cvn/verify-duplicate` → `200 VllmVerificationResult`
  - `POST /api/cvn/export` → `200` `.xlsx` attachment
  - Internal page at `/cvn-analyzer.html`

- [ ] **Step 1: Write the failing test `CvnControllerTest`**

Use `@WebMvcTest(CvnController.class)` (or standalone `MockMvcBuilders.standaloneSetup`) to test:
1. `POST /api/cvn/analyze` with valid XML file → `200 OK` with summary counts and items.
2. `POST /api/cvn/analyze` with `NOT_FOUND` extraction result → `422 Unprocessable Entity` with diagnostics.
3. `POST /api/cvn/verify-duplicate` → `200 OK` returning `VllmVerificationResult`.
4. `POST /api/cvn/export` → `200 OK` with `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`.

- [ ] **Step 2: Run test to verify it fails**

Run: `.\mvnw.cmd test -Dtest=CvnControllerTest`
Expected: FAIL with compilation error.

- [ ] **Step 3: Implement `CvnController`, `cvn-analyzer.html`, and `cvn-analyzer.js`**

- `CvnController` orchestrates extraction, parsing, duplicate detection, summary aggregation, vLLM verification, and Excel export.
- `cvn-analyzer.html` + `cvn-analyzer.js` use `uab-theme.css` and `uab-brand.js` and provide drag-and-drop PDF/XML upload, `prod`/`test` selector, `livePureCheck` toggle, KPI cards, filters, expandable candidate rows, on-demand vLLM check button, and JSON/Excel export buttons.

- [ ] **Step 4: Run full CVN test suite**

Run: `.\mvnw.cmd test -Dtest=Cvn*Test`
Expected: PASS (all CVN test classes green).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/demo/cvn/controller/CvnController.java src/main/webapp/cvn-analyzer.html src/main/webapp/cvn-analyzer.js src/test/java/com/example/demo/cvn/CvnControllerTest.java
git commit -m "feat(cvn): add CvnController endpoints and cvn-analyzer UI"
```
