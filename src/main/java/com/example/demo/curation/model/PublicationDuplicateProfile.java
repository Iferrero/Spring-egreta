package com.example.demo.curation.model;

import java.util.List;
import java.util.Set;

/**
 * Perfil lleuger i normalitzat d'una publicació de Researchoutputs per a la detecció de duplicats.
 */
public record PublicationDuplicateProfile(
        String uuid,
        Long pureId,
        String title,
        String subTitle,
        String combinedTitle,
        String normalizedTitle,
        String[] titleTokens,
        Integer year,
        String typeUri,
        String typeLabel,
        String typeDiscriminator,
        String workflowStep,
        Set<String> normalizedDois,
        Set<String> strongExternalIds,
        Set<String> internalAuthorUuids,
        Set<String> normalizedAuthorLastNames,
        String authorsDisplay,
        String journalUuid,
        String journalTitle,
        String issn,
        String volume,
        String pages,
        boolean hasAbstract,
        boolean hasOpenAccessOrFile,
        String managingOrgUuid,
        int completenessScore,
        List<String> previousUuids
) {}
