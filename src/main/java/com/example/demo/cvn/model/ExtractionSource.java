package com.example.demo.cvn.model;

/**
 * Indicates where the CVN-XML payload was extracted from.
 */
public enum ExtractionSource {
    EMBEDDED_FILE,
    XMP_METADATA,
    DIRECT_XML,
    NOT_FOUND
}
