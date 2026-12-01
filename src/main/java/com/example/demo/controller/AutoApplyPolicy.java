package com.example.demo.controller;

import java.util.Locale;

/**
 * When an auto-apply job may write a suggestion without manual review.
 *
 * <p>Every suggestion needs the confidence chosen on the page. A suggestion whose only source is the local AI also
 * needs {@code aiOnlyMinConfidence} (stricter by default): the model grades itself and tends to overstate it.
 * A suggestion backed by a registry (ROR, OpenAlex, Crossref, Scopus) or confirmed by one only needs the page's.
 */
public class AutoApplyPolicy {

    private final double aiOnlyMinConfidence;

    public AutoApplyPolicy(double aiOnlyMinConfidence) {
        this.aiOnlyMinConfidence = aiOnlyMinConfidence;
    }

    public boolean isEligible(String reason, double confidence, double pageThreshold) {
        if (confidence < pageThreshold) return false;
        return !isAiOnly(reason) || confidence >= aiOnlyMinConfidence;
    }

    /** Why a suggestion was not applied, for the job log. */
    public String skipReason(String reason, double confidence, double pageThreshold) {
        if (confidence < pageThreshold) return "baixa";
        if (isAiOnly(reason)) {
            return "nomes IA: cal >= " + Math.round(aiOnlyMinConfidence * 100) + "% o confirmacio d'una altra font";
        }
        return "cal revisio manual";
    }

    /**
     * A reason is "source[:free text]" parts joined by '+', e.g. "local-ai:Located in Barcelona+ror-confirmed".
     * Only the source of each part counts: the free text is written by the model, and a sentence like
     * "Listed in ROR" must not pass for a registry confirmation.
     */
    static boolean isAiOnly(String reason) {
        if (reason == null || reason.isBlank()) return false;
        boolean anyAi = false;
        for (String part : reason.split("\\+")) {
            String source = part.split(":", 2)[0].trim().toLowerCase(Locale.ROOT);
            if (source.isEmpty()) continue;
            if (source.equals("local-ai")) {
                anyAi = true;
            } else {
                return false; // another source backs (or confirms) the suggestion
            }
        }
        return anyAi;
    }
}
