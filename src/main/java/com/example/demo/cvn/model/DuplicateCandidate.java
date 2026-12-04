package com.example.demo.cvn.model;

import java.util.List;

/**
 * Candidate record in Egreta (MongoDB or Pure REST API) matching a CVN item.
 */
public record DuplicateCandidate(
        String uuid,
        String title,
        String pureType,
        Integer year,
        double matchScore,
        List<String> matchReasons,
        String source
) {
}
