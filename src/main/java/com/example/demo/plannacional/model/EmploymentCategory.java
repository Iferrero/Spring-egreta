package com.example.demo.plannacional.model;

/**
 * Classificació normalitzada de la categoria laboral a Egreta, alineada amb les files de la taula del document
 * «Participació en projectes de Generació de Coneixement 2026».
 */
public enum EmploymentCategory {
    /** Catedràtic, titular, agregat, director d'investigació, ICREA. */
    PDI_ESTABLE,
    /** Professor lector (amb compromís de continuïtat). */
    LECTOR,
    /** Professor emèrit i Beatriu de Pinós. */
    EMERIT,
    /** Professor associat (no mèdic). */
    ASSOCIAT,
    /** Professor substitut (no mèdic). */
    SUBSTITUT,
    /** Professor associat / substitut mèdic. */
    ASSOCIAT_MEDIC,
    /** Ramón y Cajal, Beatriz Galindo, Serra Húnter, distingit, IVU, TSR LG1 acreditat. */
    INVESTIGADOR_ACREDITAT,
    /** Juan de la Cierva (acreditat o no acreditat I3/R3: Egreta no ho distingeix). */
    JUAN_DE_LA_CIERVA,
    /** Professor convidat / col·laborador / honorari (i jubilat). */
    ALTRE_PROFESSORAT,
    /** Personal predoctoral en formació i alumnes de doctorat. */
    PREDOCTORAL,
    /** Personal doctor contractat amb càrrec a projectes i investigador ordinari. */
    DOCTOR_PROJECTES,
    /** Tècnic de suport a la recerca no acreditat (LG2, LG3, LG1 no acreditat). */
    TSR,
    /** Resta de PTGAS (no recollit al document). */
    PTGAS,
    ADSCRIPCIO_RECERCA,
    DESCONEGUDA
}
