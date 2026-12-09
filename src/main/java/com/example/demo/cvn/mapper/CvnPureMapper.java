package com.example.demo.cvn.mapper;

import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.PureEntityType;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * Declarative mapper from FECYT CVN-XML section codes/labels to Pure entity types,
 * aligned with Egreta's official CvnMappingConfiguration XML.
 */
@Component
public class CvnPureMapper {

    private record Rule(String codePrefix, PureEntityType type, String subtype, boolean loadable, String reason) {
    }

    private static final List<Rule> RULES = List.of(
            // Producción científica y tecnológica
            new Rule("060.010.010", PureEntityType.RESEARCH_OUTPUT, "research_publication", true, "Publicación científica/técnica (SCIENTIFIC_AND_TECHNICAL_DOCUMENTS)"),
            new Rule("060.010.020", PureEntityType.ACTIVITY, "conference", true, "Trabajo presentado en congreso (WORKS_SUBMITTED_TO_NATIONAL_INTERNATIONAL_CONFERENCES)"),
            new Rule("060.010.030", PureEntityType.ACTIVITY, "seminar", true, "Jornada, seminario o taller (WORKS_SUBMITTED_TO_NATIONAL_INTERNATIONAL_SEMINARS)"),
            new Rule("060.010.040", PureEntityType.ACTIVITY, "dissemination", true, "Otra actividad de difusión (OTHER_DISSEMINATION_ACTIVITIES)"),
            new Rule("060.010.050", PureEntityType.ACTIVITY, "visitother", true, "Estancia en centro público o privado (STAYS_IN_PUBLIC_OR_PRIVATE_RD_CENTRES)"),
            new Rule("060.010.060", PureEntityType.PROFILE_ONLY, "general_quality", false, "Indicadores generales de calidad (campo de perfil en Pure)"),
            new Rule("060.010.000", PureEntityType.PROFILE_ONLY, "quality_indicators", false, "Indicadores bibliométricos (Índice H)"),
            // Gestión I+D+i y comités
            new Rule("060.020.010", PureEntityType.ACTIVITY, "membership_committee", true, "Comité científico, técnico o asesor (SCIENTIFIC_TECHNICAL_ASSESSMENT_COMMITTEES)"),
            new Rule("060.020.020", PureEntityType.ACTIVITY, "hostvisitor_collaboration", true, "Otra colaboración con investigadores (OTHER_COLLABORATION_ACTIVITIES)"),
            new Rule("060.020.030", PureEntityType.ACTIVITY, "attendance_organising", true, "Organización de actividad I+D+i (ORGANIZATION_RD_ACTIVITIES)"),
            new Rule("060.020.040", PureEntityType.ACTIVITY, "rd_management", true, "Gestión de I+D+i (RD_MANAGEMENT)"),
            new Rule("060.020.050", PureEntityType.ACTIVITY, "forum_committee", true, "Foro o comité nacional/internacional (NATIONAL_AND_INTERNATIONAL_FORUMS_AND_COMMITTEES)"),
            new Rule("060.020.060", PureEntityType.ACTIVITY, "evaluation_peer_review", true, "Evaluación/revisión de proyectos o artículos (EVALUATION_RD_PROJECTS)"),
            new Rule("060.020", PureEntityType.ACTIVITY, "committee_or_eval", true, "Gestión I+D+i o comité"),
            // Otros méritos (OJO: en config Egreta 060.030.010 son becas/ayudas y 060.030.050 son premios)
            new Rule("060.030.010", PureEntityType.AWARD, "grant_scholarship", true, "Ayuda o beca obtenida (OBTAINED_GRANTS_SCHOLARSHIPS)"),
            new Rule("060.030.020", PureEntityType.ACTIVITY, "membership_society", true, "Sociedad científica o asociación (SCIENTIFIC_SOCIETIES_PROFESSIONAL_ASSOCIATIONS)"),
            new Rule("060.030.030", PureEntityType.ACTIVITY, "editorial_council", true, "Consejo editorial (EDITORIAL_COUNCILS)"),
            new Rule("060.030.040", PureEntityType.ACTIVITY, "cooperation_network", true, "Red de cooperación (CO_OPERATION_NETWORKS)"),
            new Rule("060.030.050", PureEntityType.PRIZE, "prize_distinction", true, "Premio, mención o distinción (PRIZES_MENTIONS_DISTINCTIONS)"),
            new Rule("060.030.060", PureEntityType.PRIZE, "other_distinction", true, "Otra distinción profesional (PRIZES_OTHER_DISTINCTIONS)"),
            new Rule("060.030.070", PureEntityType.PRIZE, "research_period", true, "Período de actividad investigadora/docente (PRIZES_PERIODS_OF_RESEARCH_ACTIVITY)"),
            new Rule("060.030.080", PureEntityType.PRIZE, "teaching_innovation_prize", true, "Premio de innovación docente (PRIZES_FIELD_TEACHING)"),
            new Rule("060.030.090", PureEntityType.PRIZE, "obtained_accreditation", true, "Acreditación o reconocimiento obtenido (PRIZES_OBTAINED_ACCREDITATIONS)"),
            new Rule("060.030.100", PureEntityType.ACTIVITY, "other_achievements", true, "Resumen de otros méritos (SUMMARY_OF_OTHER_ACHIEVEMENTS)"),
            // Proyectos, contratos, grupos y propiedad industrial
            new Rule("050.010", PureEntityType.AWARD, "uab_research_group", true, "Grupo/equipo de I+D (RESEARCH_AND_DEVELOPMENT_GROUPS_TEAMS -> Award en Pure)"),
            new Rule("050.020.030", PureEntityType.RESEARCH_OUTPUT, "exhibition_artistic", true, "Proyecto artístico supervisado (SUPERVISED_ARTISTIC_PROJECTS)"),
            new Rule("050.020.020", PureEntityType.PROJECT, "non_competitive_contract", true, "Contrato/convenio no competitivo (RD_NON_COMPETITIVE_CONTRACTS_AGREEMENTS_PROJECTS)"),
            new Rule("050.020", PureEntityType.PROJECT, "competitive_project", true, "Proyecto I+D+i competitivo (SCIENTIFIC_OR_TECHNOLOGICAL_ACTIVITIES)"),
            new Rule("050.030.010", PureEntityType.RESEARCH_OUTPUT, "patent", true, "Propiedad industrial e intelectual (INDUSTRIAL_AND_INTELLECTUAL_PROPERTY)"),
            new Rule("050.030.020", PureEntityType.RESEARCH_OUTPUT, "technological_result", true, "Resultado tecnológico/transferencia (TECHNOLOGICAL_RESULTS)"),
            new Rule("050.030", PureEntityType.PROJECT, "contract", true, "Contrato o convenio I+D+i"),
            // Actividad docente
            new Rule("030.010", PureEntityType.ACTIVITY, "general_teaching", true, "Experiencia docente (TEACHING_EXPERIENCE)"),
            new Rule("030.040", PureEntityType.ACTIVITY, "thesis_supervision", true, "Dirección de tesis o TFG/TFM (EXPERIENCE_SUPERVISING_THESES)"),
            new Rule("030.050", PureEntityType.ACTIVITY, "tutoring", true, "Tutoría académica de estudiantes (TUTORING_ACTIVITY)"),
            new Rule("030.060", PureEntityType.ACTIVITY, "teacher_training", true, "Docencia para formación del profesorado (TEACHING_EXPERIENCE_TEACHER_TRAINING)"),
            new Rule("030.070", PureEntityType.RESEARCH_OUTPUT, "teaching_publication", true, "Publicación educativa o pedagógica (EDUCATIONAL_PEDAGOGICAL_DOCUMENTS)"),
            new Rule("030.080", PureEntityType.AWARD, "innovative_teaching_project", true, "Proyecto de innovación docente (INNOVATIVE_TEACHING_PROJECT)"),
            new Rule("030.090", PureEntityType.ACTIVITY, "teaching_conference", true, "Congreso de formación docente (TEACHER_TRAINING_CONFERENCE)"),
            new Rule("030.100", PureEntityType.ACTIVITY, "other_teaching_activity", true, "Otra actividad docente (TEACHING_ACTIVITY_OTHER)"),
            new Rule("030.110", PureEntityType.PROFILE_ONLY, "relevant_teaching", false, "Aportación docente relevante (campo de perfil en Pure)"),
            new Rule("030.120", PureEntityType.PROFILE_ONLY, "teaching_plurality", false, "Narrativa docente (campo de perfil en Pure)"),
            new Rule("030.", PureEntityType.ACTIVITY, "teaching", true, "Actividad docente impartida"),
            // Formación y perfil personal
            new Rule("020.050", PureEntityType.ACTIVITY, "education_improvement_course", true, "Curso de mejora docente (TEACHER_IMPROVEMENT_COURSES)"),
            new Rule("010.", PureEntityType.PROFILE_ONLY, "career", false, "Situación profesional (perfil en Pure)"),
            new Rule("020.", PureEntityType.PROFILE_ONLY, "education", false, "Formación académica o idiomas (perfil en Pure)"),
            new Rule("070.", PureEntityType.PROFILE_ONLY, "summary", false, "Resumen libre / méritos narrativos (perfil en Pure)")
    );

    public PureMappingResult map(CvnItem item) {
        if (item == null) {
            return new PureMappingResult(PureEntityType.PROFILE_ONLY, "unknown", false, "Ítem vacío");
        }
        String code = item.cvnSectionCode() == null ? "" : item.cvnSectionCode().trim();
        for (Rule rule : RULES) {
            if (code.startsWith(rule.codePrefix())) {
                String uriHint = resolvePureUriHint(rule.type(), item);
                String reason = uriHint.isBlank() ? rule.reason() : rule.reason() + " · " + uriHint;
                return new PureMappingResult(rule.type(), rule.subtype(), rule.loadable(), reason);
            }
        }

        String sectionLower = (item.cvnSectionName() == null ? "" : item.cvnSectionName()).toLowerCase(Locale.ROOT);
        if (sectionLower.contains("publicaci") || (item.identifiers() != null && item.identifiers().containsKey("doi"))) {
            return new PureMappingResult(PureEntityType.RESEARCH_OUTPUT, "article", true, "Inferido por sección/DOI");
        }
        if (sectionLower.contains("proyecto")) {
            return new PureMappingResult(PureEntityType.PROJECT, "project", true, "Inferido por sección de proyectos");
        }
        if (sectionLower.contains("premio")) {
            return new PureMappingResult(PureEntityType.PRIZE, "prize", true, "Inferido por sección de premios");
        }
        if (sectionLower.contains("beca") || sectionLower.contains("ayuda")) {
            return new PureMappingResult(PureEntityType.AWARD, "grant_fellowship", true, "Inferido por sección de ayudas/becas");
        }
        return new PureMappingResult(PureEntityType.ACTIVITY, "other_activity", true, "Actividad general por defecto");
    }

    private String resolvePureUriHint(PureEntityType type, CvnItem item) {
        if (item.rawFields() == null || item.rawFields().isEmpty()) {
            return "";
        }
        EgretaCvnConfigLoader cfg = EgretaCvnConfigLoader.loadDefault();
        String tableName = switch (type) {
            case RESEARCH_OUTPUT -> "CVN_PUBLICATION_A";
            case PRIZE -> "CVN_PRIZE_A";
            case ACTIVITY -> "CVN_EVENT_B";
            default -> null;
        };
        if (tableName == null) {
            return "";
        }
        for (String val : item.rawFields().values()) {
            List<String> uris = cfg.reverseLookup(tableName, val);
            if (!uris.isEmpty()) {
                return uris.get(0);
            }
        }
        return "";
    }
}
