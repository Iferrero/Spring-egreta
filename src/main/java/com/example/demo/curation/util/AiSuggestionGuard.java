package com.example.demo.curation.util;

import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.text.Normalizer;
import java.util.Locale;

/**
 * Rules applied to every suggestion that comes back from the AI agent (Hermes), whatever skill it used.
 *
 * <p>The comparison runs showed that the agent loads a skill in only a few calls, so rules written in skills are
 * mostly ignored. These rules therefore live in code: the prompt texts are sent on every call, and the
 * normalization and confidence cap are applied to the answer whether the model followed the prompt or not.</p>
 */
public final class AiSuggestionGuard {

    /** Highest confidence accepted for a bare acronym ("IFAC", "ICE") when nothing else identifies it. */
    public static final double AMBIGUOUS_NAME_MAX_CONFIDENCE = 0.3;

    public static final String FUNDING_RULE =
        "The funding value must be exactly \"Publica\" or \"Privada\": never \"Unknown\", never empty and never a "
        + "type label such as \"Altres\". Decide it from who owns and finances the organization, not from its sector "
        + "(a private non-profit hospital is \"Privada\"). If unsure, still pick one of the two with confidence 0.3 or lower. ";

    public static final String TYPE_RULE =
        "The type must be copied exactly, character for character, from the candidate types; never translate, shorten "
        + "or invent a label. If none fits, pick the closest candidate with confidence 0.5 or lower. ";

    /**
     * "response_format" that forces the model to return every key. With the plain "json_object" mode the model can
     * answer "{}" or leave the confidences out. Keys ending in "confidence" are numbers between 0 and 1.
     */
    public static Map<String, Object> jsonSchemaFormat(String... keys) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (String key : keys) {
            String lower = key.toLowerCase(Locale.ROOT);
            if (lower.endsWith("confidence")) {
                properties.put(key, Map.of("type", "number", "minimum", 0, "maximum", 1));
            } else if (lower.endsWith("country")) {
                properties.put(key, Map.of("type", "string", "enum", countryCodes()));
            } else {
                properties.put(key, Map.of("type", "string"));
            }
        }
        Map<String, Object> schema = Map.of(
                "type", "object",
                "properties", properties,
                "required", List.of(keys),
                "additionalProperties", false);
        return Map.of("type", "json_schema", "json_schema", Map.of("name", "suggestion", "schema", schema));
    }

    /**
     * The model's free text, safe to put in a reason. "+" separates the sources of a reason (see AutoApplyPolicy):
     * left in the sentence, what follows it would count as a second source confirming the suggestion.
     */
    public static String cleanReason(String text) {
        return text == null ? "" : text.replace("+", "&").replaceAll("\\s+", " ").trim();
    }

    /** The values a country may take in an AI answer: an ISO 3166-1 alpha-2 code, or "" when unknown. */
    private static List<String> countryCodes() {
        List<String> codes = new ArrayList<>(List.of(Locale.getISOCountries()));
        codes.add("");
        return codes;
    }

    public static final String COUNTRY_RULE =
        "The country value must be the ISO 3166-1 alpha-2 code (for example \"ES\" or \"GB\"), never the country "
        + "name, or \"\" if unknown. ";

    public static final String ACRONYM_RULE =
        "If the organization name is only an acronym (for example \"IFAC\") and no researcher or other context is given, "
        + "it can match several organizations: do not pick one, and keep every confidence at 0.3 or lower. ";

    private AiSuggestionGuard() {
    }

    /**
     * Maps the model's funding answer to "Publica" or "Privada", or "" when it is neither (Altres, Unknown, Mixed...).
     * Accepts Spanish, Catalan and English forms and truncated answers such as "Priva".
     */
    public static String normalizeFunding(String raw) {
        if (raw == null) return "";
        String n = stripAccents(raw).toLowerCase(Locale.ROOT).trim();
        if (n.isEmpty()) return "";
        if (n.contains("publ") && n.contains("priv")) return "";
        String first = n.split("[^a-z]+", 2)[0];
        if (first.length() < 4) return "";
        if (first.startsWith("publ")) return "Publica";
        if (first.startsWith("priv")) return "Privada";
        return "";
    }

    /** Longest name treated as an ambiguous acronym: longer uppercase names ("MATGENIX", "EURECAT") are usually unique. */
    static final int MAX_ACRONYM_LENGTH = 5;

    /** True when the whole name is a single acronym-like token of 2-5 characters, e.g. "IFAC", "ICN2", "(AFPC)". */
    public static boolean isBareAcronym(String name) {
        if (name == null) return false;
        String s = name.trim();
        if (s.startsWith("(") && s.endsWith(")") && s.length() > 2) {
            s = s.substring(1, s.length() - 1).trim();
        }
        if (s.length() < 2 || s.length() > MAX_ACRONYM_LENGTH) return false;
        if (!s.matches("[A-Z0-9&.\\-]+")) return false;
        long upperLetters = s.chars().filter(Character::isUpperCase).count();
        return upperLetters >= 2;
    }

    /**
     * Caps the confidence of a suggestion for a bare acronym when no context (associated researcher) came with it.
     * The model tends to pick one well-known organization for such names with high confidence.
     */
    public static double capConfidence(double confidence, String orgName, String context) {
        boolean hasContext = context != null && !context.isBlank();
        if (!hasContext && isBareAcronym(orgName)) {
            return Math.min(confidence, AMBIGUOUS_NAME_MAX_CONFIDENCE);
        }
        return confidence;
    }

    private static String stripAccents(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    }
}
