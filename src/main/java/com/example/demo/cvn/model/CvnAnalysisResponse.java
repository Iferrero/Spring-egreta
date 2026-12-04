package com.example.demo.cvn.model;

import java.util.List;
import java.util.Map;

/**
 * Full analysis response returned by POST /api/cvn/analyze.
 */
public record CvnAnalysisResponse(
        CvnProfile profile,
        ExtractionSource extractionSource,
        int totalItems,
        Map<PureEntityType, Long> byPureType,
        Map<DuplicateStatus, Long> byDuplicateStatus,
        List<String> warnings,
        List<CvnAnalyzedItem> items
) {
}
