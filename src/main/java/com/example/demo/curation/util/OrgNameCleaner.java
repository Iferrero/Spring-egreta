package com.example.demo.curation.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cleans an organization name before it is looked up in a registry (ROR, Scopus, OpenAlex, Crossref, web search).
 *
 * <p>Names imported into Egreta often carry noise that is not part of the name: quote marks, a whole name wrapped in
 * parentheses, years, a trailing acronym in parentheses, place and date notes after a quoted name, trailing dots.
 * That noise lowers the registries' match score and sends the organization to the slow AI path.
 *
 * <p>Only lookups use the cleaned name. The record keeps its original name, and the AI and the name heuristics still
 * see it: the "noise" ("..., Luca. Italia.") is often a useful hint for them.
 *
 * <p>The cleaning is conservative and idempotent, and never returns an empty name (it falls back to the original).
 */
public final class OrgNameCleaner {

    private OrgNameCleaner() {}

    /** "Quoted name", followed by , . or ; and anything else (place, dates...): keep only the quoted name. */
    private static final Pattern QUOTED_THEN_NOISE = Pattern.compile("^\"([^\"]+)\"\\s*[,.;](.*)$");
    /** A group in parentheses holding only a year or a range of years: (1995-1996), (2008), (1996/97). */
    private static final Pattern YEARS_IN_PARENS =
        Pattern.compile("\\(\\s*(?:1[89]|20)\\d{2}(?:\\s*[-–/]\\s*(?:(?:1[89]|20)?\\d{2}))?\\s*\\)");
    /** A trailing acronym in parentheses: (ESE), (SIGACT), (PDP'08). */
    private static final Pattern TRAILING_ACRONYM = Pattern.compile("\\s*\\(([^()\\s]{2,15})\\)$");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    public static String forLookup(String raw) {
        if (raw == null) return null;
        String s = raw;
        for (int i = 0; i < 4; i++) {
            String next = cleanOnce(s);
            if (next.equals(s)) break;
            s = next;
        }
        return hasLetterOrDigit(s) ? s : raw;
    }

    private static String cleanOnce(String input) {
        String s = SPACES.matcher(input).replaceAll(" ").trim();

        // Typographic quotes behave like straight double quotes
        s = s.replace('“', '"').replace('”', '"').replace('«', '"').replace('»', '"').replace('„', '"');

        Matcher quoted = QUOTED_THEN_NOISE.matcher(s);
        if (quoted.matches()) {
            s = quoted.group(1).trim();
        }

        // Double quotes are never part of an organization name
        s = s.replace("\"", "").trim();

        s = stripWrappingSingleQuotes(s);
        s = stripWrappingParentheses(s);
        s = YEARS_IN_PARENS.matcher(s).replaceAll(" ");
        s = SPACES.matcher(s).replaceAll(" ").trim();
        s = stripTrailingPunctuation(s);

        Matcher acronym = TRAILING_ACRONYM.matcher(s);
        if (acronym.find() && countUpper(acronym.group(1)) >= 2) {
            String without = s.substring(0, acronym.start()).trim();
            // "Educativa (CIMIE)": when one word is left, the acronym is the most telling part: keep it
            if (hasLetterOrDigit(without) && without.split(" ").length >= 2) s = without;
        }
        return stripTrailingPunctuation(s);
    }

    /**
     * 'Name' or 'Name' rest: removes the opening quote and any closing quote (a quote after a letter and before a
     * non-letter). Apostrophes inside words (l'Alguer, People's) are kept. Only applies when the name starts with one.
     */
    private static String stripWrappingSingleQuotes(String s) {
        if (!s.startsWith("'") && !s.startsWith("‘")) return s;
        String body = s.substring(1).replace('’', '\'');
        StringBuilder out = new StringBuilder(body.length());
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\'') {
                boolean letterAfter = i + 1 < body.length() && Character.isLetter(body.charAt(i + 1));
                if (!letterAfter) {
                    // closing quote; a plural possessive ("Manufacturers' Assoc.") also goes, harmless for a lookup
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString().trim();
    }

    /** (Whole name) -> Whole name, only when the opening parenthesis closes at the very end. */
    private static String stripWrappingParentheses(String s) {
        if (!s.startsWith("(") || !s.endsWith(")")) return s;
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0 && i < s.length() - 1) return s; // first group closes before the end
            }
        }
        return s.substring(1, s.length() - 1).trim();
    }

    /**
     * Drops trailing , ; : and a final dot, except the dot of an abbreviation ("Inc.", "Univ.", "S.A.").
     */
    private static String stripTrailingPunctuation(String s) {
        String t = s;
        while (!t.isEmpty()) {
            char last = t.charAt(t.length() - 1);
            if (last == ',' || last == ';' || last == ':' || last == ' ') {
                t = t.substring(0, t.length() - 1);
            } else if (last == '.' && !endsWithAbbreviation(t)) {
                t = t.substring(0, t.length() - 1);
            } else {
                break;
            }
        }
        return t.trim();
    }

    private static boolean endsWithAbbreviation(String withDot) {
        String body = withDot.substring(0, withDot.length() - 1);
        int start = body.lastIndexOf(' ') + 1;
        String lastToken = body.substring(start);
        return lastToken.contains(".") || (lastToken.length() <= 4 && Character.isUpperCase(lastToken.isEmpty() ? 'a' : lastToken.charAt(0)) && lastToken.chars().allMatch(Character::isLetter));
    }

    private static int countUpper(String s) {
        return (int) s.chars().filter(Character::isUpperCase).count();
    }

    private static boolean hasLetterOrDigit(String s) {
        return s != null && s.chars().anyMatch(Character::isLetterOrDigit);
    }
}
