package com.example.demo.plannacional.model;

import java.util.List;

/**
 * Catàleg de regles i paràmetres per defecte per al modal de criteris de validació.
 *
 * @param source       document de criteris del qual provenen les regles
 * @param generalNotes notes generals del document (algunes no es poden comprovar automàticament)
 */
public record RuleCatalogResponse(
        int defaultDurationYears,
        String source,
        List<String> generalNotes,
        List<RuleDescription> rules,
        List<CategoryDefinition> categoryDefinitions
) {
    public RuleCatalogResponse {
        generalNotes = generalNotes != null ? List.copyOf(generalNotes) : List.of();
        rules = rules != null ? List.copyOf(rules) : List.of();
        categoryDefinitions = categoryDefinitions != null ? List.copyOf(categoryDefinitions) : List.of();
    }
}
