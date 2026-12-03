package com.example.demo.controller;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Decides, for one organization of the unified auto-apply job, which fields to evaluate and which suggestion each one
 * gets, asking every source at most once for all the fields together.
 *
 * <p>Order (the same the three separate jobs used): ROR (kept when confident, &gt;= 0.85); then Scopus, only for the
 * country and only while it is unresolved; then {@code inferBestMetadata} (OpenAlex, Crossref, Wikidata, AI...) once,
 * for every field still below the threshold, replacing a candidate only when it improves it.
 */
public final class MetadataAutoApplyPlanner {

    private MetadataAutoApplyPlanner() {}

    /** Minimum confidence for a registry (ROR) answer to be taken as a candidate at all. */
    static final double REGISTRY_MIN_CONFIDENCE = 0.85;

    public enum Field {
        COUNTRY("country", "País"),
        TYPE("type", "Tipus"),
        FUNDING("funding", "Finançament");

        private final String key;
        private final String label;

        Field(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public String key() {
            return key;
        }

        /** Catalan label for the job log. */
        public String label() {
            return label;
        }
    }

    /** A suggested value for one field, with the confidence and the source trail ("reason"). */
    public record Suggestion(String label, double confidence, String reason) {
        boolean isPresent() {
            return label != null && !label.isBlank();
        }
    }

    private static boolean isTest(String env) {
        return env != null && env.trim().equalsIgnoreCase("test");
    }

    /**
     * Mongo database the job reads and writes for an environment: Test (egretat) works on kraken_test, Production
     * (egreta) on kraken. Before, a Test run sent the change to egretat but saved it into kraken (production).
     */
    public static String databaseFor(String env) {
        return isTest(env) ? "kraken_test" : "kraken";
    }

    /**
     * File listing the organizations already evaluated for a field, per environment, so a Test run never makes a
     * production resume skip organizations. Production keeps the historical names.
     */
    public static String processedFile(Field f, String env) {
        return processedFile(f.key, env);
    }

    /** Same, for any auto-apply job key ("country", "name"...). */
    public static String processedFile(String jobKey, String env) {
        return "logs/auto-apply-" + jobKey + (isTest(env) ? ".test" : "") + ".processed";
    }

    /** "country,type" -> {COUNTRY, TYPE}; null, blank or "all" -> the three. */
    public static Set<Field> parseFields(String raw) {
        if (raw == null || raw.isBlank() || raw.trim().equalsIgnoreCase("all")) {
            return EnumSet.allOf(Field.class);
        }
        Set<Field> out = EnumSet.noneOf(Field.class);
        for (String part : raw.split(",")) {
            String k = part.trim().toLowerCase(Locale.ROOT);
            if (k.isEmpty()) continue;
            Field f = null;
            for (Field candidate : Field.values()) {
                if (candidate.key.equals(k)) f = candidate;
            }
            if (f == null) throw new IllegalArgumentException("Unknown field: " + part.trim());
            out.add(f);
        }
        return out.isEmpty() ? EnumSet.allOf(Field.class) : out;
    }

    /** Requested fields the organization is missing, minus those a previous (resumed) run already evaluated. */
    public static Set<Field> fieldsToEvaluate(Set<Field> requested, Set<Field> missing, Set<Field> alreadyProcessed) {
        Set<Field> out = EnumSet.noneOf(Field.class);
        for (Field f : requested) {
            if (missing.contains(f) && !alreadyProcessed.contains(f)) out.add(f);
        }
        return out;
    }

    /**
     * Best suggestion per needed field (absent when no source said anything). Each supplier is called at most once,
     * and only when some needed field still needs it.
     */
    public static Map<Field, Suggestion> gather(Set<Field> needed, double threshold,
                                                Supplier<Map<Field, Suggestion>> ror,
                                                Supplier<Suggestion> scopusCountry,
                                                Supplier<Map<Field, Suggestion>> best) {
        Map<Field, Suggestion> out = new EnumMap<>(Field.class);
        if (needed.isEmpty()) return out;

        Map<Field, Suggestion> fromRor = ror.get();
        if (fromRor != null) {
            for (Field f : needed) {
                Suggestion s = fromRor.get(f);
                if (s != null && s.isPresent() && s.confidence() >= REGISTRY_MIN_CONFIDENCE) out.put(f, s);
            }
        }

        if (needed.contains(Field.COUNTRY) && !resolved(out.get(Field.COUNTRY), threshold)) {
            Suggestion s = scopusCountry.get();
            if (s != null && s.isPresent()) out.put(Field.COUNTRY, s);
        }

        boolean anyUnresolved = needed.stream().anyMatch(f -> !resolved(out.get(f), threshold));
        if (anyUnresolved) {
            Map<Field, Suggestion> fromBest = best.get();
            if (fromBest != null) {
                for (Field f : needed) {
                    Suggestion current = out.get(f);
                    if (resolved(current, threshold)) continue;
                    Suggestion s = fromBest.get(f);
                    if (s != null && s.isPresent() && (current == null || s.confidence() > current.confidence())) {
                        out.put(f, s);
                    }
                }
            }
        }
        return out;
    }

    private static boolean resolved(Suggestion s, double threshold) {
        return s != null && s.isPresent() && s.confidence() >= threshold;
    }
}
