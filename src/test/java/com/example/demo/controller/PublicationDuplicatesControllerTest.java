package com.example.demo.controller;

import com.example.demo.curation.model.PublicationDuplicateDecision;
import com.example.demo.curation.repository.PublicationDuplicateDecisionRepository;
import com.example.demo.curation.service.PublicationDuplicateEngine;
import com.example.demo.service.EgretaApiService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.ServerAddress;
import com.mongodb.ServerCursor;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.ReplaceOptions;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class PublicationDuplicatesControllerTest {

    @Mock
    private MongoTemplate mongoTemplate;

    @Mock
    private PublicationDuplicateDecisionRepository decisionRepository;

    @Mock
    private MongoCollection<Document> researchoutputsCollection;

    @Mock
    private MongoDatabaseFactory mongoDatabaseFactory;

    @Mock
    private MongoDatabase mongoDatabase;

    @Mock
    private FindIterable<Document> findIterable;

    @Mock
    private EgretaApiService egretaApiService;

    private PublicationDuplicateEngine engine;
    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        engine = new PublicationDuplicateEngine();
        PublicationDuplicatesController controller = new PublicationDuplicatesController(
                mongoTemplate,
                decisionRepository,
                engine,
                egretaApiService
        );
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        objectMapper = new ObjectMapper();
    }

    private void stubDatabaseCollection(String expectedDbName) {
        when(mongoTemplate.getMongoDatabaseFactory()).thenReturn(mongoDatabaseFactory);
        when(mongoDatabaseFactory.getMongoDatabase(expectedDbName)).thenReturn(mongoDatabase);
        when(mongoDatabase.getCollection("Researchoutputs")).thenReturn(researchoutputsCollection);
    }

    private void stubResearchoutputsCursor(List<Document> docs) {
        stubResearchoutputsCursor("kraken", docs);
    }

    private void stubResearchoutputsCursor(String expectedDbName, List<Document> docs) {
        stubDatabaseCollection(expectedDbName);
        lenient().when(researchoutputsCollection.find(any(Bson.class))).thenReturn(findIterable);
        lenient().when(researchoutputsCollection.find()).thenReturn(findIterable);
        when(findIterable.projection(any())).thenReturn(findIterable);
        when(findIterable.batchSize(anyInt())).thenReturn(findIterable);
        when(findIterable.iterator()).thenAnswer(inv -> new ListMongoCursor(docs));
    }

    private Document createDoc(String uuid, long pureId, String title, int year, String doi, String workflowStep) {
        Document d = new Document();
        d.put("uuid", uuid);
        d.put("pureId", pureId);
        d.put("title", new Document("value", title));
        d.put("submissionYear", year);
        d.put("typeDiscriminator", "ContributionToJournal");
        d.put("workflow", new Document("step", workflowStep));
        if (doi != null) {
            d.put("electronicVersions", List.of(new Document("doi", doi)));
        }
        d.put("contributors", List.of(new Document("person", new Document("uuid", "person-1"))
                .append("name", new Document("lastName", "Garcia").append("firstName", "Joan"))));
        return d;
    }

    @Test
    void getPairsReturnsDetectedDuplicatesAndRespectsDecisions() throws Exception {
        Document d1 = createDoc("pub-1", 101L, "Deep learning for biomedical imaging", 2024, "10.1016/j.test.2024", "validated");
        d1.put("previousUuids", List.of("pub-old-1"));
        Document d2 = createDoc("pub-2", 102L, "Deep learning for biomedical imaging", 2024, "https://doi.org/10.1016/J.TEST.2024", "approved");
        Document d3 = createDoc("pub-3", 103L, "Completely unrelated chemistry paper", 2024, "10.1000/other", "validated");

        stubResearchoutputsCursor(List.of(d1, d2, d3));
        when(decisionRepository.findAll()).thenReturn(List.of());

        mockMvc.perform(get("/api/pure/duplicates/pairs")
                        .param("desde", "2023")
                        .param("hasta", "2025"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalPairs").value(1))
                .andExpect(jsonPath("$.totalClusters").value(1))
                .andExpect(jsonPath("$.pairs[0].edgeId").value("pub-1|pub-2"))
                .andExpect(jsonPath("$.pairs[0].matchCategory").value("EXACT_IDENTIFIER"))
                .andExpect(jsonPath("$.pairs[0].recommendedMasterUuid").value("pub-1"))
                .andExpect(jsonPath("$.pairs[0].left.previousUuids[0]").value("pub-old-1"))
                .andExpect(jsonPath("$.kpis.exactIdentifier").value(1))
                .andExpect(jsonPath("$.clusters[0].size").value(2));
    }

    @Test
    void getPairsWithTestEnvironmentQueriesKrakenTestDatabase() throws Exception {
        Document d1 = createDoc("pub-t1", 201L, "Test environment duplicate study", 2024, "10.1000/test.env", "validated");
        Document d2 = createDoc("pub-t2", 202L, "Test environment duplicate study", 2024, "10.1000/test.env", "approved");

        stubResearchoutputsCursor("kraken_test", List.of(d1, d2));
        when(decisionRepository.findAll()).thenReturn(List.of());

        mockMvc.perform(get("/api/pure/duplicates/pairs")
                        .param("env", "test")
                        .param("desde", "2023")
                        .param("hasta", "2025"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalPairs").value(1))
                .andExpect(jsonPath("$.filters.env").value("test"));

        verify(mongoDatabaseFactory).getMongoDatabase("kraken_test");
    }

    @Test
    void saveAndDeleteDecisionPersistsCanonicalEdgeId() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("leftUuid", "pub-2");
        body.put("rightUuid", "pub-1");
        body.put("status", "FALSE_POSITIVE");
        body.put("masterUuid", "pub-1");
        body.put("observations", "Not the same article");

        when(decisionRepository.save(any(PublicationDuplicateDecision.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        mockMvc.perform(post("/api/pure/duplicates/decision")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.decision.id").value("pub-1|pub-2"))
                .andExpect(jsonPath("$.decision.status").value("FALSE_POSITIVE"));

        ArgumentCaptor<PublicationDuplicateDecision> captor = ArgumentCaptor.forClass(PublicationDuplicateDecision.class);
        verify(decisionRepository).save(captor.capture());
        PublicationDuplicateDecision saved = captor.getValue();
        assertEquals("pub-1|pub-2", saved.getId());
        assertEquals("pub-1", saved.getLeftUuid());
        assertEquals("pub-2", saved.getRightUuid());
        assertEquals("pub-1", saved.getMasterUuid());
        assertEquals("Not the same article", saved.getObservations());

        mockMvc.perform(delete("/api/pure/duplicates/decision")
                        .param("edgeId", "pub-1|pub-2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        verify(decisionRepository).deleteById("pub-1|pub-2");
    }

    @Test
    void compareReturnsDetailedSideBySideMetadataAndCurrentDecision() throws Exception {
        Document d1 = createDoc("pub-1", 101L, "Deep learning for biomedical imaging", 2024, "10.1016/j.test.2024", "validated");
        d1.put("abstract", new Document("en_GB", "Detailed biomedical study."));
        Document d2 = createDoc("pub-2", 102L, "Deep learning for biomedical imaging", 2024, null, "entryInProgress");

        stubDatabaseCollection("kraken_test");
        when(researchoutputsCollection.find(any(Bson.class))).thenReturn(findIterable);
        when(findIterable.first()).thenReturn(d1).thenReturn(d2);

        PublicationDuplicateDecision existing = new PublicationDuplicateDecision(
                "pub-1", "pub-2", "CONFIRMED_DUPLICATE", "pub-1", "Merge in Pure", new Date()
        );
        when(decisionRepository.findById("pub-1|pub-2")).thenReturn(Optional.of(existing));

        mockMvc.perform(get("/api/pure/duplicates/compare")
                        .param("leftUuid", "pub-1")
                        .param("rightUuid", "pub-2")
                        .param("env", "test"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edgeId").value("pub-1|pub-2"))
                .andExpect(jsonPath("$.left.uuid").value("pub-1"))
                .andExpect(jsonPath("$.right.uuid").value("pub-2"))
                .andExpect(jsonPath("$.left.abstracts.en_GB").value("Detailed biomedical study."))
                .andExpect(jsonPath("$.decision.status").value("CONFIRMED_DUPLICATE"))
                .andExpect(jsonPath("$.decision.masterUuid").value("pub-1"));

        verify(mongoDatabaseFactory).getMongoDatabase("kraken_test");
    }

    @Test
    void compareStillReturnsMasterWithPreviousUuidsWhenMergedSourceIsDeleted() throws Exception {
        Document d1 = createDoc("pub-1", 101L, "Deep learning for biomedical imaging", 2024, "10.1016/j.test.2024", "validated");
        d1.put("previousUuids", List.of("pub-2"));

        stubDatabaseCollection("kraken_test");
        when(researchoutputsCollection.find(any(Bson.class))).thenReturn(findIterable);
        when(findIterable.first()).thenReturn(d1).thenReturn(null);
        when(decisionRepository.findById("pub-1|pub-2")).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/pure/duplicates/compare")
                        .param("leftUuid", "pub-1")
                        .param("rightUuid", "pub-2")
                        .param("env", "test"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edgeId").value("pub-1|pub-2"))
                .andExpect(jsonPath("$.recommendedMasterUuid").value("pub-1"))
                .andExpect(jsonPath("$.left.uuid").value("pub-1"))
                .andExpect(jsonPath("$.left.previousUuids[0]").value("pub-2"))
                .andExpect(jsonPath("$.right.uuid").value("pub-2"))
                .andExpect(jsonPath("$.right.deletedByMerge").value(true));
    }

    @Test
    void asyncJobStartAndStatusCompletesWithResult() throws Exception {
        Document d1 = createDoc("pub-1", 101L, "Catalan linguistics corpus study", 2024, "10.1000/cat.1", "validated");
        Document d2 = createDoc("pub-2", 102L, "Catalan linguistics corpus study", 2024, "10.1000/cat.1", "approved");

        stubResearchoutputsCursor(List.of(d1, d2));
        when(decisionRepository.findAll()).thenReturn(List.of());

        MvcResult startResult = mockMvc.perform(get("/api/pure/duplicates/job/start")
                        .param("allYears", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobId").isNotEmpty())
                .andReturn();

        JsonNode startJson = objectMapper.readTree(startResult.getResponse().getContentAsString());
        String jobId = startJson.get("jobId").asText();

        JsonNode statusJson = null;
        for (int i = 0; i < 60; i++) {
            MvcResult stResult = mockMvc.perform(get("/api/pure/duplicates/job/status")
                            .param("jobId", jobId))
                    .andExpect(status().isOk())
                    .andReturn();
            statusJson = objectMapper.readTree(stResult.getResponse().getContentAsString());
            String st = statusJson.get("status").asText();
            if ("done".equals(st) || "error".equals(st)) {
                break;
            }
            Thread.sleep(25);
        }

        assertNotNull(statusJson);
        assertEquals("done", statusJson.get("status").asText());
        assertEquals(100, statusJson.get("progress").asInt());
        assertEquals(1, statusJson.get("result").get("totalPairs").asInt());
    }

    @Test
    @SuppressWarnings("unchecked")
    void mergePublicationsCombinesMetadataSavesPreviousUuidsRemovesSourceAndMarksResolved() throws Exception {
        Document master = createDoc("pub-1", 101L, "Deep learning for biomedical imaging", 2024, "10.1016/j.test.2024", "validated");
        Document source = createDoc("pub-2", 102L, "Deep learning for biomedical imaging", 2024, null, "approved");
        source.put("abstract", new Document("ca_ES", "Resum en català"));
        source.put("previousUuids", List.of("pub-0"));

        stubDatabaseCollection("kraken_test");
        FindIterable<Document> masterFind = mock(FindIterable.class);
        FindIterable<Document> sourcesFind = mock(FindIterable.class);
        when(researchoutputsCollection.find(any(Bson.class))).thenReturn(masterFind).thenReturn(sourcesFind);
        when(masterFind.first()).thenReturn(master);
        when(sourcesFind.into(anyList())).thenAnswer(inv -> {
            List<Document> target = inv.getArgument(0);
            target.add(source);
            return target;
        });

        when(egretaApiService.syncResearchOutputToEgreta(eq("pub-1"), any(Document.class), eq("test"))).thenReturn(null);
        when(egretaApiService.deleteResearchOutputFromEgreta("pub-2", "test")).thenReturn(null);
        when(decisionRepository.save(any(PublicationDuplicateDecision.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("masterUuid", "pub-1");
        body.put("sourceUuids", List.of("pub-2"));
        body.put("egreta", true);
        body.put("env", "test");

        mockMvc.perform(post("/api/pure/duplicates/merge")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.merged").value(true))
                .andExpect(jsonPath("$.masterUuid").value("pub-1"))
                .andExpect(jsonPath("$.database").value("kraken_test"))
                .andExpect(jsonPath("$.removedUuids[0]").value("pub-2"))
                .andExpect(jsonPath("$.previousUuids[0]").value("pub-2"))
                .andExpect(jsonPath("$.previousUuids[1]").value("pub-0"));

        verify(mongoDatabaseFactory).getMongoDatabase("kraken_test");
        verify(egretaApiService).syncResearchOutputToEgreta(eq("pub-1"), any(Document.class), eq("test"));
        verify(egretaApiService).deleteResearchOutputFromEgreta("pub-2", "test");

        ArgumentCaptor<Document> savedDocCaptor = ArgumentCaptor.forClass(Document.class);
        verify(researchoutputsCollection).replaceOne(any(Bson.class), savedDocCaptor.capture(), any(ReplaceOptions.class));
        Document savedMaster = savedDocCaptor.getValue();
        assertEquals(List.of("pub-2", "pub-0"), savedMaster.getList("previousUuids", String.class));
        assertEquals("Resum en català", savedMaster.get("abstract", Document.class).getString("ca_ES"));

        verify(researchoutputsCollection).deleteMany(any(Bson.class));

        ArgumentCaptor<PublicationDuplicateDecision> decCaptor = ArgumentCaptor.forClass(PublicationDuplicateDecision.class);
        verify(decisionRepository).save(decCaptor.capture());
        assertEquals("RESOLVED", decCaptor.getValue().getStatus());
        assertEquals("pub-1", decCaptor.getValue().getMasterUuid());
    }

    @Test
    @SuppressWarnings("unchecked")
    void mergePublicationsAbortsDeleteWhenEgretaPutFails() throws Exception {
        Document master = createDoc("pub-1", 101L, "Deep learning for biomedical imaging", 2024, "10.1016/j.test.2024", "validated");
        Document source = createDoc("pub-2", 102L, "Deep learning for biomedical imaging", 2024, null, "approved");

        stubDatabaseCollection("kraken");
        FindIterable<Document> masterFind = mock(FindIterable.class);
        FindIterable<Document> sourcesFind = mock(FindIterable.class);
        when(researchoutputsCollection.find(any(Bson.class))).thenReturn(masterFind).thenReturn(sourcesFind);
        when(masterFind.first()).thenReturn(master);
        when(sourcesFind.into(anyList())).thenAnswer(inv -> {
            List<Document> target = inv.getArgument(0);
            target.add(source);
            return target;
        });
        when(egretaApiService.syncResearchOutputToEgreta(eq("pub-1"), any(Document.class), eq("prod")))
                .thenReturn("Error de validacio 400");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("masterUuid", "pub-1");
        body.put("sourceUuids", List.of("pub-2"));
        body.put("egreta", true);
        body.put("env", "prod");

        mockMvc.perform(post("/api/pure/duplicates/merge")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.merged").value(false))
                .andExpect(jsonPath("$.reason").value("egreta-put-failed"));

        verify(mongoDatabaseFactory).getMongoDatabase("kraken");
        verify(egretaApiService, never()).deleteResearchOutputFromEgreta(anyString(), anyString());
        verify(researchoutputsCollection, never()).deleteMany(any(Bson.class));
        verify(researchoutputsCollection, never()).replaceOne(any(Bson.class), any(Document.class), any(ReplaceOptions.class));
    }

    private static final class ListMongoCursor implements MongoCursor<Document> {
        private final Iterator<Document> delegate;

        private ListMongoCursor(List<Document> docs) {
            this.delegate = docs.iterator();
        }

        @Override
        public void close() {}

        @Override
        public boolean hasNext() {
            return delegate.hasNext();
        }

        @Override
        public Document next() {
            return delegate.next();
        }

        @Override
        public int available() {
            return 0;
        }

        @Override
        public Document tryNext() {
            return delegate.hasNext() ? delegate.next() : null;
        }

        @Override
        public ServerCursor getServerCursor() {
            return null;
        }

        @Override
        public ServerAddress getServerAddress() {
            return new ServerAddress();
        }
    }
}
