package com.example.demo.plannacional.engine;

import com.example.demo.plannacional.model.*;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Motor pur de regles de participació per a sol·licituds de projectes de Generació de Coneixement (AEI / MICIU).
 * Les regles segueixen la taula del document «Participació en projectes de Generació de Coneixement 2026»:
 * una única taula de dades ({@link #RULES}) alimenta tant la lògica de validació com el catàleg de criteris.
 */
@Service
public class PlanNacionalEligibilityEngine {

    public static final int DEFAULT_DURATION_YEARS = 3;
    public static final String SOURCE_DOCUMENT = "Participació en projectes de Generació de Coneixement 2026";

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern UAB_WORD = Pattern.compile("\\buab\\b");

    /** Resultat de la taula per a un rol: SI, NO, SI amb compromís (només si el contracte no cobreix) o AVÍS a consultar. */
    enum Level { SI, NO, COMMITMENT, CONSULT }

    private record Rule(String title, Level ip, Level ei, Level et, String conditionNote, String notes) {
        Level levelFor(MemberRole role) {
            return switch (role) {
                case IP -> ip;
                case EQUIPO_INVESTIGACION -> ei;
                case EQUIPO_TRABAJO -> et;
            };
        }
    }

    private static final Map<EmploymentCategory, Rule> RULES = new EnumMap<>(EmploymentCategory.class);

    static {
        RULES.put(EmploymentCategory.PDI_ESTABLE, new Rule(
                "Professorat indefinit (catedràtic, titular, agregat, director d'investigació, ICREA)",
                Level.SI, Level.SI, Level.NO, null,
                "No poden participar a l'Equip de Treball. Autorització de participació en projectes externs: sí (no IP/co-IP)."));
        RULES.put(EmploymentCategory.LECTOR, new Rule(
                "Professor lector (amb compromís de continuïtat)",
                Level.COMMITMENT, Level.COMMITMENT, Level.NO,
                "compromís de continuïtat",
                "Si el contracte acaba abans de la data mínima de vinculació cal el compromís de continuïtat."));
        RULES.put(EmploymentCategory.EMERIT, new Rule(
                "Professor emèrit / Beatriu de Pinós",
                Level.NO, Level.COMMITMENT, Level.SI,
                "compromís de vinculació del Departament durant tot el període d'execució del Projecte (nota 1)",
                "Equip d'Investigació amb compromís de vinculació del Departament durant tot el període d'execució."));
        RULES.put(EmploymentCategory.ASSOCIAT, new Rule(
                "Professor associat (no mèdic)",
                Level.NO, Level.NO, Level.NO, null,
                "Vinculació de tipus docent: la UAB no n'accepta la participació. Excepte si té una altra vinculació amb la UAB "
                        + "(p. ex. TSR acreditat) que ho permeti, amb document signat per l'IP (nota 2), o si consta una altra entitat "
                        + "que li permeti participar a l'Equip de Treball (nota 3)."));
        RULES.put(EmploymentCategory.SUBSTITUT, new Rule(
                "Professor substitut (no mèdic)",
                Level.NO, Level.NO, Level.NO, null,
                "Mateix tractament que el professor associat (no mèdic): notes 2 i 3."));
        RULES.put(EmploymentCategory.ASSOCIAT_MEDIC, new Rule(
                "Professor associat / substitut mèdic",
                Level.NO, Level.COMMITMENT, Level.SI,
                "compromís de vinculació del Departament durant tot el període d'execució del Projecte (nota 4)",
                "Equip d'Investigació amb compromís de vinculació del Departament durant tot el període d'execució."));
        RULES.put(EmploymentCategory.INVESTIGADOR_ACREDITAT, new Rule(
                "Ramón y Cajal, Beatriz Galindo, Serra Húnter, investigador distingit, IVU, TSR LG1 acreditat I3/R3",
                Level.CONSULT, Level.SI, Level.NO,
                "consulteu amb la Unitat de Recerca si pot actuar com a IP/co-IP (nota 6)",
                "Pot participar a l'Equip d'Investigació; com a IP/co-IP cal consultar (nota 6)."));
        RULES.put(EmploymentCategory.JUAN_DE_LA_CIERVA, new Rule(
                "Juan de la Cierva",
                Level.CONSULT, Level.CONSULT, Level.CONSULT,
                "Egreta no distingeix si està acreditat I3/R3: acreditat → IP/co-IP (consultar) i Equip d'Investigació; "
                        + "no acreditat → només Equip de Treball",
                "Cal verificar l'acreditació I3/R3."));
        RULES.put(EmploymentCategory.ALTRE_PROFESSORAT, new Rule(
                "Professor convidat / col·laborador / honorari",
                Level.NO, Level.NO, Level.SI, null,
                "Només poden participar a l'Equip de Treball."));
        RULES.put(EmploymentCategory.PREDOCTORAL, new Rule(
                "Personal predoctoral en formació i alumnes de doctorat (no de grau)",
                Level.NO, Level.NO, Level.SI, null,
                "Només Equip de Treball. Els alumnes de màster hi poden participar amb autorització del coordinador del màster (nota 7)."));
        RULES.put(EmploymentCategory.DOCTOR_PROJECTES, new Rule(
                "Personal doctor contractat amb càrrec a projectes / investigador ordinari",
                Level.NO, Level.NO, Level.SI, null,
                "Només poden participar a l'Equip de Treball."));
        RULES.put(EmploymentCategory.TSR, new Rule(
                "Tècnic de suport a la recerca (LG2, LG3, LG1 no acreditat)",
                Level.NO, Level.NO, Level.SI, null,
                "Només Equip de Treball. Si és LG1 acreditat I3/R3 consta a Egreta com a «TSR Acreditat»."));
        RULES.put(EmploymentCategory.PTGAS, new Rule(
                "Resta de PTGAS (no recollit al document)",
                Level.NO, Level.NO, Level.CONSULT,
                "categoria no prevista al document; recordeu que no poden participar a l'Equip de Treball les persones amb vincle "
                        + "professional amb l'entitat sol·licitant (criteri 2)",
                "No és personal de recerca segons el document."));
        RULES.put(EmploymentCategory.ADSCRIPCIO_RECERCA, new Rule(
                "Només «Adscripció a recerca»",
                Level.CONSULT, Level.CONSULT, Level.CONSULT, null,
                "Es descarta quan hi ha un contracte laboral vigent; revisar el contracte principal a Egreta."));
        RULES.put(EmploymentCategory.DESCONEGUDA, new Rule(
                "Categoria no prevista al document",
                Level.CONSULT, Level.CONSULT, Level.CONSULT, null,
                "Mai s'assumeix OK en silenci."));
    }

    // ------------------------------------------------------------------------------------------------
    // Classificació de categories laborals
    // ------------------------------------------------------------------------------------------------

    public EmploymentCategory classifyCategory(ContractSnapshot contract) {
        if (contract == null) {
            return EmploymentCategory.DESCONEGUDA;
        }
        if (contract.researchAffiliationOnly()) {
            return EmploymentCategory.ADSCRIPCIO_RECERCA;
        }

        String emp = normalize(contract.employmentType());
        String empNoDot = emp.replace("·", "");
        String ct = normalize(contract.contractType());
        boolean isVisiting = "VISITING".equalsIgnoreCase(contract.source());

        if (emp.equals("adscripcio a recerca")) {
            return EmploymentCategory.ADSCRIPCIO_RECERCA;
        }
        // Personal investigador vinculat a la UAB (visitant): ICREA = indefinit, IVU = acreditat, CIBER no previst
        if (isVisiting) {
            if (emp.contains("icrea")) {
                return EmploymentCategory.PDI_ESTABLE;
            }
            if (emp.contains("vinculat")) {
                return EmploymentCategory.INVESTIGADOR_ACREDITAT;
            }
        }
        // Les figures específiques s'han de comprovar abans de les subcadenes genèriques (lector, agregat, titular...)
        if (ct.contains("emerit") || emp.contains("emerit") || emp.contains("beatriu de pinos")) {
            return EmploymentCategory.EMERIT;
        }
        if (emp.contains("juan de la cierva")) {
            return EmploymentCategory.JUAN_DE_LA_CIERVA;
        }
        if (emp.contains("suport a la recerca") || containsWord(emp, "tsr")) {
            return emp.contains("acreditat") ? EmploymentCategory.INVESTIGADOR_ACREDITAT : EmploymentCategory.TSR;
        }
        if (emp.contains("associat") || emp.contains("substitut")) {
            if (emp.contains("medic")) {
                return EmploymentCategory.ASSOCIAT_MEDIC;
            }
            return emp.contains("substitut") ? EmploymentCategory.SUBSTITUT : EmploymentCategory.ASSOCIAT;
        }
        if (isPredoctoral(emp)) {
            return EmploymentCategory.PREDOCTORAL;
        }
        if (emp.contains("serra hunter")
                || emp.contains("ramon y cajal")
                || emp.contains("beatriz de galindo") || emp.contains("beatriz galindo")
                || emp.contains("distingit")) {
            return EmploymentCategory.INVESTIGADOR_ACREDITAT;
        }
        if (emp.contains("lector")) {
            return EmploymentCategory.LECTOR;
        }
        if (empNoDot.contains("collaborador") || empNoDot.contains("colaborador")
                || emp.contains("honorari") || emp.contains("jubilat")
                || emp.contains("visitant") || emp.contains("convidat") || emp.contains("laboral estranger")) {
            return EmploymentCategory.ALTRE_PROFESSORAT;
        }
        if (emp.contains("interi")) {
            return EmploymentCategory.DESCONEGUDA;
        }
        if (isPdiEstable(emp)) {
            return EmploymentCategory.PDI_ESTABLE;
        }
        if (emp.contains("ordinari")
                || (emp.contains("postdoctoral") && emp.contains("projectes"))) {
            return EmploymentCategory.DOCTOR_PROJECTES;
        }
        if (isPtgas(emp, normalize(contract.staffType()))) {
            return EmploymentCategory.PTGAS;
        }
        return EmploymentCategory.DESCONEGUDA;
    }

    public boolean isExternalEntity(String entity) {
        if (entity == null || entity.isBlank()) {
            return false;
        }
        String norm = normalize(entity);
        return !UAB_WORD.matcher(norm).find()
                && !norm.contains("autonoma de barcelona");
    }

    // ------------------------------------------------------------------------------------------------
    // Dates del projecte
    // ------------------------------------------------------------------------------------------------

    public int resolveEffectiveDurationYears(ExtractedProposal proposal, Integer durationYearsOverride) {
        if (durationYearsOverride != null && durationYearsOverride > 0) {
            return durationYearsOverride;
        }
        if (proposal != null && proposal.durationYears() != null && proposal.durationYears() > 0) {
            return proposal.durationYears();
        }
        return DEFAULT_DURATION_YEARS;
    }

    /**
     * Data mínima de vinculació final dels membres de l'equip d'investigació: l'últim dia del projecte
     * (inici + durada - 1 dia; p. ex. inici 01/09/2027 i 3 anys → 31/08/2030).
     */
    public LocalDate resolveEffectiveProjectEndDate(
            ExtractedProposal proposal,
            LocalDate referenceDate,
            Integer durationYearsOverride) {
        LocalDate effectiveRef = referenceDate != null ? referenceDate : LocalDate.now();
        if (durationYearsOverride == null && proposal != null && proposal.expectedEndDate() != null) {
            return proposal.expectedEndDate();
        }
        LocalDate baseStart = (proposal != null && proposal.expectedStartDate() != null)
                ? proposal.expectedStartDate()
                : effectiveRef;
        return baseStart.plusYears(resolveEffectiveDurationYears(proposal, durationYearsOverride)).minusDays(1);
    }

    // ------------------------------------------------------------------------------------------------
    // Avaluació
    // ------------------------------------------------------------------------------------------------

    public ProposalValidationResponse evaluateProposal(
            ExtractedProposal proposal,
            List<PersonLookupMatch> matches,
            LocalDate referenceDate,
            Integer durationYearsOverride) {
        LocalDate effectiveRef = referenceDate != null ? referenceDate : LocalDate.now();
        int effectiveDuration = resolveEffectiveDurationYears(proposal, durationYearsOverride);
        LocalDate effectiveEnd = resolveEffectiveProjectEndDate(proposal, effectiveRef, durationYearsOverride);

        List<ExtractedMember> extractedMembers = proposal != null ? proposal.members() : List.of();
        List<MemberValidationResult> evaluatedMembers = new ArrayList<>(extractedMembers.size());

        for (int i = 0; i < extractedMembers.size(); i++) {
            ExtractedMember member = extractedMembers.get(i);
            PersonLookupMatch match = (matches != null && i < matches.size())
                    ? matches.get(i)
                    : notFoundMatch();
            evaluatedMembers.add(evaluateMember(member, match, effectiveRef, effectiveEnd));
        }

        SummaryCounts counts = computeCounts(evaluatedMembers);
        EligibilityStatus overall = computeOverallStatus(evaluatedMembers, counts);

        return new ProposalValidationResponse(
                proposal != null ? proposal.fileName() : null,
                proposal != null ? proposal.projectCode() : null,
                proposal != null ? proposal.acronym() : null,
                proposal != null ? proposal.title() : null,
                proposal != null ? proposal.durationYears() : null,
                proposal != null ? proposal.expectedStartDate() : null,
                proposal != null ? proposal.expectedEndDate() : null,
                proposal != null ? proposal.applicantEntity() : null,
                proposal != null ? proposal.extractionMethod() : ExtractionMethod.AEI_PARSER,
                effectiveRef,
                effectiveDuration,
                effectiveEnd,
                overall,
                counts,
                evaluatedMembers,
                proposal != null ? proposal.warnings() : List.of(),
                proposal != null ? proposal.rawTextPreview() : ""
        );
    }

    public MemberValidationResult evaluateMember(
            ExtractedMember member,
            PersonLookupMatch match,
            LocalDate referenceDate,
            LocalDate effectiveProjectEndDate) {
        LocalDate effectiveRef = referenceDate != null ? referenceDate : LocalDate.now();
        LocalDate effectiveEnd = effectiveProjectEndDate != null
                ? effectiveProjectEndDate
                : effectiveRef.plusYears(DEFAULT_DURATION_YEARS).minusDays(1);
        PersonLookupMatch safeMatch = match != null ? match : notFoundMatch();
        MemberRole role = member != null && member.role() != null ? member.role() : MemberRole.EQUIPO_INVESTIGACION;
        boolean externalEntity = member != null && isExternalEntity(member.entity());

        if (safeMatch.matchConfidence() == MatchConfidence.AMBIGU) {
            return buildResult(member, safeMatch, EmploymentCategory.DESCONEGUDA, EligibilityStatus.AVIS,
                    "AMBIGUOUS_PERSON_MATCH",
                    "Múltiples coincidències a Egreta — seleccioneu o reviseu manualment");
        }

        if (safeMatch.matchConfidence() == MatchConfidence.NO_TROBAT) {
            if (externalEntity) {
                return externalResult(member, safeMatch, role);
            }
            return buildResult(member, safeMatch, EmploymentCategory.DESCONEGUDA, EligibilityStatus.AVIS,
                    "PERSON_NOT_FOUND",
                    "Persona no trobada a la col·lecció Persons d'Egreta");
        }

        ContractSnapshot primary = safeMatch.primaryContract();
        if (primary == null) {
            if (externalEntity) {
                return externalResult(member, safeMatch, role);
            }
            EligibilityStatus noActiveStatus = (role == MemberRole.EQUIPO_TRABAJO)
                    ? EligibilityStatus.AVIS
                    : EligibilityStatus.NO_OK;
            String histDetails = formatHistoricalSuffix(safeMatch.latestHistoricalContract());
            return buildResult(member, safeMatch, EmploymentCategory.DESCONEGUDA, noActiveStatus,
                    "NO_ACTIVE_CONTRACT",
                    "Sense contracte vigent a Egreta a data " + es(effectiveRef) + histDetails);
        }

        EmploymentCategory category = classifyCategory(primary);
        RuleOutcome outcome = evaluateByCategoryAndRole(category, role, primary, effectiveEnd);
        outcome = applyAssociatExceptions(outcome, category, role, primary, safeMatch, externalEntity);

        EligibilityStatus finalStatus = outcome.status();
        String finalCode = outcome.code();
        String finalMessage = outcome.message();

        if (safeMatch.matchConfidence() == MatchConfidence.NOM_APROXIMAT && finalStatus == EligibilityStatus.OK) {
            finalStatus = EligibilityStatus.AVIS;
            finalMessage += " (concordança aproximada — confirmeu identitat)";
        }

        if (externalEntity) {
            String entityLabel = member.entity().trim();
            if (finalStatus == EligibilityStatus.OK) {
                finalStatus = EligibilityStatus.AVIS;
                finalCode = "EXTERNAL_ENTITY_DISCREPANCY";
                finalMessage = "Consta com a extern al PDF (" + entityLabel
                        + ") però té contracte vigent a la UAB — reviseu afiliació (" + finalMessage + ")";
            } else {
                finalMessage += " [Consta com a extern al PDF (" + entityLabel + "), però té contracte vigent a la UAB]";
            }
        }

        return buildResult(member, safeMatch, category, finalStatus, finalCode, finalMessage);
    }

    private RuleOutcome evaluateByCategoryAndRole(
            EmploymentCategory category,
            MemberRole role,
            ContractSnapshot contract,
            LocalDate minLinkageEnd) {
        Rule rule = RULES.get(category);
        String term = displayTerm(contract);
        String roleLabel = roleLabel(role);

        if (category == EmploymentCategory.ADSCRIPCIO_RECERCA) {
            return new RuleOutcome(EligibilityStatus.AVIS, "ONLY_RESEARCH_AFFILIATION",
                    "Només consta 'Adscripció a recerca'; reviseu el contracte principal a Egreta");
        }
        if (category == EmploymentCategory.DESCONEGUDA) {
            return new RuleOutcome(EligibilityStatus.AVIS, "UNKNOWN_CATEGORY",
                    "Categoria laboral no prevista al document de criteris: '" + term + "' — reviseu manualment");
        }

        LocalDate end = contract.endDate();
        boolean endsBeforeMin = end != null && end.isBefore(minLinkageEnd);
        Level level = rule.levelFor(role);

        return switch (level) {
            case NO -> new RuleOutcome(EligibilityStatus.NO_OK, "INELIGIBLE_" + category.name(),
                    rule.title() + " (" + term + ") — no admès a " + roleLabel + " segons els criteris de participació");
            case CONSULT -> new RuleOutcome(EligibilityStatus.AVIS, "CHECK_REQUIRED",
                    rule.title() + " (" + term + ") — " + rule.conditionNote());
            case COMMITMENT -> endsBeforeMin
                    ? new RuleOutcome(EligibilityStatus.AVIS, "COMMITMENT_REQUIRED",
                    rule.title() + " (" + term + ") amb contracte fins " + es(end) + ", abans de la data mínima de vinculació ("
                            + es(minLinkageEnd) + ") — cal " + rule.conditionNote())
                    : new RuleOutcome(EligibilityStatus.OK, "ELIGIBLE_" + category.name(),
                    rule.title() + " (" + term + ") — admès a " + roleLabel);
            case SI -> (endsBeforeMin && role != MemberRole.EQUIPO_TRABAJO)
                    ? new RuleOutcome(EligibilityStatus.NO_OK, "CONTRACT_ENDS_BEFORE_MIN_DATE",
                    "Contracte (" + term + ") amb data de fi " + es(end) + " anterior a la data mínima de vinculació final ("
                            + es(minLinkageEnd) + ")")
                    : new RuleOutcome(EligibilityStatus.OK, "ELIGIBLE_" + category.name(),
                    rule.title() + " (" + term + ") — admès a " + roleLabel);
        };
    }

    /** Notes 2 i 3 del document: excepcions per a professorat associat / substitut (no mèdic). */
    private RuleOutcome applyAssociatExceptions(
            RuleOutcome outcome,
            EmploymentCategory category,
            MemberRole role,
            ContractSnapshot primary,
            PersonLookupMatch match,
            boolean externalEntity) {
        if (category != EmploymentCategory.ASSOCIAT && category != EmploymentCategory.SUBSTITUT) {
            return outcome;
        }
        if (role == MemberRole.EQUIPO_INVESTIGACION && match.activeContracts() != null) {
            for (ContractSnapshot other : match.activeContracts()) {
                if (other == primary) {
                    continue;
                }
                EmploymentCategory otherCategory = classifyCategory(other);
                Rule otherRule = RULES.get(otherCategory);
                if (otherCategory != EmploymentCategory.ADSCRIPCIO_RECERCA
                        && otherRule != null && otherRule.levelFor(role) == Level.SI) {
                    return new RuleOutcome(EligibilityStatus.AVIS, "ASSOCIAT_OTHER_LINK",
                            "Professorat associat/substitut, però consta una altra vinculació amb la UAB ("
                                    + displayTerm(other) + ") que podria permetre l'Equip d'Investigació — "
                                    + "cal document signat per l'IP que ho faci constar (nota 2)");
                }
            }
        }
        if (role == MemberRole.EQUIPO_TRABAJO && externalEntity) {
            return new RuleOutcome(EligibilityStatus.AVIS, "ASSOCIAT_OTHER_ENTITY",
                    "Professorat associat/substitut, però al PDF consta una altra entitat — "
                            + "verifiqueu que la vinculació amb aquesta li permeti participar a l'Equip de Treball (nota 3)");
        }
        return outcome;
    }

    /** Persones d'una altra entitat sense contracte vigent a la UAB (taula: «Personal sense vinculació»). */
    private MemberValidationResult externalResult(ExtractedMember member, PersonLookupMatch match, MemberRole role) {
        String entityLabel = member != null && member.entity() != null ? member.entity().trim() : "Externa";
        boolean foreign = member != null && Boolean.TRUE.equals(member.foreignEntity());

        if (role == MemberRole.EQUIPO_TRABAJO) {
            return buildResult(member, match, EmploymentCategory.DESCONEGUDA, EligibilityStatus.EXTERN,
                    "EXTERNAL_ENTITY",
                    "Personal extern (" + entityLabel + ") — pot participar a l'Equip de Treball");
        }
        if (foreign) {
            return buildResult(member, match, EmploymentCategory.DESCONEGUDA, EligibilityStatus.NO_OK,
                    "EXTERNAL_FOREIGN_NOT_ELIGIBLE",
                    "Personal d'una entitat sense residència fiscal a Espanya (" + entityLabel + ") — només pot participar a l'Equip de Treball");
        }
        String roleText = role == MemberRole.IP ? "només com a co-IP" : "a l'Equip d'Investigació";
        return buildResult(member, match, EmploymentCategory.DESCONEGUDA, EligibilityStatus.AVIS,
                "EXTERNAL_AUTHORIZATION",
                "Personal d'una altra entitat (" + entityLabel + ") — pot participar " + roleText
                        + " amb autorització i compromís de vinculació de la seva entitat durant tot el període d'execució (nota 5)");
    }

    // ------------------------------------------------------------------------------------------------
    // Catàleg de criteris (generat a partir de la mateixa taula)
    // ------------------------------------------------------------------------------------------------

    public RuleCatalogResponse buildRuleCatalog() {
        List<RuleDescription> rules = new ArrayList<>();
        for (EmploymentCategory category : EmploymentCategory.values()) {
            Rule rule = RULES.get(category);
            if (rule == null) {
                continue;
            }
            rules.add(new RuleDescription(category.name(), rule.title(),
                    levelText(rule.ip()), levelText(rule.ei()), levelText(rule.et()), rule.notes()));
        }
        rules.add(new RuleDescription("EXTERNAL_SPANISH_ENTITY", "Personal d'una altra entitat espanyola (diferent de la UAB)",
                "AVÍS (només co-IP, amb autorització i compromís)", "AVÍS (autorització i compromís)", "EXTERN (OK)",
                "Amb autorització i compromís de vinculació de la seva entitat durant tot el període d'execució (nota 5)."));
        rules.add(new RuleDescription("EXTERNAL_FOREIGN_ENTITY", "Personal d'entitats de recerca sense residència fiscal a Espanya",
                "NO", "NO", "EXTERN (OK)",
                "Només poden participar a l'Equip de Treball. Si el PDF no indica que l'entitat és estrangera, es tracta com a entitat espanyola (AVÍS)."));
        rules.add(new RuleDescription("NO_ACTIVE_CONTRACT", "Sense contracte vigent a la data de referència",
                "NO", "NO", "AVÍS", "Es mostra el darrer contracte històric registrat a Egreta."));
        rules.add(new RuleDescription("PERSON_NOT_FOUND", "Persona no trobada a Egreta (entitat UAB o sense entitat)",
                "AVÍS", "AVÍS", "AVÍS", "No hi ha cap coincidència per NIF ni per nom; cal revisar manualment."));
        rules.add(new RuleDescription("AMBIGUOUS_PERSON_MATCH", "Coincidència ambigua (múltiples candidats)",
                "AVÍS", "AVÍS", "AVÍS", "Mai es tria un homònim a l'atzar; es mostren fins a 5 candidats per revisar."));

        List<String> generalNotes = List.of(
                "1. La data prevista d'inici dels projectes és l'1 de setembre de 2027; la data mínima de vinculació final dels membres de "
                        + "l'equip d'investigació és el 31 d'agost de 2030 (projecte de tres anys). Es calcula com a inici + durada − 1 dia.",
                "2. No poden participar a l'Equip de Treball les persones amb relació funcionarial, estatutària, laboral o qualsevol altre "
                        + "vincle professional amb l'entitat sol·licitant o amb una altra entitat susceptible de ser beneficiària (art. 7).",
                "3. Professorat associat/substitut (no mèdic): la UAB no n'accepta la participació ni a l'Equip d'Investigació ni a "
                        + "l'Equip de Treball, llevat d'una altra vinculació que ho permeti.",
                "4. (Només informatiu) Els tècnics dels Serveis Cientificotècnics no poden participar en projectes que no siguin liderats "
                        + "pel director o per un tècnic del propi servei o d'un altre SCT. No es pot comprovar automàticament.",
                "5. (Només informatiu) Les entitats dels IP i de l'equip d'investigació han d'estar registrades al Sistema d'Entitats (SISEN).",
                "6. (Només informatiu) Projectes de tipus A: la data d'obtenció del grau de doctor/a ha d'estar entre l'1/1/2016 i el "
                        + "31/12/2024, ampliable per les situacions de l'article 8.3.c).",
                "La data de referència és la data de tancament del termini de la convocatòria triada; determina quins contractes són vigents."
        );

        List<CategoryDefinition> categories = List.of(
                new CategoryDefinition(EmploymentCategory.PDI_ESTABLE, "Professorat indefinit",
                        "Catedràtic, titular, agregat, director d'investigació i ICREA.",
                        List.of("Catedràtic/a d'universitat", "Professorat titular d'universitat", "Agregat/da contractat doctor/a", "Personal investigador ICREA")),
                new CategoryDefinition(EmploymentCategory.LECTOR, "Professor lector",
                        "Amb compromís de continuïtat.", List.of("Professor/a lector/a ajudant doctor/a")),
                new CategoryDefinition(EmploymentCategory.EMERIT, "Emèrit / Beatriu de Pinós",
                        "Amb compromís de vinculació del Departament durant tot el període d'execució.",
                        List.of("Professorat emèrit laboral", "Investigadors/es programa Beatriu de Pinós")),
                new CategoryDefinition(EmploymentCategory.ASSOCIAT, "Professor associat (no mèdic)",
                        "Vinculació de tipus docent; la UAB no n'accepta la participació.",
                        List.of("Professor/a associat/da laboral", "Professor/a associat/da d'infermeria")),
                new CategoryDefinition(EmploymentCategory.SUBSTITUT, "Professor substitut (no mèdic)",
                        "Mateix tractament que l'associat no mèdic.", List.of("Professor/a substitut/a")),
                new CategoryDefinition(EmploymentCategory.ASSOCIAT_MEDIC, "Professor associat / substitut mèdic",
                        "Equip d'Investigació amb compromís del Departament.", List.of("Associat/da mèdic/a laboral")),
                new CategoryDefinition(EmploymentCategory.INVESTIGADOR_ACREDITAT, "Investigador acreditat",
                        "Ramón y Cajal, Beatriz Galindo, Serra Húnter, distingit, IVU i TSR LG1 acreditat.",
                        List.of("Investigadors/es programa Ramón Y Cajal", "Beatriz de Galindo", "Investigador/a doctor distingit",
                                "Personal investigador vinculat", "TSR Acreditat")),
                new CategoryDefinition(EmploymentCategory.JUAN_DE_LA_CIERVA, "Juan de la Cierva",
                        "Els criteris depenen de si està acreditat I3/R3, dada que Egreta no recull.",
                        List.of("Investigadors/es programa Juan de La Cierva")),
                new CategoryDefinition(EmploymentCategory.ALTRE_PROFESSORAT, "Convidat / col·laborador / honorari",
                        "Només Equip de Treball.",
                        List.of("Professor/a visitant laboral", "Professor/a Honorari/a", "Professor/a col·laborador/a permanent")),
                new CategoryDefinition(EmploymentCategory.PREDOCTORAL, "Predoctoral / alumnes de doctorat",
                        "Només Equip de Treball.",
                        List.of("Estudiant de doctorat", "Formació personal investigador FPI", "Investigador en Formació FI-JOAN ORÓ")),
                new CategoryDefinition(EmploymentCategory.DOCTOR_PROJECTES, "Doctor contractat amb càrrec a projectes / ordinari",
                        "Només Equip de Treball.",
                        List.of("Personal investigador postdoctoral projectes", "Investigador/a ordinari/a")),
                new CategoryDefinition(EmploymentCategory.TSR, "TSR no acreditat",
                        "Tècnic de suport a la recerca LG2, LG3 o LG1 no acreditat: només Equip de Treball.",
                        List.of("Tècnic/a de suport a la recerca", "Tècnic/a superior suport a la recerca")),
                new CategoryDefinition(EmploymentCategory.PTGAS, "Resta de PTGAS",
                        "Personal no recollit al document de criteris.",
                        List.of("Director/a de servei", "Tècnic/a superior laboral"))
        );

        return new RuleCatalogResponse(DEFAULT_DURATION_YEARS, SOURCE_DOCUMENT, generalNotes, rules, categories);
    }

    private static String levelText(Level level) {
        return switch (level) {
            case SI -> "SÍ";
            case NO -> "NO";
            case COMMITMENT -> "SÍ amb compromís (AVÍS si el contracte acaba abans de la data mínima)";
            case CONSULT -> "AVÍS (consultar)";
        };
    }

    private static String roleLabel(MemberRole role) {
        return switch (role) {
            case IP -> "IP/co-IP";
            case EQUIPO_INVESTIGACION -> "l'Equip d'Investigació";
            case EQUIPO_TRABAJO -> "l'Equip de Treball";
        };
    }

    // ------------------------------------------------------------------------------------------------
    // Utilitats
    // ------------------------------------------------------------------------------------------------

    private MemberValidationResult buildResult(
            ExtractedMember member,
            PersonLookupMatch match,
            EmploymentCategory category,
            EligibilityStatus status,
            String reasonCode,
            String reasonMessage) {
        return new MemberValidationResult(
                member,
                match.matchConfidence(),
                match.matchedPersonUuid(),
                match.matchedPureId(),
                match.matchedFullName(),
                match.egretaEditorUrl(),
                match.primaryContract(),
                match.activeContracts(),
                match.latestHistoricalContract(),
                match.ambiguousCandidates(),
                category,
                status,
                reasonCode,
                reasonMessage
        );
    }

    private SummaryCounts computeCounts(List<MemberValidationResult> members) {
        int ok = 0;
        int avis = 0;
        int noOk = 0;
        int extern = 0;
        for (MemberValidationResult m : members) {
            switch (m.status()) {
                case OK -> ok++;
                case AVIS -> avis++;
                case NO_OK -> noOk++;
                case EXTERN -> extern++;
            }
        }
        return new SummaryCounts(members.size(), ok, avis, noOk, extern);
    }

    private EligibilityStatus computeOverallStatus(List<MemberValidationResult> members, SummaryCounts counts) {
        if (counts.noOk() > 0) {
            return EligibilityStatus.NO_OK;
        }
        if (members.isEmpty() || counts.avis() > 0) {
            return EligibilityStatus.AVIS;
        }
        return EligibilityStatus.OK;
    }

    private PersonLookupMatch notFoundMatch() {
        return new PersonLookupMatch(MatchConfidence.NO_TROBAT, null, null, null, null, null, List.of(), null, List.of());
    }

    private String formatHistoricalSuffix(ContractSnapshot hist) {
        if (hist == null) {
            return "";
        }
        String term = displayTerm(hist);
        String end = hist.endDate() != null ? es(hist.endDate()) : "sense data de fi";
        return " (darrer: " + term + ", fi " + end + ")";
    }

    private String displayTerm(ContractSnapshot contract) {
        if (contract.employmentType() != null && !contract.employmentType().isBlank()) {
            return contract.employmentType();
        }
        if (contract.contractType() != null && !contract.contractType().isBlank()) {
            return contract.contractType();
        }
        return "Sense categoria";
    }

    private static final java.time.format.DateTimeFormatter ES_DATE =
            java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** Data en format espanyol dd/MM/aaaa per als missatges mostrats a l'usuari. */
    private static String es(LocalDate date) {
        return date == null ? "" : ES_DATE.format(date);
    }

    private static boolean containsWord(String text, String word) {
        return Pattern.compile("\\b" + Pattern.quote(word) + "\\b").matcher(text).find();
    }

    private boolean isPredoctoral(String emp) {
        return emp.contains("predoctoral")
                || emp.contains("en formaci")
                || emp.contains("formacio personal")
                || emp.contains("estudiant de doctorat")
                || emp.contains("doctorant")
                || containsWord(emp, "fpi")
                || containsWord(emp, "fpu")
                || emp.contains("fi-joan")
                || emp.contains("fi-sdur")
                || emp.contains("fi-generalitat")
                || emp.contains("fiap-")
                || emp.contains("novell")
                || emp.contains("la caixa")
                || emp.contains("becari")
                || containsWord(emp, "pif")
                || emp.contains("senacyt")
                || emp.contains("govern basc");
    }

    private boolean isPdiEstable(String emp) {
        return emp.contains("catedr")
                || emp.contains("titular")
                || emp.contains("agregat")
                || emp.contains("director/a investigaci")
                || emp.contains("icrea");
    }

    private boolean isPtgas(String emp, String st) {
        return emp.contains("tecnic")
                || emp.contains("administratiu")
                || emp.contains("auxiliar")
                || emp.contains("cos de gestio")
                || emp.contains("cos tecnic")
                || emp.contains("director/a de servei")
                || emp.contains("director/a d'oficina")
                || emp.contains("cap d'unitat")
                || emp.contains("bibliotecar")
                || emp.contains("oficial")
                || emp.contains("vicegerent")
                || st.contains("no academic");
    }

    private String normalize(String input) {
        if (input == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(input, Normalizer.Form.NFKD);
        return COMBINING_MARKS.matcher(decomposed).replaceAll("")
                .toLowerCase(Locale.ROOT)
                .trim();
    }

    private record RuleOutcome(EligibilityStatus status, String code, String message) {}
}
