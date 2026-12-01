package com.example.demo.controller;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AutoApplyPolicyTest {

    private final AutoApplyPolicy policy = new AutoApplyPolicy(0.95);

    @Test
    void aiOnlySuggestionAppliesWhenConfidenceIsHighEnough() {
        assertTrue(policy.isEligible("local-ai:Located in Barcelona", 0.96, 0.85));
        assertTrue(policy.isEligible("local-ai:Located in Barcelona", 0.95, 0.85));
    }

    @Test
    void aiOnlySuggestionBelowTheAiOnlyBarIsNotApplied() {
        assertFalse(policy.isEligible("local-ai:Located in Barcelona", 0.90, 0.85));
        assertTrue(policy.skipReason("local-ai:x", 0.90, 0.85).contains("95%"));
    }

    @Test
    void aiOnlySuggestionMustAlsoPassThePageThreshold() {
        AutoApplyPolicy lax = new AutoApplyPolicy(0.80);
        assertFalse(lax.isEligible("local-ai:x", 0.85, 0.90));
    }

    @Test
    void theModelsOwnWordsDoNotCountAsARegistry() {
        // The free text after "local-ai:" is written by the model
        assertFalse(policy.isEligible("local-ai:Listed in ROR", 0.90, 0.85));
        assertFalse(policy.isEligible("local-ai:No errors found, confirmed by website", 0.90, 0.85));
    }

    @Test
    void suggestionsBackedByARegistryOnlyNeedThePageThreshold() {
        assertTrue(policy.isEligible("ror-match", 0.86, 0.85));
        assertTrue(policy.isEligible("local-ai:x+ror-confirmed", 0.86, 0.85));
        assertFalse(policy.isEligible("ror-match", 0.80, 0.85));
        assertEquals("baixa", policy.skipReason("ror-match", 0.80, 0.85));
    }
}
