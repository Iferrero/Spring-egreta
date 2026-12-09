package com.example.demo.cvn;

import com.example.demo.cvn.controller.CvnController;
import com.example.demo.cvn.duplicate.CvnDuplicateDetector;
import com.example.demo.cvn.duplicate.CvnVllmVerifier;
import com.example.demo.cvn.export.CvnExcelExporter;
import com.example.demo.cvn.extractor.CvnXmlExtractor;
import com.example.demo.cvn.model.CvnAnalyzedItem;
import com.example.demo.cvn.model.CvnExtractionResult;
import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.CvnProfile;
import com.example.demo.cvn.model.DuplicateStatus;
import com.example.demo.cvn.model.ExtractionSource;
import com.example.demo.cvn.model.ParsedCvn;
import com.example.demo.cvn.model.PureEntityType;
import com.example.demo.cvn.model.VllmVerificationResult;
import com.example.demo.cvn.parser.CvnXmlParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CvnControllerTest {

    private CvnXmlExtractor extractor;
    private CvnXmlParser parser;
    private CvnDuplicateDetector detector;
    private CvnVllmVerifier vllmVerifier;
    private CvnExcelExporter excelExporter;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        extractor = mock(CvnXmlExtractor.class);
        parser = mock(CvnXmlParser.class);
        detector = mock(CvnDuplicateDetector.class);
        vllmVerifier = mock(CvnVllmVerifier.class);
        excelExporter = mock(CvnExcelExporter.class);

        CvnController controller = new CvnController(extractor, parser, detector, vllmVerifier, excelExporter);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void analyzeReturns200WithSummaryAndItems() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "cvn.xml", "application/xml", "<CVN/>".getBytes(StandardCharsets.UTF_8));
        when(extractor.extract(any(), anyString())).thenReturn(new CvnExtractionResult(ExtractionSource.DIRECT_XML, "<CVN/>", List.of()));
        CvnProfile profile = new CvnProfile("Relmu Gedda", "Relmu", "Gedda", "0000-0002-9747-3220", "UAB", "Profesor", null);
        CvnItem item = new CvnItem("1", "060.010.010.000", "Publicaciones", "Paper", List.of(), "2025", 2025, Map.of(), null, null, null, null, Map.of());
        when(parser.parse("<CVN/>")).thenReturn(new ParsedCvn(profile, List.of(item)));
        when(detector.resolvePersonUuid(any())).thenReturn("p-1");
        when(detector.detect(any(), any(), anyString(), anyBoolean(), any())).thenReturn(List.of(
                new CvnAnalyzedItem(item, PureEntityType.RESEARCH_OUTPUT, "article", true, "OK", DuplicateStatus.NEW, List.of())
        ));

        mockMvc.perform(multipart("/api/cvn/analyze").file(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.profile.egretaPersonUuid").value("p-1"));
    }

    @Test
    void analyzeReturns422WhenPdfHasNoXml() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "plain.pdf", "application/pdf", new byte[]{1, 2, 3});
        when(extractor.extract(any(), anyString())).thenReturn(
                new CvnExtractionResult(ExtractionSource.NOT_FOUND, null, List.of("EmbeddedFiles name tree: absent"))
        );

        mockMvc.perform(multipart("/api/cvn/analyze").file(file))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.diagnostics[0]").value("EmbeddedFiles name tree: absent"));
    }

    @Test
    void verifyDuplicateReturnsVllmVerdict() throws Exception {
        when(vllmVerifier.verify(any(), any())).thenReturn(new VllmVerificationResult("SAME_ENTITY", 0.9, "Match", false));

        String body = """
                {
                  "item": {"itemId":"1","cvnSectionCode":"060.010.010.000","cvnSectionName":"Pub","title":"T","authors":[],"date":"2025","year":2025,"identifiers":{},"rawFields":{}},
                  "candidates": [{"uuid":"u1","title":"T","pureType":"RESEARCH_OUTPUT","year":2025,"matchScore":0.85,"matchReasons":["Title"],"source":"MONGODB"}]
                }
                """;
        mockMvc.perform(post("/api/cvn/verify-duplicate").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verdict").value("SAME_ENTITY"));
    }

    @Test
    void exportReturnsXlsxAttachment() throws Exception {
        when(excelExporter.export(any(), any())).thenReturn(new byte[]{80, 75, 3, 4});
        mockMvc.perform(post("/api/cvn/export").contentType(MediaType.APPLICATION_JSON).content("{\"items\":[]}"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
    }

    @Test
    void analyzeReturns422WhenXmlParserThrowsCvnParseException() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "bad.xml", "application/xml", "<bad".getBytes(StandardCharsets.UTF_8));
        when(extractor.extract(any(), anyString())).thenReturn(new CvnExtractionResult(ExtractionSource.DIRECT_XML, "<bad", List.of()));
        when(parser.parse("<bad")).thenThrow(new com.example.demo.cvn.parser.CvnParseException("Malformed"));

        mockMvc.perform(multipart("/api/cvn/analyze").file(file))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void verifyAndExportAcceptEmptyBodyWithout400() throws Exception {
        mockMvc.perform(post("/api/cvn/verify-duplicate").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verdict").value("UNCERTAIN"));

        when(excelExporter.export(any(), any())).thenReturn(new byte[]{80, 75, 3, 4});
        mockMvc.perform(post("/api/cvn/export").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());
    }

    @Test
    void suggestFitReturnsVllmSuggestion() throws Exception {
        when(vllmVerifier.suggestPureFit(any())).thenReturn(
                new com.example.demo.cvn.model.VllmFitSuggestion("ACTIVITY", "course", true, 0.85, "Encaja en Activity", false)
        );
        String body = """
                {
                  "item": {"itemId":"9","cvnSectionCode":"020.060.000.000","cvnSectionName":"Formación","title":"Curso IA","authors":[],"date":"2026","year":2026,"identifiers":{},"rawFields":{}}
                }
                """;
        mockMvc.perform(post("/api/cvn/suggest-fit").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.suggestedPureType").value("ACTIVITY"))
                .andExpect(jsonPath("$.fitsInEgreta").value(true));
    }

    @Test
    void codeLabelsReturnsSectionsAndFieldsDictionaries() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/cvn/code-labels"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sections['060.010.010.000']").exists())
                .andExpect(jsonPath("$.fields['060.010.010.010']").exists());
    }

    @Test
    void exportPureJsonReturnsPureImportBundle() throws Exception {
        mockMvc.perform(post("/api/cvn/export-pure-json").contentType(MediaType.APPLICATION_JSON).content("{\"items\":[]}"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.researchOutputs").isArray())
                .andExpect(jsonPath("$.activities").isArray())
                .andExpect(jsonPath("$.prizes").isArray());
    }
}
