package com.example.demo.curation;

import com.example.demo.curation.util.AiSuggestionGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/** Cases taken from the Hermes answers seen in the skill comparison runs (antes / solo_v2 / solo_v2b / solo_v2c). */
class AiSuggestionGuardTest {

    @ParameterizedTest(name = "[{index}] ''{0}'' -> ''{1}''")
    @CsvSource(delimiter = '|', value = {
        "Publica|Publica",
        "Pública|Publica",
        "public|Publica",
        "Public|Publica",
        "Público|Publica",
        "PUBLIC UNIVERSITY|Publica",
        "Privada|Privada",
        "private|Privada",
        "Privado|Privada",
        "Priva|Privada",            // truncated answer seen in solo_v2c
        "Private non-profit|Privada",
    })
    void normalizesFundingToTheTwoAcceptedLabels(String raw, String expected) {
        assertEquals(expected, AiSuggestionGuard.normalizeFunding(raw));
    }

    @ParameterizedTest(name = "[{index}] ''{0}'' is rejected")
    @ValueSource(strings = {"Altres", "Other", "Unknown", "Mixed", "Public/Private", "N/A", "Pr", ""})
    void rejectsAnythingThatIsNotClearlyPublicOrPrivate(String raw) {
        assertEquals("", AiSuggestionGuard.normalizeFunding(raw));
    }

    @Test
    void nullFundingIsRejected() {
        assertEquals("", AiSuggestionGuard.normalizeFunding(null));
    }

    @ParameterizedTest(name = "[{index}] ''{0}'' is a bare acronym")
    @ValueSource(strings = {"IFAC", "ICE", "IMA", "CSIC", "ICN2", " IFAC ", "(AFPC)", "R&D", "UB-IN"})
    void detectsBareAcronyms(String name) {
        assertTrue(AiSuggestionGuard.isBareAcronym(name));
    }

    @ParameterizedTest(name = "[{index}] ''{0}'' is not a bare acronym")
    @ValueSource(strings = {"Nutreco N.V.", "IEEE NPSS", "Universitat Autònoma de Barcelona", "Ifac", "A",
        "ABCDEFGHIJ", "Consiglio Nazionale delle Ricerche (CNR)", "123", "",
        // Uppercase company names longer than 5 characters: not treated as ambiguous acronyms
        "MATGENIX", "EURECAT", "CREAF2", "(MATGENIX)"})
    void doesNotFlagRealNames(String name) {
        assertFalse(AiSuggestionGuard.isBareAcronym(name));
    }

    @Test
    void capsConfidenceForABareAcronymWithoutContext() {
        assertEquals(AiSuggestionGuard.AMBIGUOUS_NAME_MAX_CONFIDENCE,
            AiSuggestionGuard.capConfidence(0.9, "IFAC", null), 1e-9);
        assertEquals(AiSuggestionGuard.AMBIGUOUS_NAME_MAX_CONFIDENCE,
            AiSuggestionGuard.capConfidence(0.9, "IFAC", "  "), 1e-9);
    }

    @Test
    void keepsLowerConfidenceAsItIs() {
        assertEquals(0.1, AiSuggestionGuard.capConfidence(0.1, "IFAC", null), 1e-9);
    }

    @Test
    void doesNotCapWhenAResearcherGivesContextOrTheNameIsNotAnAcronym() {
        assertEquals(0.9, AiSuggestionGuard.capConfidence(0.9, "IFAC", "Joan Garcia"), 1e-9);
        assertEquals(0.9, AiSuggestionGuard.capConfidence(0.9, "Nutreco N.V.", null), 1e-9);
    }

    /** Hermes found MATGENIX (Belgium, company) with 0.95: an uppercase name of 8 letters must not be capped. */
    @Test
    void doesNotCapALongUppercaseName() {
        assertEquals(0.95, AiSuggestionGuard.capConfidence(0.95, "MATGENIX", null), 1e-9);
    }

    @Test
    void promptRulesMentionTheExactContract() {
        assertTrue(AiSuggestionGuard.FUNDING_RULE.contains("\"Publica\""));
        assertTrue(AiSuggestionGuard.FUNDING_RULE.contains("\"Privada\""));
        assertTrue(AiSuggestionGuard.TYPE_RULE.contains("exactly"));
        assertTrue(AiSuggestionGuard.ACRONYM_RULE.contains("0.3"));
    }
}
