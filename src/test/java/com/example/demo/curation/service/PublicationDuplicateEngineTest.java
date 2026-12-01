package com.example.demo.curation.service;

import com.example.demo.curation.model.PublicationDuplicateDecision;
import com.example.demo.curation.model.PublicationDuplicateProfile;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PublicationDuplicateEngineTest {

    private PublicationDuplicateEngine engine;

    @BeforeEach
    void setUp() {
        engine = new PublicationDuplicateEngine();
    }

    private Document doc(String uuid, Long pureId, String title, Integer year, String typeDiscriminator, String workflowStep) {
        Document d = new Document();
        d.put("uuid", uuid);
        if (pureId != null) d.put("pureId", pureId);
        if (title != null) d.put("title", new Document("value", title));
        if (year != null) d.put("submissionYear", year);
        if (typeDiscriminator != null) d.put("typeDiscriminator", typeDiscriminator);
        if (workflowStep != null) d.put("workflow", new Document("step", workflowStep));
        return d;
    }

    private void addContributor(Document d, String personUuid, String lastName, String firstName) {
        @SuppressWarnings("unchecked")
        List<Document> contributors = (List<Document>) d.get("contributors");
        if (contributors == null) {
            contributors = new java.util.ArrayList<>();
            d.put("contributors", contributors);
        }
        Document c = new Document();
        if (personUuid != null) {
            c.put("person", new Document("uuid", personUuid));
        }
        Document name = new Document();
        if (lastName != null) name.put("lastName", lastName);
        if (firstName != null) name.put("firstName", firstName);
        c.put("name", name);
        contributors.add(c);
    }

    private void addIdentifier(Document d, String idSource, String typeDiscriminator, String value) {
        @SuppressWarnings("unchecked")
        List<Document> ids = (List<Document>) d.get("identifiers");
        if (ids == null) {
            ids = new java.util.ArrayList<>();
            d.put("identifiers", ids);
        }
        Document id = new Document();
        if (idSource != null) id.put("idSource", idSource);
        if (typeDiscriminator != null) id.put("typeDiscriminator", typeDiscriminator);
        id.put("value", value);
        ids.add(id);
    }

    private void addElectronicVersionDoi(Document d, String doi, boolean openAccess) {
        @SuppressWarnings("unchecked")
        List<Document> evs = (List<Document>) d.get("electronicVersions");
        if (evs == null) {
            evs = new java.util.ArrayList<>();
            d.put("electronicVersions", evs);
        }
        Document ev = new Document();
        if (doi != null) ev.put("doi", doi);
        if (openAccess) {
            ev.put("accessType", new Document("uri", "/dk/atira/pure/core/openaccesspermission/open"));
        }
        evs.add(ev);
    }

    @Test
    @SuppressWarnings("unchecked")
    void detectsExactDoiMatchAcrossIdentifiersAndElectronicVersions() {
        Document d1 = doc("pub-1", 1001L, "Cell signaling pathways in cancer", 2024, "ContributionToJournal", "validated");
        addIdentifier(d1, "doi", "PrimaryId", "https://doi.org/10.1016/J.CELL.2024.01");

        Document d2 = doc("pub-2", 1002L, "Signaling pathways in human cancer", 2024, "ContributionToJournal", "approved");
        addElectronicVersionDoi(d2, "doi: 10.1016/j.cell.2024.01", false);

        List<PublicationDuplicateProfile> profiles = List.of(engine.buildProfile(d1), engine.buildProfile(d2));
        Map<String, Object> result = engine.findDuplicates(profiles, 0.82, 100, Map.of(), false, null);

        List<Map<String, Object>> pairs = (List<Map<String, Object>>) result.get("pairs");
        assertEquals(1, pairs.size());
        Map<String, Object> pair = pairs.get(0);
        assertEquals("EXACT_IDENTIFIER", pair.get("matchCategory"));
        assertEquals(1.0, ((Number) pair.get("score")).doubleValue(), 0.0001);
        List<String> reasons = (List<String>) pair.get("matchReasons");
        assertTrue(reasons.stream().anyMatch(r -> r.contains("10.1016/j.cell.2024.01")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void detectsExactTitleAndAuthorWhenDoiMissing() {
        Document d1 = doc("pub-1", 2001L, "Deep learning in biomedicine: A systematic review", 2024, "ContributionToJournal", "validated");
        addContributor(d1, "person-1", "García", "Joan");

        Document d2 = doc("pub-2", 2002L, "Deep learning in biomedicine", 2025, "ContributionToJournal", "approved");
        d2.put("subTitle", new Document("value", "A systematic review"));
        addContributor(d2, "person-1", "Garcia", "Joan");

        List<PublicationDuplicateProfile> profiles = List.of(engine.buildProfile(d1), engine.buildProfile(d2));
        Map<String, Object> result = engine.findDuplicates(profiles, 0.82, 100, Map.of(), false, null);

        List<Map<String, Object>> pairs = (List<Map<String, Object>>) result.get("pairs");
        assertEquals(1, pairs.size());
        Map<String, Object> pair = pairs.get(0);
        assertEquals("EXACT_TITLE_AUTHOR", pair.get("matchCategory"));
        assertTrue(((Number) pair.get("score")).doubleValue() >= 0.96);
    }

    @Test
    @SuppressWarnings("unchecked")
    void detectsFuzzyTitleWithHtmlRtfAndAccents() {
        Document d1 = doc("pub-1", 3001L, "Mecanismes d'adaptació al canvi climàtic en <i>Quercus ilex</i> a Catalunya", 2023, "ContributionToJournal", "validated");
        addContributor(d1, "person-10", "Martínez", "Anna");

        Document d2 = doc("pub-2", 3002L, "Mecanismes d'adaptacio al canvi climatic en \\i Quercus ilex\\i0 a Catalunya occidental", 2023, "ContributionToJournal", "entryInProgress");
        addContributor(d2, null, "Martinez", "A.");

        List<PublicationDuplicateProfile> profiles = List.of(engine.buildProfile(d1), engine.buildProfile(d2));
        Map<String, Object> result = engine.findDuplicates(profiles, 0.80, 100, Map.of(), false, null);

        List<Map<String, Object>> pairs = (List<Map<String, Object>>) result.get("pairs");
        assertEquals(1, pairs.size());
        assertEquals("FUZZY_METADATA", pairs.get(0).get("matchCategory"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsNumberedSeriesPartsAsFalsePositives() {
        Document d1 = doc("pub-1", 4001L, "Quantum algorithms for combinatorial optimization problems Part I", 2024, "ContributionToJournal", "validated");
        addContributor(d1, "person-20", "Soler", "Marc");

        Document d2 = doc("pub-2", 4002L, "Quantum algorithms for combinatorial optimization problems Part II", 2024, "ContributionToJournal", "validated");
        addContributor(d2, "person-20", "Soler", "Marc");

        Document d3 = doc("pub-3", 4003L, "Regional biodiversity indicators in Mediterranean forests Vol. 1", 2024, "ContributionToJournal", "validated");
        addContributor(d3, "person-21", "Puig", "Laura");

        Document d4 = doc("pub-4", 4004L, "Regional biodiversity indicators in Mediterranean forests Vol. 2", 2024, "ContributionToJournal", "validated");
        addContributor(d4, "person-21", "Puig", "Laura");

        List<PublicationDuplicateProfile> profiles = List.of(
                engine.buildProfile(d1), engine.buildProfile(d2),
                engine.buildProfile(d3), engine.buildProfile(d4)
        );
        Map<String, Object> result = engine.findDuplicates(profiles, 0.80, 100, Map.of(), false, null);

        List<Map<String, Object>> pairs = (List<Map<String, Object>>) result.get("pairs");
        assertTrue(pairs.isEmpty(), "Series parts I vs II or Vol. 1 vs Vol. 2 must not be flagged as duplicates");
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsErratumAndCorrigendumPairs() {
        Document d1 = doc("pub-1", 5001L, "Erratum to: Neural networks in clinical oncology", 2024, "ContributionToJournal", "validated");
        addContributor(d1, "person-30", "Lopez", "Maria");

        Document d2 = doc("pub-2", 5002L, "Neural networks in clinical oncology", 2024, "ContributionToJournal", "validated");
        addContributor(d2, "person-30", "Lopez", "Maria");

        List<PublicationDuplicateProfile> profiles = List.of(engine.buildProfile(d1), engine.buildProfile(d2));
        Map<String, Object> result = engine.findDuplicates(profiles, 0.80, 100, Map.of(), false, null);

        List<Map<String, Object>> pairs = (List<Map<String, Object>>) result.get("pairs");
        assertTrue(pairs.isEmpty(), "Erratum must not be flagged as duplicate of the original paper");
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsShortGenericTitlesUnlessJournalPagesAndAuthorsMatch() {
        Document d1 = doc("pub-1", 6001L, "Editorial", 2024, "ContributionToJournal", "validated");
        d1.put("journalAssociation", new Document("journal", new Document("uuid", "journal-A")).append("issn", "1111-1111"));
        d1.put("pages", "1-2");
        addContributor(d1, "person-40", "Vila", "Pere");

        Document d2 = doc("pub-2", 6002L, "Editorial", 2024, "ContributionToJournal", "validated");
        d2.put("journalAssociation", new Document("journal", new Document("uuid", "journal-B")).append("issn", "2222-2222"));
        d2.put("pages", "10-12");
        addContributor(d2, "person-40", "Vila", "Pere");

        List<PublicationDuplicateProfile> profiles = List.of(engine.buildProfile(d1), engine.buildProfile(d2));
        Map<String, Object> result = engine.findDuplicates(profiles, 0.80, 100, Map.of(), false, null);

        List<Map<String, Object>> pairs = (List<Map<String, Object>>) result.get("pairs");
        assertTrue(pairs.isEmpty(), "Generic short titles in different journals/pages must not match");
    }

    @Test
    @SuppressWarnings("unchecked")
    void classifiesSameTypeDifferentDoisWithSameTitleAsLinkedVersion() {
        Document preprint = doc("pub-pre", 7003L, "Scalable federated learning for hospital networks", 2024, "ContributionToJournal", "approved");
        addElectronicVersionDoi(preprint, "10.1101/2024.01.001", true);
        addContributor(preprint, "person-51", "Serra", "Nuria");

        Document published = doc("pub-pub", 7004L, "Scalable federated learning for hospital networks", 2024, "ContributionToJournal", "validated");
        addElectronicVersionDoi(published, "10.1038/s41591-024-9999", true);
        addContributor(published, "person-51", "Serra", "Nuria");

        List<PublicationDuplicateProfile> profiles = List.of(
                engine.buildProfile(preprint), engine.buildProfile(published)
        );
        Map<String, Object> result = engine.findDuplicates(profiles, 0.82, 100, Map.of(), false, null);

        List<Map<String, Object>> pairs = (List<Map<String, Object>>) result.get("pairs");
        assertEquals(1, pairs.size());
        assertEquals("LINKED_VERSION", pairs.get(0).get("matchCategory"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsPublicationsWithDifferentTypesEvenIfSameTitleOrDoi() {
        Document conf = doc("pub-conf", 7101L, "Graph transformers for molecular property prediction", 2024, "ContributionToConference", "approved");
        addContributor(conf, "person-50", "Roca", "Oriol");

        Document journal = doc("pub-jour", 7102L, "Graph transformers for molecular property prediction", 2024, "ContributionToJournal", "validated");
        addContributor(journal, "person-50", "Roca", "Oriol");

        Document article = doc("pub-art", 7103L, "Shared DOI clinical study", 2024, "ContributionToJournal", "validated");
        article.put("type", new Document("uri", "/dk/atira/pure/researchoutput/researchoutputtypes/contributiontojournal/article"));
        addElectronicVersionDoi(article, "10.1000/shared-doi-diff-type", true);

        Document review = doc("pub-rev", 7104L, "Shared DOI clinical study", 2024, "ContributionToJournal", "validated");
        review.put("type", new Document("uri", "/dk/atira/pure/researchoutput/researchoutputtypes/contributiontojournal/review"));
        addElectronicVersionDoi(review, "10.1000/shared-doi-diff-type", true);

        List<PublicationDuplicateProfile> profiles = List.of(
                engine.buildProfile(conf), engine.buildProfile(journal),
                engine.buildProfile(article), engine.buildProfile(review)
        );
        Map<String, Object> result = engine.findDuplicates(profiles, 0.80, 100, Map.of(), false, null);

        List<Map<String, Object>> pairs = (List<Map<String, Object>>) result.get("pairs");
        assertTrue(pairs.isEmpty(), "Publications of different types must not be flagged as duplicates");
    }

    @Test
    @SuppressWarnings("unchecked")
    void recommendsMasterPublicationByCompletenessScore() {
        Document rich = doc("pub-rich", 8002L, "Proteomic biomarkers in sepsis", 2024, "ContributionToJournal", "validated");
        addElectronicVersionDoi(rich, "10.1016/j.sepsis.2024.10", true);
        addIdentifier(rich, "scopus", "ClassifiedId", "2-s2.0-850123456");
        addContributor(rich, "person-60", "Costa", "Marta");
        rich.put("journalAssociation", new Document("journal", new Document("uuid", "journal-123")));
        rich.put("abstract", new Document("en_GB", "Full clinical study on proteomic biomarkers."));

        Document poor = doc("pub-poor", 8001L, "Proteomic biomarkers in sepsis", 2024, "ContributionToJournal", "entryInProgress");
        addContributor(poor, null, "Costa", "M.");

        PublicationDuplicateProfile richProfile = engine.buildProfile(rich);
        PublicationDuplicateProfile poorProfile = engine.buildProfile(poor);
        assertEquals(100, richProfile.completenessScore());
        assertTrue(poorProfile.completenessScore() < 30);

        Map<String, Object> result = engine.findDuplicates(List.of(richProfile, poorProfile), 0.82, 100, Map.of(), false, null);
        List<Map<String, Object>> pairs = (List<Map<String, Object>>) result.get("pairs");
        assertEquals(1, pairs.size());
        assertEquals("pub-rich", pairs.get(0).get("recommendedMasterUuid"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void buildsConnectedClustersFromPairsAndRespectsFalsePositiveDecisions() {
        Document dA = doc("uuid-a", 9001L, "Climate resilience in coastal Mediterranean deltas", 2024, "ContributionToJournal", "validated");
        addElectronicVersionDoi(dA, "10.1000/delta.2024", true);
        addContributor(dA, "person-70", "Valls", "Jordi");

        Document dB = doc("uuid-b", 9002L, "Climate resilience in coastal Mediterranean deltas", 2024, "ContributionToJournal", "approved");
        addIdentifier(dB, "doi", "PrimaryId", "10.1000/delta.2024");

        Document dC = doc("uuid-c", 9003L, "Climate resilience in coastal Mediterranean deltas", 2024, "ContributionToJournal", "entryInProgress");
        addContributor(dC, "person-70", "Valls", "Jordi");

        List<PublicationDuplicateProfile> profiles = List.of(
                engine.buildProfile(dA), engine.buildProfile(dB), engine.buildProfile(dC)
        );
        Map<String, Object> result = engine.findDuplicates(profiles, 0.82, 100, Map.of(), false, null);

        List<Map<String, Object>> clusters = (List<Map<String, Object>>) result.get("clusters");
        assertEquals(1, clusters.size());
        Map<String, Object> cluster = clusters.get(0);
        assertEquals(3, cluster.get("size"));
        assertEquals("uuid-a", cluster.get("recommendedMasterUuid"));

        List<Map<String, Object>> members = (List<Map<String, Object>>) cluster.get("members");
        assertEquals("MASTER", members.get(0).get("role"));
        assertEquals("uuid-a", members.get(0).get("uuid"));

        // Mark uuid-a|uuid-c and uuid-b|uuid-c as FALSE_POSITIVE -> C drops out of cluster, leaving A & B
        String edgeAC = PublicationDuplicateDecision.buildEdgeId("uuid-a", "uuid-c");
        String edgeBC = PublicationDuplicateDecision.buildEdgeId("uuid-b", "uuid-c");
        Map<String, PublicationDuplicateDecision> decisions = Map.of(
                edgeAC, new PublicationDuplicateDecision("uuid-a", "uuid-c", "FALSE_POSITIVE", null, "Different paper", null),
                edgeBC, new PublicationDuplicateDecision("uuid-b", "uuid-c", "FALSE_POSITIVE", null, "Different paper", null)
        );

        Map<String, Object> filtered = engine.findDuplicates(profiles, 0.82, 100, decisions, false, null);
        List<Map<String, Object>> filteredPairs = (List<Map<String, Object>>) filtered.get("pairs");
        assertEquals(1, filteredPairs.size());
        Map<String, Object> kpis = (Map<String, Object>) filtered.get("kpis");
        assertEquals(2, kpis.get("falsePositives"));
        List<Map<String, Object>> filteredClusters = (List<Map<String, Object>>) filtered.get("clusters");
        assertEquals(1, filteredClusters.size());
        assertEquals(2, filteredClusters.get(0).get("size"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsSharedIsbnOrIssnAloneWithoutTitleOrStrongIdentifierMatch() {
        Document ch1 = doc("ch-1", 9101L, "Introduction to Catalan medieval architecture", 2023, "ContributionToBookAnthology", "validated");
        ch1.put("printISBNs", List.of("978-84-000-1111-1"));
        addIdentifier(ch1, "isbn", "ISBN", "978-84-000-1111-1");
        addContributor(ch1, "person-80", "Rius", "Joan");

        Document ch2 = doc("ch-2", 9102L, "Gothic cathedrals in the Crown of Aragon", 2023, "ContributionToBookAnthology", "validated");
        ch2.put("printISBNs", List.of("978-84-000-1111-1"));
        addIdentifier(ch2, "isbn", "ISBN", "978-84-000-1111-1");
        addContributor(ch2, "person-80", "Rius", "Joan");

        List<PublicationDuplicateProfile> profiles = List.of(engine.buildProfile(ch1), engine.buildProfile(ch2));
        Map<String, Object> result = engine.findDuplicates(profiles, 0.80, 100, Map.of(), false, null);
        List<Map<String, Object>> pairs = (List<Map<String, Object>>) result.get("pairs");
        assertTrue(pairs.isEmpty(), "Chapters sharing ISBN must not be marked duplicates when titles differ");
    }

    @Test
    @SuppressWarnings("unchecked")
    void handlesPolymorphicTitleLanguageMapAndPublicationStatusesYear() {
        Document d1 = new Document();
        d1.put("uuid", "poly-1");
        d1.put("pureId", 9201L);
        d1.put("title", new Document("en_GB", "Polymorphic schema resilience in institutional repositories"));
        d1.put("publicationStatuses", List.of(new Document("publicationDate", new Document("year", 2023))));
        d1.put("workflow", new Document("step", "validated"));
        addContributor(d1, "person-90", "Solà", "Clara");

        Document d2 = new Document();
        d2.put("uuid", "poly-2");
        d2.put("pureId", 9202L);
        d2.put("title", new Document("value", "Polymorphic schema resilience in institutional repositories"));
        d2.put("publicationDate", new Document("year", 2024));
        d2.put("workflow", new Document("step", "approved"));
        addContributor(d2, "person-90", "Sola", "Clara");

        PublicationDuplicateProfile p1 = engine.buildProfile(d1);
        PublicationDuplicateProfile p2 = engine.buildProfile(d2);
        assertEquals(2023, p1.year());
        assertEquals(2024, p2.year());
        assertNotNull(p1.combinedTitle());

        Map<String, Object> result = engine.findDuplicates(List.of(p1, p2), 0.82, 100, Map.of(), false, null);
        List<Map<String, Object>> pairs = (List<Map<String, Object>>) result.get("pairs");
        assertEquals(1, pairs.size());
        assertEquals("EXACT_TITLE_AUTHOR", pairs.get(0).get("matchCategory"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void mergePublicationDocumentsCombinesMissingMetadataAndAppendsPreviousUuids() {
        Document master = doc("master-uuid", 1000L, "Main title", 2024, "ContributionToJournal", "validated");
        master.put("previousUuids", List.of("old-uuid-0"));
        master.put("prettyUrlIdentifiers", List.of("slug-master"));
        master.put("abstract", new Document("en_GB", "English abstract"));
        addElectronicVersionDoi(master, "10.1000/1", true);
        addContributor(master, null, "García", "Joan");

        Document source = doc("source-uuid", 1001L, "Main title", 2024, "ContributionToJournal", "approved");
        source.put("previousUuids", List.of("old-uuid-1", "old-uuid-0"));
        source.put("prettyUrlIdentifiers", List.of("slug-source", "slug-master"));
        source.put("subTitle", new Document("value", "Missing subtitle"));
        source.put("abstract", new Document("en_GB", "Ignored English").append("ca_ES", "Resum en català"));
        addIdentifier(source, "Scopus", "ClassifiedId", "2-s2.0-999");
        source.put("links", List.of(new Document("url", "https://ddd.uab.cat/record/123")));
        source.put("volume", "12");
        source.put("pages", "100-110");
        addContributor(source, "person-uab-1", "Garcia", "Joan");

        Document merged = engine.mergePublicationDocuments(master, List.of(source));

        assertEquals(List.of("old-uuid-0", "source-uuid", "old-uuid-1"), merged.getList("previousUuids", String.class));
        assertEquals(List.of("slug-master", "slug-source"), merged.getList("prettyUrlIdentifiers", String.class));
        Document abs = merged.get("abstract", Document.class);
        assertEquals("English abstract", abs.getString("en_GB"));
        assertEquals("Resum en català", abs.getString("ca_ES"));
        assertEquals("Missing subtitle", merged.get("subTitle", Document.class).getString("value"));
        assertEquals("12", merged.getString("volume"));
        assertEquals("100-110", merged.getString("pages"));

        List<Document> ids = merged.getList("identifiers", Document.class);
        assertEquals(1, ids.size());
        assertEquals("2-s2.0-999", ids.get(0).getString("value"));

        List<Document> links = merged.getList("links", Document.class);
        assertEquals(1, links.size());
        assertEquals("https://ddd.uab.cat/record/123", links.get(0).getString("url"));

        List<Document> contribs = merged.getList("contributors", Document.class);
        assertEquals("person-uab-1", contribs.get(0).get("person", Document.class).getString("uuid"));
    }
}
