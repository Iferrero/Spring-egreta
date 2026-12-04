package com.example.demo.cvn.parser;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Human-readable Spanish labels for FECYT CVN section and field codes.
 */
public final class CvnCodeDictionary {

    public static final Map<String, String> SECTIONS;
    public static final Map<String, String> FIELDS;

    static {
        Map<String, String> s = new LinkedHashMap<>();
        s.put("010.010.000.000", "Situación profesional actual");
        s.put("010.020.000.000", "Cargos y actividades anteriores");
        s.put("010.040.000.000", "Resumen de la actividad profesional");
        s.put("020.010.010.000", "Titulación universitaria (1º/2º ciclo, Grado)");
        s.put("020.010.020.000", "Doctorados");
        s.put("020.010.030.000", "Otra formación universitaria de posgrado");
        s.put("020.020.000.000", "Formación especializada y continuada");
        s.put("020.050.000.000", "Cursos/seminarios de mejora docente recibidos");
        s.put("020.060.000.000", "Conocimiento de idiomas");
        s.put("030.010.000.000", "Formación académica impartida");
        s.put("030.030.000.000", "Dirección de tesis y trabajos académicos");
        s.put("030.050.000.000", "Tutorías académicas de estudiantes");
        s.put("030.060.000.000", "Cursos y seminarios impartidos");
        s.put("030.100.010.000", "Aportaciones relevantes de docencia");
        s.put("030.110.000.000", "Otros méritos de docencia");
        s.put("030.120.000.000", "Pluralidad e interdisciplinariedad docente");
        s.put("050.010.000.000", "Grupos/equipos de investigación");
        s.put("050.020.010.000", "Proyectos de I+D+i financiados");
        s.put("050.030.020.000", "Actividades especializadas y transferencia");
        s.put("060.010.000.000", "Indicadores de producción científica");
        s.put("060.010.010.000", "Publicaciones, documentos científicos y técnicos");
        s.put("060.010.020.000", "Trabajos presentados en congresos");
        s.put("060.010.030.000", "Trabajos en jornadas, seminarios y talleres");
        s.put("060.010.050.000", "Estancias en centros públicos o privados");
        s.put("060.010.060.000", "Otros méritos de producción científica");
        s.put("060.020.010.000", "Comités científicos, técnicos y/o asesores");
        s.put("060.020.030.000", "Organización de actividades de I+D+i");
        s.put("060.020.050.000", "Foros y comités nacionales e internacionales");
        s.put("060.020.060.000", "Evaluación y revisión de proyectos y artículos");
        s.put("060.030.010.000", "Premios, menciones y distinciones");
        s.put("060.030.020.000", "Sociedades científicas y asociaciones");
        s.put("060.030.030.000", "Ayudas y becas obtenidas");
        s.put("060.030.040.000", "Estancias en centros");
        s.put("060.030.050.000", "Ayudas y becas obtenidas");
        s.put("070.010.000.000", "Resumen libre del currículum");
        s.put("070.050.010.000", "Indicadores generales / Méritos de liderazgo");
        SECTIONS = Collections.unmodifiableMap(s);

        Map<String, String> f = new LinkedHashMap<>();
        f.put("000.010.000.010", "Apellidos");
        f.put("000.010.000.020", "Nombre");
        f.put("000.010.000.110", "DNI / NIE");
        f.put("000.010.000.130", "ORCID");
        f.put("000.010.000.260", "Identificador externo (ORCID/Scopus)");
        f.put("060.010.010.010", "Título");
        f.put("060.010.010.140", "Fecha de publicación");
        f.put("060.010.010.190", "ISSN");
        f.put("060.010.010.200", "ISBN");
        f.put("060.010.010.210", "DOI / Identificador");
        f.put("060.010.010.220", "DOI / Enlace");
        f.put("060.010.010.230", "Handle / URL");
        f.put("050.020.010.010", "Nombre del proyecto");
        f.put("050.020.010.090", "Código según financiadora");
        f.put("050.020.010.100", "Entidad");
        f.put("050.020.010.250", "Programa / Convocatoria");
        f.put("050.020.010.270", "Fecha de inicio");
        f.put("050.020.010.280", "Fecha de fin");
        f.put("050.020.010.420", "Explicación narrativa");
        FIELDS = Collections.unmodifiableMap(f);
    }

    private CvnCodeDictionary() {
    }

    public static String sectionName(String code) {
        if (code == null || code.isBlank()) {
            return "Sección CVN";
        }
        String exact = SECTIONS.get(code.trim());
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, String> entry : SECTIONS.entrySet()) {
            String prefix = entry.getKey().replaceAll("000\\.000$", "").replaceAll("000$", "");
            if (!prefix.isBlank() && code.startsWith(prefix)) {
                return entry.getValue();
            }
        }
        return "Sección " + code;
    }

    public static String fieldLabel(String code) {
        if (code == null || code.isBlank()) {
            return "Campo";
        }
        String trimmed = code.trim();
        String exact = FIELDS.get(trimmed);
        if (exact != null) {
            return exact;
        }
        int lastDot = trimmed.lastIndexOf('.');
        String suffix = lastDot >= 0 ? trimmed.substring(lastDot) : trimmed;
        return switch (suffix) {
            case ".010" -> "Título / Nombre";
            case ".020" -> "Entidad / Descripción";
            case ".030", ".040", ".110", ".120" -> "Tipo / Categoría";
            case ".050" -> "País / Ámbito";
            case ".060", ".080" -> "Ciudad / Entidad";
            case ".070" -> "Financiador / Idioma";
            case ".090" -> "Código / Referencia";
            case ".100" -> "Entidad";
            case ".130", ".180", ".310" -> "Año";
            case ".140", ".170" -> "Fecha / Nombre";
            case ".190" -> "Duración / ISSN";
            case ".200" -> "ISBN / Otros";
            case ".210" -> "Dedicación / DOI";
            case ".250", ".420" -> "Descripción";
            case ".270" -> "Fecha de inicio";
            case ".280" -> "Fecha de fin";
            default -> "Campo " + trimmed;
        };
    }
}
