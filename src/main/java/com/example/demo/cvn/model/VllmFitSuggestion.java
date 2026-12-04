package com.example.demo.cvn.model;

/**
 * Structured suggestion from vLLM on where a PROFILE_ONLY / NOT_APPLICABLE CVN item might fit in Pure/Egreta.
 */
public record VllmFitSuggestion(
        String suggestedPureType,
        String suggestedSubtype,
        boolean fitsInEgreta,
        double confidence,
        String explanation,
        boolean vllmUnavailable
) {
}
