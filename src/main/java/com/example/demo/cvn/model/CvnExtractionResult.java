package com.example.demo.cvn.model;

import java.util.List;

/**
 * Result of extracting raw CVN-XML from an uploaded PDF or XML file.
 */
public record CvnExtractionResult(
        ExtractionSource source,
        String xmlContent,
        List<String> diagnostics
) {
}
