package com.example.demo.cvn.mapper;

import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.PureEntityType;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * Declarative mapper from FECYT CVN-XML section codes/labels to Pure entity types.
 */
@Component
public class CvnPureMapper {

    private record Rule(String codePrefix, PureEntityType type, String subtype, boolean loadable, String reason) {
    }

    private static final List<Rule> RULES = List.of(
            new Rule("060.010.010", PureEntityType.RESEARCH_OUTPUT, "article", true, "Publicación científica/técnica en CVN"),
            new Rule("060.010.020", PureEntityType.ACTIVITY, "conference", true, "Contribución/ponencia en congreso"),
            new Rule("060.010.030", PureEntityType.ACTIVITY, "seminar", true, "Jornada, seminario o taller"),
            new Rule("060.020", PureEntityType.ACTIVITY, "committee_or_eval", true, "Gestión I+D+i, comité o evaluación"),
            new Rule("060.030.010", PureEntityType.PRIZE, "prize", true, "Premio o distinción"),
            new Rule("060.030.020", PureEntityType.ACTIVITY, "membership", true, "Pertenencia a sociedad científica"),
            new Rule("060.030.030", PureEntityType.AWARD, "grant_fellowship", true, "Ayuda o beca obtenida"),
            new Rule("060.030.040", PureEntityType.ACTIVITY, "visit", true, "Estancia en centro público o privado"),
            new Rule("050.020", PureEntityType.PROJECT, "competitive_project", true, "Proyecto de I+D+i competitivo"),
            new Rule("050.030", PureEntityType.PROJECT, "contract", true, "Contrato o convenio I+D+i"),
            new Rule("050.010", PureEntityType.ACTIVITY, "research_group", true, "Grupo o equipo de investigación"),
            new Rule("030.030", PureEntityType.STUDENT_THESIS, "supervision", true, "Dirección de tesis o trabajos académicos"),
            new Rule("030.", PureEntityType.ACTIVITY, "teaching", true, "Actividad docente impartida"),
            new Rule("010.", PureEntityType.PROFILE_ONLY, "career", false, "Situación profesional (contexto de perfil)"),
            new Rule("020.", PureEntityType.PROFILE_ONLY, "education", false, "Formación académica o idiomas (contexto de perfil)")
    );

    public PureMappingResult map(CvnItem item) {
        if (item == null) {
            return new PureMappingResult(PureEntityType.PROFILE_ONLY, "unknown", false, "Ítem vacío");
        }
        String code = item.cvnSectionCode() == null ? "" : item.cvnSectionCode().trim();
        for (Rule rule : RULES) {
            if (code.startsWith(rule.codePrefix())) {
                return new PureMappingResult(rule.type(), rule.subtype(), rule.loadable(), rule.reason());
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
}
