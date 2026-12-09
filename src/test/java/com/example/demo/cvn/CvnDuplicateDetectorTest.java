package com.example.demo.cvn;

import com.example.demo.cvn.duplicate.CvnDuplicateDetector;
import com.example.demo.cvn.duplicate.PureApiClient;
import com.example.demo.cvn.mapper.CvnPureMapper;
import com.example.demo.cvn.model.CvnAnalyzedItem;
import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.CvnProfile;
import com.example.demo.cvn.model.DuplicateStatus;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CvnDuplicateDetectorTest {

    private MongoTemplate mongoTemplate;
    private PureApiClient pureApiClient;
    private CvnDuplicateDetector detector;

    private MongoCollection<Document> personsCol;
    private MongoCollection<Document> researchOutputsCol;
    private MongoCollection<Document> awardsCol;
    private MongoCollection<Document> applicationsCol;
    private MongoCollection<Document> activitiesCol;
    private MongoCollection<Document> thesesCol;
    private MongoCollection<Document> projectsCol;
    private MongoCollection<Document> prizesCol;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        mongoTemplate = mock(MongoTemplate.class);
        pureApiClient = mock(PureApiClient.class);
        personsCol = mock(MongoCollection.class);
        researchOutputsCol = mock(MongoCollection.class);
        awardsCol = mock(MongoCollection.class);
        applicationsCol = mock(MongoCollection.class);
        activitiesCol = mock(MongoCollection.class);
        thesesCol = mock(MongoCollection.class);
        projectsCol = mock(MongoCollection.class);
        prizesCol = mock(MongoCollection.class);

        when(mongoTemplate.getCollection("Persons")).thenReturn(personsCol);
        when(mongoTemplate.getCollection("Researchoutputs")).thenReturn(researchOutputsCol);
        when(mongoTemplate.getCollection("Awards")).thenReturn(awardsCol);
        when(mongoTemplate.getCollection("Applications")).thenReturn(applicationsCol);
        when(mongoTemplate.getCollection("Activities")).thenReturn(activitiesCol);
        when(mongoTemplate.getCollection("StudentTheses")).thenReturn(thesesCol);
        when(mongoTemplate.getCollection("Projects")).thenReturn(projectsCol);
        when(mongoTemplate.getCollection("Prizes")).thenReturn(prizesCol);

        stubEmpty(personsCol);
        stubEmpty(researchOutputsCol);
        stubEmpty(awardsCol);
        stubEmpty(applicationsCol);
        stubEmpty(activitiesCol);
        stubEmpty(thesesCol);
        stubEmpty(projectsCol);
        stubEmpty(prizesCol);

        detector = new CvnDuplicateDetector(mongoTemplate, pureApiClient, new CvnPureMapper());
    }

    @SuppressWarnings("unchecked")
    private void stubEmpty(MongoCollection<Document> col) {
        FindIterable<Document> fi = mock(FindIterable.class);
        when(col.find(any(Bson.class))).thenReturn(fi);
        when(col.find()).thenReturn(fi);
        when(fi.limit(any(Integer.class))).thenReturn(fi);
        when(fi.into(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @SuppressWarnings("unchecked")
    private void stubDocs(MongoCollection<Document> col, List<Document> docs) {
        FindIterable<Document> fi = mock(FindIterable.class);
        when(col.find(any(Bson.class))).thenReturn(fi);
        when(col.find()).thenReturn(fi);
        when(fi.limit(any(Integer.class))).thenReturn(fi);
        when(fi.into(any())).thenAnswer(inv -> {
            List<Document> target = inv.getArgument(0);
            target.addAll(docs);
            return target;
        });
    }

    @Test
    void matchesExactDoiInResearchoutputs() {
        Document ro = new Document("uuid", "ro-uuid-1")
                .append("title", new Document("value", "Predicting university dropout"))
                .append("electronicVersions", List.of(new Document("doi", "10.14201/eks.31711")))
                .append("publicationStatuses", List.of(new Document("publicationDate", new Document("year", 2025))));
        stubDocs(researchOutputsCol, List.of(ro));

        CvnItem item = new CvnItem("1", "060.010.010.000", "Publicaciones", "Different title",
                List.of(), "2025", 2025, Map.of("doi", "10.14201/eks.31711"), null, null, null, null, Map.of());
        CvnProfile profile = new CvnProfile("Relmu Gedda", "Relmu", "Gedda", "0000-0002-9747-3220", null, null, null);

        List<CvnAnalyzedItem> results = detector.detect(profile, List.of(item), "prod", false, new ArrayList<>());
        assertThat(results).hasSize(1);
        assertThat(results.get(0).duplicateStatus()).isEqualTo(DuplicateStatus.LIKELY_IN_EGRETA);
        assertThat(results.get(0).candidates()).extracting("uuid").containsExactly("ro-uuid-1");
    }

    @Test
    void matchesNormalizedAccentedTitleAndHandlesMissingOrcidAndYear() {
        Document ro = new Document("uuid", "ro-uuid-2")
                .append("title", new Document("value", "analisis bci neurofeedback"))
                .append("publicationStatuses", List.of(new Document("publicationDate", new Document("year", 2024))));
        stubDocs(researchOutputsCol, List.of(ro));

        CvnItem item = new CvnItem("2", "060.010.010.000", "Publicaciones", "Análisis: BCI & Neurofeedback!",
                List.of(), null, null, Map.of(), null, null, null, null, Map.of());
        CvnProfile profile = new CvnProfile("Ana Martin", "Ana", "Martin", null, null, null, null);

        List<CvnAnalyzedItem> results = detector.detect(profile, List.of(item), "prod", false, new ArrayList<>());
        assertThat(results.get(0).duplicateStatus()).isEqualTo(DuplicateStatus.LIKELY_IN_EGRETA);
    }

    @Test
    void marksProfileOnlyAsNotApplicable() {
        CvnItem item = new CvnItem("3", "020.010.010.000", "Formación", "Doctorado",
                List.of(), "2026", 2026, Map.of(), null, null, null, null, Map.of());
        CvnProfile profile = new CvnProfile("Ana Martin", "Ana", "Martin", null, null, null, null);

        List<CvnAnalyzedItem> results = detector.detect(profile, List.of(item), "prod", false, new ArrayList<>());
        assertThat(results.get(0).duplicateStatus()).isEqualTo(DuplicateStatus.NOT_APPLICABLE);
    }

    @Test
    void degradesGracefullyWhenPureApiThrows() {
        when(pureApiClient.searchCandidates(any(), any(), any(), any()))
                .thenThrow(new RuntimeException("Pure timeout"));

        CvnItem item = new CvnItem("4", "060.030.050.000", "Premios", "Premio Extraordinario",
                List.of(), "2026", 2026, Map.of(), null, null, null, null, Map.of());
        CvnProfile profile = new CvnProfile("Ana Martin", "Ana", "Martin", null, null, null, null);
        List<String> warnings = new ArrayList<>();

        List<CvnAnalyzedItem> results = detector.detect(profile, List.of(item), "prod", true, warnings);
        assertThat(results).hasSize(1);
        assertThat(results.get(0).duplicateStatus()).isEqualTo(DuplicateStatus.NEW);
        assertThat(warnings).anyMatch(w -> w.contains("Pure"));
    }

    @Test
    void matchesAwardsLocaleTitleAndActivitiesNameAndConflictingYearDemotesLikely() {
        Document award = new Document("uuid", "aw-1")
                .append("title", new Document("es_ES", "Beca ANID Doctorado"))
                .append("awardDate", new Document("year", 2020));
        stubDocs(awardsCol, List.of(award));

        Document act = new Document("uuid", "act-1")
                .append("name", new Document("en_GB", "Seminario de Sociologia"))
                .append("period", new Document("startDate", new Document("year", 2022)));
        stubDocs(activitiesCol, List.of(act));

        Document ro = new Document("uuid", "ro-conflict")
                .append("title", new Document("value", "Exact Same Title"))
                .append("publicationStatuses", List.of(new Document("publicationDate", new Document("year", 2019))));
        stubDocs(researchOutputsCol, List.of(ro));

        CvnItem awardItem = new CvnItem("a1", "060.030.010.000", "Becas", "Beca ANID Doctorado",
                List.of(), "2020", 2020, Map.of(), null, null, null, null, Map.of());
        CvnItem actItem = new CvnItem("a2", "060.010.030.000", "Seminarios", "Seminario de Sociologia",
                List.of(), "2022", 2022, Map.of(), null, null, null, null, Map.of());
        CvnItem conflictItem = new CvnItem("a3", "060.010.010.000", "Pub", "Exact Same Title",
                List.of(), "2025", 2025, Map.of(), null, null, null, null, Map.of());

        List<CvnAnalyzedItem> res = detector.detect(null, List.of(awardItem, actItem, conflictItem), "prod", false, new ArrayList<>());
        assertThat(res.get(0).duplicateStatus()).isEqualTo(DuplicateStatus.LIKELY_IN_EGRETA);
        assertThat(res.get(1).duplicateStatus()).isEqualTo(DuplicateStatus.LIKELY_IN_EGRETA);
        assertThat(res.get(2).duplicateStatus()).isEqualTo(DuplicateStatus.POSSIBLE_DUPLICATE);
    }

    @Test
    void shortCircuitsPureApiAfterFirstFailureAndHandlesMongoException() {
        when(pureApiClient.searchCandidates(any(), any(), any(), any()))
                .thenThrow(new RuntimeException("Pure down"));
        when(mongoTemplate.getCollection("Prizes")).thenThrow(new RuntimeException("Mongo down"));

        CvnItem p1 = new CvnItem("p1", "060.030.050.000", "Premios", "Premio 1", List.of(), "2025", 2025, Map.of(), null, null, null, null, Map.of());
        CvnItem p2 = new CvnItem("p2", "060.030.050.000", "Premios", "Premio 2", List.of(), "2025", 2025, Map.of(), null, null, null, null, Map.of());
        List<String> warnings = new ArrayList<>();

        List<CvnAnalyzedItem> res = detector.detect(null, List.of(p1, p2), "prod", true, warnings);
        assertThat(res).hasSize(2);
        org.mockito.Mockito.verify(pureApiClient, org.mockito.Mockito.times(1)).searchCandidates(any(), any(), any(), any());
        assertThat(warnings).anyMatch(w -> w.contains("MongoDB"));
    }
}
