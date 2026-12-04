package com.example.demo.cvn.model;

import java.util.List;

/**
 * Parsed CVN-XML payload containing researcher profile and extracted items.
 */
public record ParsedCvn(
        CvnProfile profile,
        List<CvnItem> items
) {
}
