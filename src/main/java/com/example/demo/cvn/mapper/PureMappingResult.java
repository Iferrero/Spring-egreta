package com.example.demo.cvn.mapper;

import com.example.demo.cvn.model.PureEntityType;

/**
 * Target Pure entity classification for a CVN item.
 */
public record PureMappingResult(
        PureEntityType pureType,
        String suggestedSubtype,
        boolean loadable,
        String mappingReason
) {
}
