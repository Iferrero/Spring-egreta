package com.example.demo.controller;

import com.example.demo.service.AwardService;
import com.example.demo.service.PersonaCvService;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.ByteArrayInputStream;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PersonaControllerCertificateRoleTest {

    private static final String PERSON_UUID = "person-victoria-uuid";
    private static final String IP_UUID = "person-ip-uuid";
    private static final String AWARD_UUID = "award-1-uuid";
    private static final String FUNDER_UUID = "funder-csn-uuid";

    private MongoTemplate mongoTemplate;
    private AwardService awardService;
    private PersonaController controller;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        mongoTemplate = mock(MongoTemplate.class);
        awardService = mock(AwardService.class);
        PersonaCvService personaCvService = mock(PersonaCvService.class);
        controller = new PersonaController(mongoTemplate, awardService, personaCvService);

        MongoDatabase db = mock(MongoDatabase.class);
        when(mongoTemplate.getDb()).thenReturn(db);

        // Persons collection
        MongoCollection<Document> personsCol = mock(MongoCollection.class);
        FindIterable<Document> personsFind = mock(FindIterable.class);
        when(db.getCollection("Persons")).thenReturn(personsCol);
        when(personsCol.find(any(Bson.class))).thenReturn(personsFind);
        when(personsFind.limit(1)).thenReturn(personsFind);
        Document personDoc = new Document("uuid", PERSON_UUID)
                .append("name", new Document("firstName", "Victoria").append("lastName", "Moreno Balta"));
        doAnswer(inv -> {
            Collection<Document> target = inv.getArgument(0);
            target.add(personDoc);
            return target;
        }).when(personsFind).into(any());

        // Awards collection
        MongoCollection<Document> awardsCol = mock(MongoCollection.class);
        FindIterable<Document> awardsFind = mock(FindIterable.class);
        when(db.getCollection("Awards")).thenReturn(awardsCol);
        when(awardsCol.find(any(Bson.class))).thenReturn(awardsFind);
        Document awardDoc = new Document("uuid", AWARD_UUID)
                .append("title", new Document("ca_ES", "RADosis"))
                .append("awardHolders", List.of(
                        new Document("person", new Document("uuid", IP_UUID))
                                .append("name", new Document("firstName", "Luis").append("lastName", "Font Guiteras"))
                                .append("role", new Document("term", new Document()
                                        .append("ca_ES", "Investigador/a Principal")
                                        .append("es_ES", "Investigador/a Principal")
                                        .append("en_GB", "Principal Investigator"))),
                        new Document("person", new Document("uuid", PERSON_UUID))
                                .append("name", new Document("firstName", "Victoria").append("lastName", "Moreno Balta"))
                                .append("role", new Document("term", new Document()
                                        .append("ca_ES", "Col.laborador/a")
                                        .append("es_ES", "Colaborador/a")
                                        .append("en_GB", "Collaborator")))
                ))
                .append("fundings", List.of(
                        new Document("funder", new Document("uuid", FUNDER_UUID))
                                .append("amount", new Document("value", 92580.30))
                                .append("fundingCollaborators", List.of(
                                        new Document("institutionalPart", new Document("value", 44400.02))
                                ))
                ))
                .append("actualPeriod", new Document("startDate", "2021-12-22").append("endDate", "2025-09-30"))
                .append("identifiers", List.of(
                        new Document("type", new Document("uri", "/dk/atira/pure/upm/classifiedsource/referencecode"))
                                .append("id", "ICRP_137")
                ));
        doAnswer(inv -> {
            Collection<Document> target = inv.getArgument(0);
            target.add(awardDoc);
            return target;
        }).when(awardsFind).into(any());

        // ExternalOrganizations collection
        MongoCollection<Document> orgsCol = mock(MongoCollection.class);
        FindIterable<Document> orgsFind = mock(FindIterable.class);
        when(db.getCollection("ExternalOrganizations")).thenReturn(orgsCol);
        when(orgsCol.find(any(Bson.class))).thenReturn(orgsFind);
        Document funderDoc = new Document("uuid", FUNDER_UUID)
                .append("name", new Document("ca_ES", "Consejo de Seguridad Nuclear (CSN)"));
        doAnswer(inv -> {
            Consumer<Document> consumer = inv.getArgument(0);
            consumer.accept(funderDoc);
            return null;
        }).when(orgsFind).forEach(any(Consumer.class));

        when(awardService.getAwardsByPersona(eq(PERSON_UUID), anyInt(), anyInt(), any(), any(), any(), any(), any()))
                .thenReturn(List.of(new Document("awardUuid", AWARD_UUID)));
        when(awardService.getPersonaResumen(any(), any(), any(), anyInt(), anyInt(), any(), any(), any(), any()))
                .thenReturn(List.of());
    }

    @Test
    void certificateWordIncludesRoleBetweenIpAndFunderInCatalan() throws Exception {
        String text = generateDocxText("ca", false);

        int ipIdx = text.indexOf("Investigador principal: Font Guiteras, Luis");
        int rolIdx = text.indexOf("Rol: Col.laborador/a");
        int funderIdx = text.indexOf("Entitat finançadora: Consejo de Seguridad Nuclear (CSN)");

        assertTrue(ipIdx >= 0, "Expected IP line in certificate text:\n" + text);
        assertTrue(rolIdx > ipIdx, "Expected Rol line after IP line:\n" + text);
        assertTrue(funderIdx > rolIdx, "Expected Funder line after Rol line:\n" + text);
    }

    @Test
    void certificateWordIncludesLocalizedRoleInEnglish() throws Exception {
        String text = generateDocxText("en", false);

        int ipIdx = text.indexOf("Principal investigator: Font Guiteras, Luis");
        int rolIdx = text.indexOf("Role: Collaborator");
        int funderIdx = text.indexOf("Funder: Consejo de Seguridad Nuclear (CSN)");

        assertTrue(ipIdx >= 0, "Expected IP line in English certificate:\n" + text);
        assertTrue(rolIdx > ipIdx, "Expected Role line after IP line:\n" + text);
        assertTrue(funderIdx > rolIdx, "Expected Funder line after Role line:\n" + text);
    }

    @Test
    void onlyAwardsWordIncludesRoleBetweenIpAndFunder() throws Exception {
        String text = generateDocxText("es", true);

        int ipIdx = text.indexOf("Investigador principal: Font Guiteras, Luis");
        int rolIdx = text.indexOf("Rol: Colaborador/a");
        int funderIdx = text.indexOf("Entidad financiadora: Consejo de Seguridad Nuclear (CSN)");

        assertTrue(ipIdx >= 0, "Expected IP line in onlyAwards report:\n" + text);
        assertTrue(rolIdx > ipIdx, "Expected Rol line after IP line:\n" + text);
        assertTrue(funderIdx > rolIdx, "Expected Funder line after Rol line:\n" + text);
    }

    @Test
    void certificateAndOnlyAwardsIncludeEmptyOfficialCodeLineWhenMissing() throws Exception {
        // Remove identifiers from the mocked award
        Document awardWithoutCode = new Document("uuid", AWARD_UUID)
                .append("title", new Document("ca_ES", "Projecte sense codi"))
                .append("awardHolders", List.of(
                        new Document("person", new Document("uuid", PERSON_UUID))
                                .append("name", new Document("firstName", "Victoria").append("lastName", "Moreno Balta"))
                                .append("role", new Document("term", new Document("ca_ES", "Col.laborador/a")))
                ))
                .append("actualPeriod", new Document("startDate", "2021-06-18").append("endDate", "2024-02-24"));

        @SuppressWarnings("unchecked")
        MongoCollection<Document> awardsCol = (MongoCollection<Document>) mongoTemplate.getDb().getCollection("Awards");
        @SuppressWarnings("unchecked")
        FindIterable<Document> awardsFind = mock(FindIterable.class);
        when(awardsCol.find(any(Bson.class))).thenReturn(awardsFind);
        doAnswer(inv -> {
            Collection<Document> target = inv.getArgument(0);
            target.add(awardWithoutCode);
            return target;
        }).when(awardsFind).into(any());

        String certText = generateDocxText("ca", false);
        assertTrue(certText.contains("Codi Oficial:"), "Expected empty Codi Oficial line in certificate:\n" + certText);

        String onlyAwardsText = generateDocxText("ca", true);
        assertTrue(onlyAwardsText.contains("Codi Oficial:"), "Expected empty Codi Oficial line in onlyAwards:\n" + onlyAwardsText);
    }

    @Test
    void resolveLocalizedRoleFallsBackWhenPreferredLocaleMissing() {
        Document roleEnOnly = new Document("term", new Document("en_GB", "Investigator"));
        assertEquals("Investigator", controller.resolveLocalizedRole(roleEnOnly, "ca"));
        assertEquals("Investigator", controller.resolveLocalizedRole(roleEnOnly, "es"));
        assertEquals("Investigator", controller.resolveLocalizedRole(roleEnOnly, "en"));
    }

    private String generateDocxText(String lang, boolean onlyAwards) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        controller.generarInformeWordPersona(
                PERSON_UUID,
                "2000-01-01",
                "2026-12-31",
                "all",
                lang,
                onlyAwards,
                "awardDate",
                null,
                null,
                response
        );
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(response.getContentAsByteArray()))) {
            return doc.getParagraphs().stream()
                    .map(XWPFParagraph::getText)
                    .collect(Collectors.joining("\n"));
        }
    }
}
