package com.example.demo.cvn.model;

import java.util.List;

/**
 * Analyzed CVN item enriched with Pure entity mapping and Egreta duplicate candidates.
 */
public record CvnAnalyzedItem(
        CvnItem item,
        PureEntityType pureType,
        String suggestedSubtype,
        boolean loadable,
        String mappingReason,
        DuplicateStatus duplicateStatus,
        List<DuplicateCandidate> candidates
) {
}
