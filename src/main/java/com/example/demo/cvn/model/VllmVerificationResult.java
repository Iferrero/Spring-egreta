package com.example.demo.cvn.model;

/**
 * Structured verdict returned by on-demand vLLM duplicate verification.
 */
public record VllmVerificationResult(
        String verdict,
        double confidence,
        String explanation,
        boolean vllmUnavailable
) {
}
