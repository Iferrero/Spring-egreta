package com.example.demo.controller;

import com.example.demo.controller.MetadataAutoApplyPlanner.Field;
import com.example.demo.controller.MetadataAutoApplyPlanner.Suggestion;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static com.example.demo.controller.MetadataAutoApplyPlanner.Field.*;
import static org.junit.jupiter.api.Assertions.*;

class MetadataAutoApplyPlannerTest {

    private static final double THRESHOLD = 0.80;

    private final AtomicInteger rorCalls = new AtomicInteger();
    private final AtomicInteger scopusCalls = new AtomicInteger();
    private final AtomicInteger bestCalls = new AtomicInteger();

    private Map<Field, Suggestion> ror = new EnumMap<>(Field.class);
    private Suggestion scopusCountry = null;
    private Map<Field, Suggestion> best = new EnumMap<>(Field.class);

    private Map<Field, Suggestion> gather(Set<Field> needed) {
        return MetadataAutoApplyPlanner.gather(needed, THRESHOLD,
            () -> { rorCalls.incrementAndGet(); return ror; },
            () -> { scopusCalls.incrementAndGet(); return scopusCountry; },
            () -> { bestCalls.incrementAndGet(); return best; });
    }

    private static Suggestion s(String label, double conf, String reason) {
        return new Suggestion(label, conf, reason);
    }

    // ---------------------------------------------------------------- which fields

    @Test
    void onlyRequestedFieldsThatAreMissingAreEvaluated() {
        Set<Field> out = MetadataAutoApplyPlanner.fieldsToEvaluate(
            EnumSet.of(COUNTRY, TYPE), EnumSet.of(TYPE, FUNDING), EnumSet.noneOf(Field.class));
        assertEquals(EnumSet.of(TYPE), out, "country is filled, funding was not requested");
    }

    @Test
    void onResumeOnlyTheFieldsAlreadyProcessedAreSkipped() {
        Set<Field> out = MetadataAutoApplyPlanner.fieldsToEvaluate(
            EnumSet.allOf(Field.class), EnumSet.allOf(Field.class), EnumSet.of(COUNTRY));
        assertEquals(EnumSet.of(TYPE, FUNDING), out);
    }

    @Test
    void fieldsParseFromTheRequestAndAllMeansTheThree() {
        assertEquals(EnumSet.allOf(Field.class), MetadataAutoApplyPlanner.parseFields(null));
        assertEquals(EnumSet.allOf(Field.class), MetadataAutoApplyPlanner.parseFields("all"));
        assertEquals(EnumSet.of(COUNTRY, FUNDING), MetadataAutoApplyPlanner.parseFields("country, funding"));
        assertThrows(IllegalArgumentException.class, () -> MetadataAutoApplyPlanner.parseFields("colour"));
    }

    // ---------------------------------------------------------------- environment

    @Test
    void theTestEnvironmentReadsAndWritesKrakenTest() {
        assertEquals("kraken_test", MetadataAutoApplyPlanner.databaseFor("test"));
        assertEquals("kraken_test", MetadataAutoApplyPlanner.databaseFor(" TEST "));
        assertEquals("kraken", MetadataAutoApplyPlanner.databaseFor("prod"));
        assertEquals("kraken", MetadataAutoApplyPlanner.databaseFor(null));
    }

    @Test
    void eachEnvironmentKeepsItsOwnProgressFiles() {
        // production keeps the existing files, so a resume still finds what the old jobs did
        assertEquals("logs/auto-apply-country.processed", MetadataAutoApplyPlanner.processedFile(COUNTRY, "prod"));
        assertEquals("logs/auto-apply-type.processed", MetadataAutoApplyPlanner.processedFile(TYPE, null));
        assertEquals("logs/auto-apply-funding.test.processed", MetadataAutoApplyPlanner.processedFile(FUNDING, "test"));
    }

    @Test
    void theNameJobAlsoKeepsItsProgressPerEnvironment() {
        assertEquals("logs/auto-apply-name.processed", MetadataAutoApplyPlanner.processedFile("name", "prod"));
        assertEquals("logs/auto-apply-name.test.processed", MetadataAutoApplyPlanner.processedFile("name", "test"));
    }

    // ---------------------------------------------------------------- gathering

    @Test
    void theSlowSourcesAreAskedAtMostOnceForAllFields() {
        best.put(COUNTRY, s("Spain", 0.95, "local-ai"));
        best.put(TYPE, s("Universitat", 0.95, "local-ai"));
        best.put(FUNDING, s("Publica", 0.95, "local-ai"));

        Map<Field, Suggestion> out = gather(EnumSet.allOf(Field.class));

        assertEquals(1, rorCalls.get());
        assertEquals(1, bestCalls.get(), "one inferBestMetadata for the three fields");
        assertEquals("Spain", out.get(COUNTRY).label());
        assertEquals("Universitat", out.get(TYPE).label());
        assertEquals("Publica", out.get(FUNDING).label());
    }

    @Test
    void aConfidentRegistryAnswerAvoidsTheSlowPath() {
        ror.put(TYPE, s("Universitat", 0.92, "ror-type"));

        Map<Field, Suggestion> out = gather(EnumSet.of(TYPE));

        assertEquals("ror-type", out.get(TYPE).reason());
        assertEquals(0, bestCalls.get());
        assertEquals(0, scopusCalls.get(), "Scopus only answers about the country");
    }

    @Test
    void weakRegistryAnswersAreIgnored() {
        ror.put(COUNTRY, s("France", 0.60, "ror-match"));

        Map<Field, Suggestion> out = gather(EnumSet.of(COUNTRY));

        assertNull(out.get(COUNTRY));
        assertEquals(1, bestCalls.get());
    }

    @Test
    void scopusIsOnlyAskedWhenTheCountryIsStillUnresolved() {
        scopusCountry = s("Italy", 0.95, "scopus-affiliation-match");

        Map<Field, Suggestion> out = gather(EnumSet.of(COUNTRY, FUNDING));

        assertEquals(1, scopusCalls.get());
        assertEquals("Italy", out.get(COUNTRY).label());
        assertEquals(1, bestCalls.get(), "funding is still unresolved");

        scopusCalls.set(0);
        ror.put(COUNTRY, s("Spain", 0.95, "ror-match"));
        gather(EnumSet.of(COUNTRY));
        assertEquals(0, scopusCalls.get(), "ROR already resolved the country");
    }

    @Test
    void theSlowPathOnlyReplacesWhatItImproves() {
        ror.put(COUNTRY, s("Spain", 0.86, "ror-match"));          // kept, but below 0.90 threshold below
        best.put(COUNTRY, s("France", 0.70, "local-ai"));          // worse: must not replace
        best.put(TYPE, s("Universitat", 0.50, "local-ai"));        // no other candidate: taken

        Map<Field, Suggestion> out = MetadataAutoApplyPlanner.gather(EnumSet.of(COUNTRY, TYPE), 0.90,
            () -> ror, () -> null, () -> best);

        assertEquals("Spain", out.get(COUNTRY).label());
        assertEquals("Universitat", out.get(TYPE).label());
    }

    @Test
    void nothingIsAskedWhenNoFieldIsNeeded() {
        Map<Field, Suggestion> out = gather(EnumSet.noneOf(Field.class));
        assertTrue(out.isEmpty());
        assertEquals(0, rorCalls.get() + scopusCalls.get() + bestCalls.get());
    }
}
