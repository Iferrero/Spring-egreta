package com.example.demo.curation;

import com.example.demo.curation.util.OrgNameCleaner;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Cases taken from the names that reached the auto-apply jobs (logs/auto-apply-*.log). */
class OrgNameCleanerTest {

    @ParameterizedTest(name = "[{index}] {0}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        // a quoted name followed by place/date noise: keep the quoted name
        "`\"Centro de Estudi Agricoli Mutigliano\", Luca. Italia. 21 de mayo al 22 de junio.`|Centro de Estudi Agricoli Mutigliano",
        "`\"Centro de Estudi Agricoli Mutigliano\".`|Centro de Estudi Agricoli Mutigliano",
        // quotes that are part of a longer name: drop the quote marks only
        "`\"Agia Sofia\" Children's Hospital`|Agia Sofia Children's Hospital",
        "`\"Juristes sans Frontières\"`|Juristes sans Frontières",
        "`“Societat d'Estudis literaris”`|Societat d'Estudis literaris",
        // single quotes wrapping the name; apostrophes inside stay
        "`'Ciutat de l'Alguer, Assessorat de Cultura'`|Ciutat de l'Alguer, Assessorat de Cultura",
        "`'European People's Party'`|European People's Party",
        "`'Princeps d'Espanya' Univ. Hospital`|Princeps d'Espanya Univ. Hospital",
        // trailing acronym in parentheses
        "`\"European Society of Endocrinology\" (ESE)`|European Society of Endocrinology",
        "`'Commissariat a l'Energie Atomique (CEA)'`|Commissariat a l'Energie Atomique",
        "`ACM Special Interest Group on Algorithms and Computation Theory (SIGACT)`|ACM Special Interest Group on Algorithms and Computation Theory",
        "`16th Euromicro Conference on Parallel, Distributed and Network-Based Processing (PDP'08)`|16th Euromicro Conference on Parallel, Distributed and Network-Based Processing",
        // when a single word would be left, the acronym is the most telling part
        "`Educativa (CIMIE)`|Educativa (CIMIE)",
        // whole name in parentheses
        "`(Nutreco Group)`|Nutreco Group",
        "`(IEEE NPSS)`|IEEE NPSS",
        "`(AFPC)`|AFPC",
        // years in parentheses
        "`(1995-1996) Programa d'Estudis Catalans Gaspar de Portolà`|Programa d'Estudis Catalans Gaspar de Portolà",
        // trailing punctuation and extra spaces
        "`2nd International Conference on Community Psychology.`|2nd International Conference on Community Psychology",
        "`1st  Ibero-american   Congress ;`|1st Ibero-american Congress",
        // already clean: untouched
        "`Universitat Autònoma de Barcelona`|Universitat Autònoma de Barcelona",
        "`AIBrain, Inc.`|AIBrain, Inc.",
        "`(Neo-)Victorian Studies in Spain Network (VINS)`|(Neo-)Victorian Studies in Spain Network",
    })
    void cleansNamesForRegistryLookups(String raw, String expected) {
        assertEquals(expected, OrgNameCleaner.forLookup(raw));
    }

    @Test
    void cleaningTwiceChangesNothing() {
        String once = OrgNameCleaner.forLookup("\"European Society of Endocrinology\" (ESE).");
        assertEquals(once, OrgNameCleaner.forLookup(once));
    }

    @Test
    void neverReturnsAnEmptyName() {
        assertEquals(".", OrgNameCleaner.forLookup("."));
        assertEquals("\"\"", OrgNameCleaner.forLookup("\"\""));
        assertNull(OrgNameCleaner.forLookup(null));
    }
}
