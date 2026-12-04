package com.example.demo.cvn.parser;

/**
 * Thrown when CVN-XML cannot be parsed safely or is malformed.
 */
public class CvnParseException extends RuntimeException {
    public CvnParseException(String message, Throwable cause) {
        super(message, cause);
    }

    public CvnParseException(String message) {
        super(message);
    }
}
