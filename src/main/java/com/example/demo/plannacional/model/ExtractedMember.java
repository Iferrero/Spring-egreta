package com.example.demo.plannacional.model;

/**
 * Membre de l'equip extret del PDF de sol·licitud oficial AEI/MICIU.
 *
 * @param foreignEntity {@code true} si el formulari indica que l'entitat és estrangera,
 *                      {@code false} si indica que no, {@code null} si el PDF no ho diu.
 */
public record ExtractedMember(
        MemberRole role,
        String fullName,
        String firstName,
        String lastName,
        String nif,
        String entity,
        String declaredLinkage,
        String rawLine,
        Boolean foreignEntity
) {
    public ExtractedMember(
            MemberRole role,
            String fullName,
            String firstName,
            String lastName,
            String nif,
            String entity,
            String declaredLinkage,
            String rawLine) {
        this(role, fullName, firstName, lastName, nif, entity, declaredLinkage, rawLine, null);
    }
}
