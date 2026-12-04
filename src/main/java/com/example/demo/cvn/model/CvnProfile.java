package com.example.demo.cvn.model;

/**
 * Researcher profile extracted from the CVN header/identification section.
 */
public record CvnProfile(
        String fullName,
        String firstName,
        String lastName,
        String orcid,
        String currentAffiliation,
        String currentRole,
        String egretaPersonUuid
) {
    public CvnProfile withEgretaPersonUuid(String uuid) {
        return new CvnProfile(fullName, firstName, lastName, orcid, currentAffiliation, currentRole, uuid);
    }
}
