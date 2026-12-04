package com.example.demo.cvn.model;

import java.util.List;
import java.util.Map;

/**
 * Normalized curriculum item parsed from CVN-XML.
 */
public record CvnItem(
        String itemId,
        String cvnSectionCode,
        String cvnSectionName,
        String title,
        List<String> authors,
        String date,
        Integer year,
        Map<String, String> identifiers,
        String organization,
        String funder,
        String role,
        String amount,
        Map<String, String> rawFields
) {
}
