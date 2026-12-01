package com.example.demo.plannacional.engine;

import com.example.demo.plannacional.model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static com.example.demo.plannacional.model.EligibilityStatus.*;
import static com.example.demo.plannacional.model.MemberRole.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Prova la taula del document «Participació en projectes de Generació de Coneixement 2026» fila per fila.
 * Inici dels projectes 01/09/2027, durada 3 anys → data mínima de vinculació final 31/08/2030.
 */
class PlanNacionalEligibilityEngineTest {

    private PlanNacionalEligibilityEngine engine;
    private static final LocalDate REF_DATE = LocalDate.of(2026, 11, 24);
    private static final LocalDate MIN_END = LocalDate.of(2030, 8, 31);

    @BeforeEach
    void setUp() {
        engine = new PlanNacionalEligibilityEngine();
    }

    private ExtractedMember member(MemberRole role, String entity) {
        return new ExtractedMember(role, "Persona Prova", null, null, "12345678A", entity, null, "Persona Prova");
    }

    private ExtractedMember foreignMember(MemberRole role, String entity) {
        return new ExtractedMember(role, "Persona Prova", null, null, "L2T89FGG2", entity, null, "Persona Prova", true);
    }

    private ContractSnapshot staff(String empType, String contractType, String staffType, LocalDate end) {
        return new ContractSnapshot("STAFF", "Departament de Ciències", "org-1", empType, contractType, staffType,
                LocalDate.of(2015, 1, 1), end, true, false);
    }

    private ContractSnapshot staff(String empType, LocalDate end) {
        return staff(empType, "Contracte laboral", "Acadèmic", end);
    }

    private ContractSnapshot visiting(String jobTitle) {
        return new ContractSnapshot("VISITING", "Institut de Recerca", "org-2", jobTitle, null, "Acadèmic",
                LocalDate.of(2015, 1, 1), null, false, false);
    }

    private PersonLookupMatch found(ContractSnapshot primary, MatchConfidence confidence, ContractSnapshot... others) {
        List<ContractSnapshot> active = new java.util.ArrayList<>();
        if (primary != null) {
            active.add(primary);
        }
        active.addAll(List.of(others));
        return new PersonLookupMatch(confidence, "person-uuid-1", 1001L, "Persona Prova", "url",
                primary, active, null, List.of());
    }

    private MemberValidationResult eval(MemberRole role, ContractSnapshot contract) {
        return engine.evaluateMember(member(role, "UAB"), found(contract, MatchConfidence.NIF_EXACTE), REF_DATE, MIN_END);
    }

    private void assertRoles(ContractSnapshot c, EligibilityStatus ip, EligibilityStatus ei, EligibilityStatus et) {
        assertEquals(ip, eval(IP, c).status(), "IP " + c.employmentType());
        assertEquals(ei, eval(EQUIPO_INVESTIGACION, c).status(), "EI " + c.employmentType());
        assertEquals(et, eval(EQUIPO_TRABAJO, c).status(), "ET " + c.employmentType());
    }

    @Test
    void classifyCategoryMapsRealEgretaTerms() {
        assertEquals(EmploymentCategory.PDI_ESTABLE, engine.classifyCategory(staff("Catedràtic/a d'universitat", null)));
        assertEquals(EmploymentCategory.PDI_ESTABLE, engine.classifyCategory(staff("Professorat titular d'universitat", null)));
        assertEquals(EmploymentCategory.PDI_ESTABLE, engine.classifyCategory(staff("Agregat/da contractat doctor/a", null)));
        assertEquals(EmploymentCategory.PDI_ESTABLE, engine.classifyCategory(staff("Catedràtic/a contractat/da doctor/a", null)));
        assertEquals(EmploymentCategory.PDI_ESTABLE, engine.classifyCategory(staff("Director/a investigació", null)));
        assertEquals(EmploymentCategory.PDI_ESTABLE, engine.classifyCategory(visiting("Personal investigador ICREA")));

        assertEquals(EmploymentCategory.LECTOR, engine.classifyCategory(staff("Professor/a lector/a ajudant doctor/a", null)));

        assertEquals(EmploymentCategory.EMERIT, engine.classifyCategory(staff("Professorat emèrit laboral", "Emèrit/a", "Acadèmic", null)));
        assertEquals(EmploymentCategory.EMERIT, engine.classifyCategory(staff("Investigadors/es programa Beatriu de Pinós", null)));

        assertEquals(EmploymentCategory.ASSOCIAT, engine.classifyCategory(staff("Professor/a associat/da laboral", null)));
        assertEquals(EmploymentCategory.ASSOCIAT, engine.classifyCategory(staff("Professor/a associat/da d'infermeria", null)));
        assertEquals(EmploymentCategory.ASSOCIAT, engine.classifyCategory(staff("Professor associat indefinit", null)));
        assertEquals(EmploymentCategory.SUBSTITUT, engine.classifyCategory(staff("Professor/a substitut/a", null)));
        assertEquals(EmploymentCategory.ASSOCIAT_MEDIC, engine.classifyCategory(staff("Associat/da mèdic/a laboral", null)));

        assertEquals(EmploymentCategory.INVESTIGADOR_ACREDITAT, engine.classifyCategory(staff("Investigadors/es programa Ramón Y Cajal", null)));
        assertEquals(EmploymentCategory.INVESTIGADOR_ACREDITAT, engine.classifyCategory(staff("Beatriz de Galindo", null)));
        assertEquals(EmploymentCategory.INVESTIGADOR_ACREDITAT, engine.classifyCategory(staff("Investigador/a doctor distingit", null)));
        assertEquals(EmploymentCategory.INVESTIGADOR_ACREDITAT, engine.classifyCategory(visiting("Personal investigador vinculat")));
        assertEquals(EmploymentCategory.INVESTIGADOR_ACREDITAT, engine.classifyCategory(staff("TSR Acreditat", null)));

        assertEquals(EmploymentCategory.JUAN_DE_LA_CIERVA, engine.classifyCategory(staff("Investigadors/es programa Juan de La Cierva", null)));

        assertEquals(EmploymentCategory.ALTRE_PROFESSORAT, engine.classifyCategory(staff("Professor/a Honorari/a", null)));
        assertEquals(EmploymentCategory.ALTRE_PROFESSORAT, engine.classifyCategory(staff("Personal acadèmic jubilat", null)));
        assertEquals(EmploymentCategory.ALTRE_PROFESSORAT, engine.classifyCategory(staff("Professor/a visitant laboral", null)));
        assertEquals(EmploymentCategory.ALTRE_PROFESSORAT, engine.classifyCategory(staff("Professor/a col·laborador/a permanent", null)));
        assertEquals(EmploymentCategory.ALTRE_PROFESSORAT, engine.classifyCategory(staff("Professorat  laboral estranger", null)));

        assertEquals(EmploymentCategory.PREDOCTORAL, engine.classifyCategory(staff("Estudiant de doctorat", null)));
        assertEquals(EmploymentCategory.PREDOCTORAL, engine.classifyCategory(staff("Investigador en Formació FI-JOAN ORÓ", null)));
        assertEquals(EmploymentCategory.PREDOCTORAL, engine.classifyCategory(staff("Formació personal investigador FPI", null)));
        assertEquals(EmploymentCategory.PREDOCTORAL, engine.classifyCategory(staff("Col·laborador Predoctoral departament", null)));

        assertEquals(EmploymentCategory.DOCTOR_PROJECTES, engine.classifyCategory(staff("Personal investigador postdoctoral projectes", null)));
        assertEquals(EmploymentCategory.DOCTOR_PROJECTES, engine.classifyCategory(staff("Investigador/a ordinari/a", null)));

        assertEquals(EmploymentCategory.TSR, engine.classifyCategory(staff("Tècnic/a de suport a la recerca", null)));
        assertEquals(EmploymentCategory.TSR, engine.classifyCategory(staff("Tècnic/a superior suport a la recerca", "Altres", "No acadèmic", null)));

        assertEquals(EmploymentCategory.PTGAS, engine.classifyCategory(staff("Director/a de servei", "Altres", "No acadèmic", null)));
        assertEquals(EmploymentCategory.PTGAS, engine.classifyCategory(staff("Altres", "Altres", "No acadèmic", null)));

        // No previstes al document: mai s'assumeix OK
        assertEquals(EmploymentCategory.DESCONEGUDA, engine.classifyCategory(visiting("Personal investigador CIBER")));
        assertEquals(EmploymentCategory.DESCONEGUDA, engine.classifyCategory(staff("Agregat/da interí/na", null)));
        assertEquals(EmploymentCategory.DESCONEGUDA, engine.classifyCategory(staff("Titular d'universitat interí/na", null)));
        assertEquals(EmploymentCategory.DESCONEGUDA, engine.classifyCategory(staff("Investigador/a postdoctoral indefinit/da", null)));
        assertEquals(EmploymentCategory.DESCONEGUDA, engine.classifyCategory(staff("Nova categoria experimental", null)));

        ContractSnapshot onlyResearch = new ContractSnapshot("STAFF", "ICTA", "org-3", "Adscripció a recerca", null,
                "Acadèmic", null, null, true, true);
        assertEquals(EmploymentCategory.ADSCRIPCIO_RECERCA, engine.classifyCategory(onlyResearch));
    }

    @Test
    void indefinitProfessorsAreIpAndEiButNotEquipDeTreball() {
        ContractSnapshot open = staff("Catedràtic/a d'universitat", null);
        assertRoles(open, OK, OK, NO_OK);
        assertEquals("ELIGIBLE_PDI_ESTABLE", eval(IP, open).reasonCode());
        assertEquals("INELIGIBLE_PDI_ESTABLE", eval(EQUIPO_TRABAJO, open).reasonCode());

        // Data mínima de vinculació: 31/08/2030 inclosa; un dia abans ja no arriba
        assertRoles(staff("Professorat titular d'universitat", MIN_END), OK, OK, NO_OK);
        ContractSnapshot ending = staff("Agregat/da contractat doctor/a", MIN_END.minusDays(1));
        assertEquals(NO_OK, eval(IP, ending).status());
        assertEquals("CONTRACT_ENDS_BEFORE_MIN_DATE", eval(IP, ending).reasonCode());
        assertEquals(NO_OK, eval(EQUIPO_INVESTIGACION, ending).status());

        assertRoles(visiting("Personal investigador ICREA"), OK, OK, NO_OK);
    }

    @Test
    void lectorNeedsContinuityCommitmentWhenContractEndsBeforeMinDate() {
        assertRoles(staff("Professor/a lector/a ajudant doctor/a", MIN_END), OK, OK, NO_OK);
        ContractSnapshot short1 = staff("Professor/a lector/a ajudant doctor/a", MIN_END.minusDays(1));
        assertRoles(short1, AVIS, AVIS, NO_OK);
        assertEquals("COMMITMENT_REQUIRED", eval(EQUIPO_INVESTIGACION, short1).reasonCode());
    }

    @Test
    void emeritAndBeatriuDePinosAreEiWithDepartmentCommitmentAndEt() {
        ContractSnapshot covers = staff("Professorat emèrit laboral", "Emèrit/a", "Acadèmic", MIN_END);
        assertRoles(covers, NO_OK, OK, OK);
        ContractSnapshot short1 = staff("Professorat emèrit laboral", "Emèrit/a", "Acadèmic", REF_DATE.plusMonths(6));
        assertRoles(short1, NO_OK, AVIS, OK);
        assertEquals("COMMITMENT_REQUIRED", eval(EQUIPO_INVESTIGACION, short1).reasonCode());
        assertTrue(eval(EQUIPO_INVESTIGACION, short1).reasonMessage().contains("compromís"));

        assertRoles(staff("Investigadors/es programa Beatriu de Pinós", REF_DATE.plusYears(1)), NO_OK, AVIS, OK);
        // El criteri «emèrit en el darrer any» ja no existeix: un emèrit amb contracte fins al 31/08/2030 és vàlid
        assertEquals("ELIGIBLE_EMERIT", eval(EQUIPO_INVESTIGACION, covers).reasonCode());
    }

    @Test
    void associatAndSubstitutNonMedicAreNeverAdmittedWithoutExceptions() {
        assertRoles(staff("Professor/a associat/da laboral", null), NO_OK, NO_OK, NO_OK);
        assertRoles(staff("Professor/a substitut/a", null), NO_OK, NO_OK, NO_OK);
        assertEquals("INELIGIBLE_ASSOCIAT", eval(EQUIPO_INVESTIGACION, staff("Professor/a associat/da laboral", null)).reasonCode());
    }

    @Test
    void associatWithAnotherLinkOrEntityGetsAvisNotes2And3() {
        ContractSnapshot associat = staff("Professor/a associat/da laboral", null);
        ContractSnapshot tsr = staff("TSR Acreditat", null);

        // Nota 2: una altra vinculació amb la UAB que permeti l'Equip d'Investigació
        MemberValidationResult ei = engine.evaluateMember(member(EQUIPO_INVESTIGACION, "UAB"),
                found(associat, MatchConfidence.NIF_EXACTE, tsr), REF_DATE, MIN_END);
        assertEquals(AVIS, ei.status());
        assertEquals("ASSOCIAT_OTHER_LINK", ei.reasonCode());
        // IP continua NO
        assertEquals(NO_OK, engine.evaluateMember(member(IP, "UAB"),
                found(associat, MatchConfidence.NIF_EXACTE, tsr), REF_DATE, MIN_END).status());

        // Nota 3: consta una altra entitat a l'Equip de Treball
        MemberValidationResult et = engine.evaluateMember(member(EQUIPO_TRABAJO, "Universitat de Barcelona"),
                found(associat, MatchConfidence.NIF_EXACTE), REF_DATE, MIN_END);
        assertEquals(AVIS, et.status());
        assertEquals("ASSOCIAT_OTHER_ENTITY", et.reasonCode());
    }

    @Test
    void medicAssociatIsEiWithDepartmentCommitmentAndEt() {
        assertRoles(staff("Associat/da mèdic/a laboral", MIN_END), NO_OK, OK, OK);
        assertRoles(staff("Associat/da mèdic/a laboral", REF_DATE.plusYears(1)), NO_OK, AVIS, OK);
    }

    @Test
    void accreditedResearchersAreEiAndConsultAsIp() {
        ContractSnapshot ryc = staff("Investigadors/es programa Ramón Y Cajal", MIN_END);
        assertRoles(ryc, AVIS, OK, NO_OK);
        assertEquals("CHECK_REQUIRED", eval(IP, ryc).reasonCode());
        // Sense cobrir la data mínima no poden ser de l'equip d'investigació
        assertEquals(NO_OK, eval(EQUIPO_INVESTIGACION, staff("Beatriz de Galindo", MIN_END.minusDays(1))).status());
        assertRoles(visiting("Personal investigador vinculat"), AVIS, OK, NO_OK);
        assertRoles(staff("TSR Acreditat", null), AVIS, OK, NO_OK);
    }

    @Test
    void juanDeLaCierviaCannotBeResolvedWithoutAccreditationSoItIsAvis() {
        assertRoles(staff("Investigadors/es programa Juan de La Cierva", MIN_END), AVIS, AVIS, AVIS);
    }

    @Test
    void equipDeTreballOnlyCategories() {
        for (String term : List.of(
                "Professor/a Honorari/a", "Professor/a visitant laboral", "Professor/a col·laborador/a permanent",
                "Estudiant de doctorat", "Investigador en Formació FI-JOAN ORÓ",
                "Personal investigador postdoctoral projectes", "Investigador/a ordinari/a",
                "Tècnic/a de suport a la recerca")) {
            assertRoles(staff(term, REF_DATE.plusMonths(8)), NO_OK, NO_OK, OK);
        }
    }

    @Test
    void remainingPtgasIsNotResearchPersonnelAndUnknownCategoriesAreAvis() {
        assertRoles(staff("Director/a de servei", "Altres", "No acadèmic", null), NO_OK, NO_OK, AVIS);
        assertEquals("UNKNOWN_CATEGORY", eval(EQUIPO_INVESTIGACION, staff("Categoria nova desconeguda", null)).reasonCode());
        assertEquals("UNKNOWN_CATEGORY", eval(EQUIPO_INVESTIGACION, visiting("Personal investigador CIBER")).reasonCode());

        ContractSnapshot onlyAdscripcio = new ContractSnapshot("STAFF", "ICTA", "org-3", "Adscripció a recerca", null,
                "Acadèmic", REF_DATE.minusYears(1), null, true, true);
        assertRoles(onlyAdscripcio, AVIS, AVIS, AVIS);
    }

    @Test
    void matchProblemsNoContractAndApproximateMatch() {
        ContractSnapshot historical = staff("Professor/a lector/a ajudant doctor/a", LocalDate.of(2025, 12, 31));
        PersonLookupMatch noActive = new PersonLookupMatch(MatchConfidence.NIF_EXACTE, "u1", 10L, "Ex PDI", "url",
                null, List.of(), historical, List.of());
        MemberValidationResult ei = engine.evaluateMember(member(EQUIPO_INVESTIGACION, "UAB"), noActive, REF_DATE, MIN_END);
        assertEquals(NO_OK, ei.status());
        assertEquals("NO_ACTIVE_CONTRACT", ei.reasonCode());
        assertTrue(ei.reasonMessage().contains("31/12/2025"), ei.reasonMessage());
        assertTrue(ei.reasonMessage().contains("24/11/2026"), ei.reasonMessage());
        assertEquals(AVIS, engine.evaluateMember(member(EQUIPO_TRABAJO, "UAB"), noActive, REF_DATE, MIN_END).status());

        PersonLookupMatch notFound = new PersonLookupMatch(MatchConfidence.NO_TROBAT, null, null, null, null, null, List.of(), null, List.of());
        assertEquals("PERSON_NOT_FOUND", engine.evaluateMember(member(EQUIPO_INVESTIGACION, "UAB"), notFound, REF_DATE, MIN_END).reasonCode());

        PersonLookupMatch ambiguous = new PersonLookupMatch(MatchConfidence.AMBIGU, null, null, null, null, null, List.of(), null,
                List.of(new PersonCandidateSummary("u1", 1L, "Garcia, Joan", "Catedràtic/a", "Dept A")));
        assertEquals("AMBIGUOUS_PERSON_MATCH", engine.evaluateMember(member(EQUIPO_INVESTIGACION, ""), ambiguous, REF_DATE, MIN_END).reasonCode());

        MemberValidationResult approx = engine.evaluateMember(member(IP, "UAB"),
                found(staff("Catedràtic/a d'universitat", null), MatchConfidence.NOM_APROXIMAT), REF_DATE, MIN_END);
        assertEquals(AVIS, approx.status());
    }

    @Test
    void externalPeopleFollowTheSinglesSectionOfTheTable() {
        PersonLookupMatch notFound = new PersonLookupMatch(MatchConfidence.NO_TROBAT, null, null, null, null, null, List.of(), null, List.of());

        // Altra entitat espanyola: IP (només co-IP) i EI amb autorització; ET sí
        MemberValidationResult ip = engine.evaluateMember(member(IP, "Universidad de Sevilla"), notFound, REF_DATE, MIN_END);
        assertEquals(AVIS, ip.status());
        assertEquals("EXTERNAL_AUTHORIZATION", ip.reasonCode());
        assertTrue(ip.reasonMessage().contains("co-IP"));
        assertEquals(AVIS, engine.evaluateMember(member(EQUIPO_INVESTIGACION, "Universidad de Sevilla"), notFound, REF_DATE, MIN_END).status());
        assertEquals(EXTERN, engine.evaluateMember(member(EQUIPO_TRABAJO, "Universidad de Sevilla"), notFound, REF_DATE, MIN_END).status());

        // Entitat sense residència fiscal a Espanya: només Equip de Treball
        assertEquals(NO_OK, engine.evaluateMember(foreignMember(IP, "Universität Erfurt"), notFound, REF_DATE, MIN_END).status());
        MemberValidationResult foreignEi = engine.evaluateMember(foreignMember(EQUIPO_INVESTIGACION, "Universität Erfurt"), notFound, REF_DATE, MIN_END);
        assertEquals(NO_OK, foreignEi.status());
        assertEquals("EXTERNAL_FOREIGN_NOT_ELIGIBLE", foreignEi.reasonCode());
        assertEquals(EXTERN, engine.evaluateMember(foreignMember(EQUIPO_TRABAJO, "Universität Erfurt"), notFound, REF_DATE, MIN_END).status());
    }

    @Test
    void externalEntityInPdfWithActiveUabContractIsADiscrepancy() {
        ContractSnapshot stableUab = staff("Catedràtic/a d'universitat", null);
        MemberValidationResult disc = engine.evaluateMember(member(EQUIPO_INVESTIGACION, "Hospital Vall d'Hebron"),
                found(stableUab, MatchConfidence.NIF_EXACTE), REF_DATE, MIN_END);
        assertEquals(AVIS, disc.status());
        assertTrue(disc.reasonMessage().toLowerCase().contains("extern"));

        assertFalse(engine.isExternalEntity(null));
        assertFalse(engine.isExternalEntity("UAB"));
        assertFalse(engine.isExternalEntity("UNIVERSIDAD AUTONOMA DE BARCELONA"));
        assertTrue(engine.isExternalEntity("Universitat de Barcelona"));
    }

    @Test
    void projectEndIsStartPlusDurationMinusOneDay() {
        LocalDate start = LocalDate.of(2027, 9, 1);
        ExtractedProposal noDates = new ExtractedProposal("a.pdf", "PID", "A", "T", null, start, null, "UAB",
                ExtractionMethod.AEI_PARSER, List.of(), "", List.of());
        assertEquals(LocalDate.of(2030, 8, 31), engine.resolveEffectiveProjectEndDate(noDates, REF_DATE, null));
        assertEquals(LocalDate.of(2031, 8, 31), engine.resolveEffectiveProjectEndDate(noDates, REF_DATE, 4));

        ExtractedProposal noStart = new ExtractedProposal("b.pdf", "PID", "B", "T", null, null, null, "UAB",
                ExtractionMethod.AEI_PARSER, List.of(), "", List.of());
        assertEquals(REF_DATE.plusYears(3).minusDays(1), engine.resolveEffectiveProjectEndDate(noStart, REF_DATE, null));

        ExtractedProposal withEnd = new ExtractedProposal("c.pdf", "PID", "C", "T", 4, start, LocalDate.of(2031, 12, 31), "UAB",
                ExtractionMethod.AEI_PARSER, List.of(), "", List.of());
        assertEquals(LocalDate.of(2031, 12, 31), engine.resolveEffectiveProjectEndDate(withEnd, REF_DATE, null));
        assertEquals(LocalDate.of(2030, 8, 31), engine.resolveEffectiveProjectEndDate(withEnd, REF_DATE, 3));
    }

    @Test
    void evaluateProposalSummaryAndCatalog() {
        ExtractedProposal proposal = new ExtractedProposal("sol.pdf", "PID2026-002", "ACR", "Títol", 3,
                LocalDate.of(2027, 9, 1), null, "UAB", ExtractionMethod.AEI_PARSER, List.of(), "preview",
                List.of(member(IP, "UAB"), member(EQUIPO_TRABAJO, "CSIC")));
        List<PersonLookupMatch> matches = List.of(
                found(staff("Catedràtic/a d'universitat", null), MatchConfidence.NIF_EXACTE),
                new PersonLookupMatch(MatchConfidence.NO_TROBAT, null, null, null, null, null, List.of(), null, List.of()));

        ProposalValidationResponse resp = engine.evaluateProposal(proposal, matches, REF_DATE, null);
        assertEquals(MIN_END, resp.effectiveProjectEndDate());
        assertEquals(OK, resp.overallStatus());
        assertEquals(1, resp.summaryCounts().ok());
        assertEquals(1, resp.summaryCounts().extern());

        assertEquals(AVIS, engine.evaluateProposal(
                new ExtractedProposal("e.pdf", "PID", "E", "T", null, null, null, "UAB", ExtractionMethod.AEI_PARSER,
                        List.of(), "", List.of()), List.of(), REF_DATE, null).overallStatus());

        RuleCatalogResponse catalog = engine.buildRuleCatalog();
        assertEquals(3, catalog.defaultDurationYears());
        assertTrue(catalog.source().contains("Generació de Coneixement 2026"));
        assertFalse(catalog.generalNotes().isEmpty());
        assertTrue(catalog.rules().stream().anyMatch(r -> r.code().equals("EMERIT")));
        assertTrue(catalog.rules().stream().anyMatch(r -> r.code().equals("EXTERNAL_FOREIGN_ENTITY")));
        assertFalse(catalog.categoryDefinitions().isEmpty());
    }
}
