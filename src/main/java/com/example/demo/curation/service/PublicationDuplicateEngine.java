package com.example.demo.curation.service;

import com.example.demo.curation.model.PublicationDuplicateDecision;
import com.example.demo.curation.model.PublicationDuplicateProfile;
import com.example.demo.curation.util.CurationTextNormalizer;
import com.example.demo.util.PublicacionDocumentUtils;
import org.bson.Document;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.*;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Motor en memòria d'alt rendiment per detectar, classificar i agrupar
 * publicacions duplicades a la col·lecció {@code Researchoutputs}.
 */
@Service
public class PublicationDuplicateEngine {

    private static final String[] DOI_PREFIXES = {
            "https://doi.org/",
            "http://doi.org/",
            "https://dx.doi.org/",
            "http://dx.doi.org/",
            "doi.org/",
            "dx.doi.org/",
            "doi:"
    };

    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "the", "and", "or", "nor", "but", "for", "at", "by", "in", "of", "on", "to", "up", "with", "from", "as",
            "de", "del", "el", "la", "los", "las", "un", "una", "unos", "unas", "y", "e", "o", "u", "en", "por", "para", "con", "sin",
            "i", "per", "amb", "sense", "d", "l", "els", "les", "al", "als", "pel", "pels"
    );

    private static final Set<String> GENERIC_TITLES = Set.of(
            "editorial", "introduction", "introduccio", "introduccion", "preface", "prefaci", "prefacio",
            "foreword", "proleg", "prologo", "book review", "resena", "ressenya", "in memoriam",
            "erratum", "corrigendum", "abstracts", "index", "contents", "table of contents",
            "guest editorial", "editorial note", "letter to the editor", "carta al director"
    );

    private static final Pattern CORRECTION_PATTERN = Pattern.compile(
            "\\b(erratum|corrigendum|retraction|retracted|reply to|comment on|response to|addendum|correction to)\\b"
    );

    private static final Pattern PART_MARKER_PATTERN = Pattern.compile(
            "\\b(part|pt|parte|vol|volume|volum|section|sec|chapter|chap|cap|study|experiment|phase|stage|paper|article|report|series|episode|no|num|number|issue)\\s+([ivxlcdm]+|\\d+|[a-z])\\b"
    );

    private static final Pattern TRAILING_INDEX_PATTERN = Pattern.compile(
            "^(.*?)\\s+(\\d{1,4}|i|ii|iii|iv|v|vi|vii|viii|ix|x)$"
    );

    public String normalizeDoi(String rawDoi) {
        if (rawDoi == null || rawDoi.isBlank()) {
            return null;
        }
        String doi = rawDoi.trim().toLowerCase(Locale.ROOT);
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (String prefix : DOI_PREFIXES) {
                if (doi.startsWith(prefix)) {
                    doi = doi.substring(prefix.length()).trim();
                    stripped = true;
                }
            }
        }
        return doi.isEmpty() ? null : doi;
    }

    public PublicationDuplicateProfile buildProfile(Document doc) {
        if (doc == null) {
            return null;
        }
        String uuid = trimToEmpty(doc.getString("uuid"));
        if (uuid.isEmpty()) {
            return null;
        }

        Long pureId = extractLong(doc.get("pureId"));
        String rawTitle = extractTextNode(doc.get("title"));
        String rawSubTitle = extractTextNode(doc.get("subTitle"));

        String cleanTitle = cleanTitleDisplay(rawTitle);
        String cleanSubTitle = cleanTitleDisplay(rawSubTitle);
        Map.Entry<String, String> split = PublicacionDocumentUtils.splitTitleAndSubtitle(cleanTitle, cleanSubTitle);
        String mainTitle = split.getKey();
        String subTitle = split.getValue();
        String combinedTitle = mainTitle + (subTitle != null && !subTitle.isBlank() ? ": " + subTitle : "");

        String normalizedTitle = normalizeTitleForComparison(combinedTitle);
        String[] titleTokens = extractUniqueTokens(normalizedTitle);

        Integer year = extractPublicationYear(doc);
        Document typeDoc = doc.get("type") instanceof Document d ? d : null;
        String typeUri = typeDoc != null ? trimToEmpty(typeDoc.getString("uri")) : "";
        String typeLabel = extractTypeLabel(typeDoc, doc.getString("typeDiscriminator"));
        String typeDiscriminator = trimToEmpty(doc.getString("typeDiscriminator"));

        Document workflowDoc = doc.get("workflow") instanceof Document d ? d : null;
        String workflowStep = workflowDoc != null ? trimToEmpty(workflowDoc.getString("step")) : "";

        Set<String> normalizedDois = new LinkedHashSet<>();
        Set<String> strongExternalIds = new LinkedHashSet<>();
        extractIdentifiers(doc, normalizedDois, strongExternalIds);

        Set<String> internalAuthorUuids = new LinkedHashSet<>();
        Set<String> normalizedAuthorLastNames = new LinkedHashSet<>();
        String authorsDisplay = extractAuthors(doc, internalAuthorUuids, normalizedAuthorLastNames);

        Document journalAssoc = doc.get("journalAssociation") instanceof Document d ? d : null;
        String journalUuid = PublicacionDocumentUtils.nestedString(doc, "journalAssociation", "journal", "uuid");
        if (journalUuid == null) journalUuid = "";
        String journalTitle = extractJournalTitle(journalAssoc);
        String issn = extractJournalIssn(journalAssoc);
        String volume = extractStringField(doc, journalAssoc, "volume");
        String pages = extractStringField(doc, journalAssoc, "pages");

        boolean hasAbstract = hasNonBlankAbstract(doc);
        boolean hasOpenAccessOrFile = hasOpenAccessOrFile(doc);
        String managingOrgUuid = trimToEmpty(PublicacionDocumentUtils.nestedString(doc, "managingOrganization", "uuid"));
        List<String> previousUuids = List.copyOf(extractStringList(doc.get("previousUuids")));

        int completenessScore = computeCompletenessScore(
                workflowStep,
                !normalizedDois.isEmpty(),
                !strongExternalIds.isEmpty(),
                !internalAuthorUuids.isEmpty(),
                !journalUuid.isBlank(),
                hasAbstract,
                hasOpenAccessOrFile
        );

        return new PublicationDuplicateProfile(
                uuid,
                pureId,
                mainTitle,
                subTitle,
                combinedTitle,
                normalizedTitle,
                titleTokens,
                year,
                typeUri,
                typeLabel,
                typeDiscriminator,
                workflowStep,
                Set.copyOf(normalizedDois),
                Set.copyOf(strongExternalIds),
                Set.copyOf(internalAuthorUuids),
                Set.copyOf(normalizedAuthorLastNames),
                authorsDisplay,
                journalUuid,
                journalTitle,
                issn,
                volume,
                pages,
                hasAbstract,
                hasOpenAccessOrFile,
                managingOrgUuid,
                completenessScore,
                previousUuids
        );
    }

    public int computeCompletenessScore(
            String workflowStep,
            boolean hasDoi,
            boolean hasStrongExternalId,
            boolean hasInternalAuthors,
            boolean hasJournalUuid,
            boolean hasAbstract,
            boolean hasOpenAccessOrFile
    ) {
        int score = 0;
        String step = workflowStep == null ? "" : workflowStep.trim().toLowerCase(Locale.ROOT);
        if ("validated".equals(step) || step.endsWith("/validated")) {
            score += 35;
        } else if ("approved".equals(step) || step.endsWith("/approved")) {
            score += 20;
        } else if ("forapproval".equals(step) || step.endsWith("/forapproval")) {
            score += 10;
        }
        if (hasDoi) score += 20;
        if (hasStrongExternalId) score += 10;
        if (hasInternalAuthors) score += 15;
        if (hasJournalUuid) score += 10;
        if (hasAbstract) score += 5;
        if (hasOpenAccessOrFile) score += 5;
        return Math.min(100, score);
    }

    public Map<String, Object> findDuplicates(
            List<PublicationDuplicateProfile> profiles,
            double thresholdParam,
            int maxPairsParam,
            Map<String, PublicationDuplicateDecision> decisionsByEdgeId,
            boolean includeIgnored,
            IntConsumer progressCallback
    ) {
        double threshold = Math.max(0.0, Math.min(1.0, thresholdParam));
        int maxPairs = Math.max(1, maxPairsParam);
        Map<String, PublicationDuplicateDecision> decisions = decisionsByEdgeId != null ? decisionsByEdgeId : Map.of();

        if (profiles == null || profiles.size() < 2) {
            if (progressCallback != null) progressCallback.accept(98);
            return buildEmptyResult(profiles == null ? 0 : profiles.size(), threshold, maxPairs);
        }

        int n = profiles.size();
        Map<Long, CandidateMatch> matchesByPairKey = new LinkedHashMap<>();

        if (progressCallback != null) progressCallback.accept(5);
        detectExactIdentifiers(profiles, matchesByPairKey);

        if (progressCallback != null) progressCallback.accept(15);
        detectExactNormalizedTitles(profiles, matchesByPairKey);

        if (progressCallback != null) progressCallback.accept(25);
        detectFuzzyCandidates(profiles, threshold, matchesByPairKey, progressCallback);

        if (progressCallback != null) progressCallback.accept(88);

        int falsePositivesCount = 0;
        List<CandidateMatch> activeOrIncluded = new ArrayList<>();
        List<CandidateMatch> clusterEdges = new ArrayList<>();

        for (CandidateMatch m : matchesByPairKey.values()) {
            PublicationDuplicateProfile p1 = profiles.get(m.leftIdx());
            PublicationDuplicateProfile p2 = profiles.get(m.rightIdx());
            String edgeId = PublicationDuplicateDecision.buildEdgeId(p1.uuid(), p2.uuid());
            PublicationDuplicateDecision decision = decisions.get(edgeId);
            String status = decision != null && decision.getStatus() != null && !decision.getStatus().isBlank()
                    ? decision.getStatus()
                    : "PENDING";

            if ("FALSE_POSITIVE".equalsIgnoreCase(status)) {
                falsePositivesCount++;
                if (includeIgnored) {
                    activeOrIncluded.add(m);
                }
            } else {
                activeOrIncluded.add(m);
                clusterEdges.add(m);
            }
        }

        // Sort highest score first, then deterministic tie-breakers
        activeOrIncluded.sort((a, b) -> {
            int c = Double.compare(b.score(), a.score());
            if (c != 0) return c;
            String edgeA = edgeIdFor(profiles, a);
            String edgeB = edgeIdFor(profiles, b);
            return edgeA.compareTo(edgeB);
        });

        boolean truncated = activeOrIncluded.size() > maxPairs;
        List<CandidateMatch> kept = truncated ? activeOrIncluded.subList(0, maxPairs) : activeOrIncluded;

        int exactIdCount = 0;
        int exactTitleCount = 0;
        int fuzzyCount = 0;
        int linkedVersionCount = 0;
        int pendingCount = 0;
        int confirmedCount = 0;
        int resolvedCount = 0;
        int linkedDecisionsCount = 0;

        List<Map<String, Object>> serializedPairs = new ArrayList<>(kept.size());
        for (CandidateMatch m : kept) {
            PublicationDuplicateProfile a = profiles.get(m.leftIdx());
            PublicationDuplicateProfile b = profiles.get(m.rightIdx());
            // Keep canonical ordering so left.uuid <= right.uuid
            PublicationDuplicateProfile left = a.uuid().compareTo(b.uuid()) <= 0 ? a : b;
            PublicationDuplicateProfile right = a.uuid().compareTo(b.uuid()) <= 0 ? b : a;
            String edgeId = PublicationDuplicateDecision.buildEdgeId(left.uuid(), right.uuid());
            PublicationDuplicateDecision decision = decisions.get(edgeId);

            String recommendedMasterUuid = chooseRecommendedMaster(left, right);
            String decisionStatus = decision != null && decision.getStatus() != null && !decision.getStatus().isBlank()
                    ? decision.getStatus()
                    : "PENDING";
            String masterUuid = decision != null && decision.getMasterUuid() != null && !decision.getMasterUuid().isBlank()
                    ? decision.getMasterUuid()
                    : recommendedMasterUuid;
            String observations = decision != null && decision.getObservations() != null ? decision.getObservations() : "";

            switch (m.matchCategory()) {
                case "EXACT_IDENTIFIER" -> exactIdCount++;
                case "EXACT_TITLE_AUTHOR" -> exactTitleCount++;
                case "FUZZY_METADATA" -> fuzzyCount++;
                case "LINKED_VERSION" -> linkedVersionCount++;
            }
            switch (decisionStatus.toUpperCase(Locale.ROOT)) {
                case "CONFIRMED_DUPLICATE" -> confirmedCount++;
                case "RESOLVED" -> resolvedCount++;
                case "LINKED_VERSION" -> linkedDecisionsCount++;
                case "FALSE_POSITIVE" -> { /* already counted in falsePositivesCount */ }
                default -> pendingCount++;
            }

            Map<String, Object> pairMap = new LinkedHashMap<>();
            pairMap.put("edgeId", edgeId);
            pairMap.put("left", serializeProfile(left));
            pairMap.put("right", serializeProfile(right));
            pairMap.put("matchCategory", m.matchCategory());
            pairMap.put("score", round4(m.score()));
            pairMap.put("titleSimilarity", round4(m.titleSimilarity()));
            pairMap.put("authorSimilarity", round4(m.authorSimilarity()));
            pairMap.put("matchReasons", m.reasons());
            pairMap.put("recommendedMasterUuid", recommendedMasterUuid);
            pairMap.put("decisionStatus", decisionStatus);
            pairMap.put("masterUuid", masterUuid);
            pairMap.put("observations", observations);
            pairMap.put("updatedAt", decision != null ? decision.getUpdatedAt() : null);
            serializedPairs.add(pairMap);
        }

        List<Map<String, Object>> clusters = buildClusters(profiles, clusterEdges);

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("totalPairs", serializedPairs.size());
        kpis.put("totalClusters", clusters.size());
        kpis.put("exactIdentifier", exactIdCount);
        kpis.put("exactTitleAuthor", exactTitleCount);
        kpis.put("fuzzyMetadata", fuzzyCount);
        kpis.put("linkedVersion", linkedVersionCount);
        kpis.put("pending", pendingCount);
        kpis.put("confirmed", confirmedCount);
        kpis.put("resolved", resolvedCount);
        kpis.put("linkedDecisions", linkedDecisionsCount);
        kpis.put("falsePositives", falsePositivesCount);

        if (progressCallback != null) progressCallback.accept(98);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("pairs", serializedPairs);
        response.put("clusters", clusters);
        response.put("kpis", kpis);
        response.put("totalProfiles", n);
        response.put("totalPairs", serializedPairs.size());
        response.put("totalClusters", clusters.size());
        response.put("threshold", threshold);
        response.put("maxPairs", maxPairs);
        response.put("truncated", truncated);
        return response;
    }

    // ─── Detection Stages ────────────────────────────────────────────────────

    private void detectExactIdentifiers(List<PublicationDuplicateProfile> profiles, Map<Long, CandidateMatch> matchesByPairKey) {
        Map<String, List<Integer>> byDoi = new HashMap<>();
        Map<String, List<Integer>> byExternalId = new HashMap<>();

        for (int i = 0; i < profiles.size(); i++) {
            PublicationDuplicateProfile p = profiles.get(i);
            for (String doi : p.normalizedDois()) {
                byDoi.computeIfAbsent(doi, k -> new ArrayList<>()).add(i);
            }
            for (String extId : p.strongExternalIds()) {
                byExternalId.computeIfAbsent(extId, k -> new ArrayList<>()).add(i);
            }
        }

        for (Map.Entry<String, List<Integer>> entry : byDoi.entrySet()) {
            List<Integer> group = entry.getValue();
            if (group.size() < 2) continue;
            addExactIdentifierGroup(profiles, group, "Mateix DOI: " + entry.getKey(), matchesByPairKey);
        }

        for (Map.Entry<String, List<Integer>> entry : byExternalId.entrySet()) {
            List<Integer> group = entry.getValue();
            if (group.size() < 2) continue;
            addExactIdentifierGroup(profiles, group, "Mateix ID extern: " + entry.getKey(), matchesByPairKey);
        }
    }

    private void addExactIdentifierGroup(
            List<PublicationDuplicateProfile> profiles,
            List<Integer> group,
            String reason,
            Map<Long, CandidateMatch> matchesByPairKey
    ) {
        int cap = Math.min(group.size(), 25); // Guard against malformed shared placeholder IDs
        for (int a = 0; a < cap; a++) {
            for (int b = a + 1; b < cap; b++) {
                int i = group.get(a);
                int j = group.get(b);
                if (i == j) continue;
                long key = packPairKey(i, j);
                CandidateMatch existing = matchesByPairKey.get(key);
                if (existing != null) {
                    if (!existing.reasons().contains(reason)) {
                        existing.reasons().add(reason);
                    }
                    continue;
                }
                PublicationDuplicateProfile p1 = profiles.get(i);
                PublicationDuplicateProfile p2 = profiles.get(j);
                if (!isSameType(p1, p2)) continue;
                double titleSim = calculateTokenJaccard(p1.titleTokens(), p2.titleTokens());
                double authorSim = computeAuthorSimilarity(p1, p2);
                List<String> reasons = new ArrayList<>();
                reasons.add(reason);
                if (titleSim >= 0.80) {
                    reasons.add("Títol similar: " + Math.round(titleSim * 100) + "%");
                }
                if (authorSim > 0) {
                    reasons.add("Autors coincidents");
                }
                matchesByPairKey.put(key, new CandidateMatch(
                        Math.min(i, j),
                        Math.max(i, j),
                        "EXACT_IDENTIFIER",
                        1.0,
                        titleSim,
                        authorSim,
                        reasons
                ));
            }
        }
    }

    private void detectExactNormalizedTitles(List<PublicationDuplicateProfile> profiles, Map<Long, CandidateMatch> matchesByPairKey) {
        Map<String, List<Integer>> byTitle = new HashMap<>();
        for (int i = 0; i < profiles.size(); i++) {
            PublicationDuplicateProfile p = profiles.get(i);
            if (!p.normalizedTitle().isEmpty()) {
                byTitle.computeIfAbsent(p.normalizedTitle(), k -> new ArrayList<>()).add(i);
            }
        }

        for (List<Integer> group : byTitle.values()) {
            if (group.size() < 2) continue;
            int cap = Math.min(group.size(), 40);
            for (int a = 0; a < cap; a++) {
                for (int b = a + 1; b < cap; b++) {
                    int i = group.get(a);
                    int j = group.get(b);
                    long key = packPairKey(i, j);
                    if (matchesByPairKey.containsKey(key)) continue;

                    PublicationDuplicateProfile p1 = profiles.get(i);
                    PublicationDuplicateProfile p2 = profiles.get(j);

                    if (!isSameType(p1, p2)) continue;
                    if (!passesYearWindow(p1, p2, 2)) continue;

                    double authorSim = computeAuthorSimilarity(p1, p2);
                    if (isGenericShortTitle(p1) || isGenericShortTitle(p2)) {
                        if (!matchesGenericShortConstraints(p1, p2, authorSim)) {
                            continue;
                        }
                    } else {
                        boolean oneMissingAuthors = p1.normalizedAuthorLastNames().isEmpty() && p1.internalAuthorUuids().isEmpty()
                                || p2.normalizedAuthorLastNames().isEmpty() && p2.internalAuthorUuids().isEmpty();
                        if (authorSim <= 0.0 && !oneMissingAuthors) {
                            continue;
                        }
                    }

                    boolean differentDois = hasContradictoryDois(p1, p2);

                    List<String> reasons = new ArrayList<>();
                    reasons.add("Títol normalitzat idèntic");
                    if (authorSim > 0) reasons.add("Autors coincidents");
                    if (p1.year() != null && p2.year() != null) {
                        reasons.add(Objects.equals(p1.year(), p2.year())
                                ? "Mateix any (" + p1.year() + ")"
                                : "Anys propers (" + p1.year() + " vs " + p2.year() + ")");
                    }

                    String category;
                    double score;
                    if (differentDois) {
                        category = "LINKED_VERSION";
                        score = 0.92;
                        reasons.add("DOIs diferents (mateix tipus, possible preprint/versió)");
                    } else {
                        category = "EXACT_TITLE_AUTHOR";
                        score = 0.98;
                    }

                    matchesByPairKey.put(key, new CandidateMatch(
                            Math.min(i, j),
                            Math.max(i, j),
                            category,
                            score,
                            1.0,
                            authorSim,
                            reasons
                    ));
                }
            }
        }
    }

    private void detectFuzzyCandidates(
            List<PublicationDuplicateProfile> profiles,
            double threshold,
            Map<Long, CandidateMatch> matchesByPairKey,
            IntConsumer progressCallback
    ) {
        if (threshold > 0.999) {
            return;
        }

        TitleTokenIndex tokenIndex = TitleTokenIndex.build(profiles);
        int n = profiles.size();
        int[] seen = new int[n];
        int[] candidates = new int[n];
        int step = Math.max(1, n / 60);

        for (int i = 0; i < n; i++) {
            if (progressCallback != null && i % step == 0) {
                progressCallback.accept(Math.min(86, 25 + (int) ((long) i * 60 / n)));
            }
            PublicationDuplicateProfile p1 = profiles.get(i);
            if (p1.titleTokens().length < 2) continue;

            int count = tokenIndex.collectCandidates(i, threshold, seen, candidates);
            for (int c = 0; c < count; c++) {
                int j = candidates[c];
                long key = packPairKey(i, j);
                if (matchesByPairKey.containsKey(key)) continue;

                PublicationDuplicateProfile p2 = profiles.get(j);
                if (!isSameType(p1, p2)) continue;
                if (!passesYearWindow(p1, p2, 2)) continue;

                int minLen = Math.min(p1.titleTokens().length, p2.titleTokens().length);
                int maxLen = Math.max(p1.titleTokens().length, p2.titleTokens().length);
                if (maxLen == 0 || ((double) minLen / maxLen) < threshold * 0.85) {
                    // Quick upper-bound check before Levenshtein/Jaccard
                    continue;
                }

                if (isCorrectionMismatch(p1, p2)) continue;
                if (hasConflictingPartMarkers(p1, p2)) continue;

                double titleSim = calculateTitleTokenSimilarity(p1.titleTokens(), p2.titleTokens());
                if (titleSim < threshold) continue;

                double authorSim = computeAuthorSimilarity(p1, p2);
                if (isGenericShortTitle(p1) || isGenericShortTitle(p2)) {
                    if (!matchesGenericShortConstraints(p1, p2, authorSim)) {
                        continue;
                    }
                } else {
                    boolean oneMissingAuthors = (p1.normalizedAuthorLastNames().isEmpty() && p1.internalAuthorUuids().isEmpty())
                            || (p2.normalizedAuthorLastNames().isEmpty() && p2.internalAuthorUuids().isEmpty());
                    if (authorSim <= 0.0 && !(oneMissingAuthors && titleSim >= 0.95)) {
                        continue;
                    }
                }

                boolean differentDois = hasContradictoryDois(p1, p2);

                String category;
                double score;
                List<String> reasons = new ArrayList<>();
                reasons.add("Títol similar: " + Math.round(titleSim * 100) + "%");
                if (authorSim > 0) reasons.add("Autors coincidents");
                if (p1.year() != null && p2.year() != null) {
                    reasons.add(Objects.equals(p1.year(), p2.year())
                            ? "Mateix any (" + p1.year() + ")"
                            : "Anys propers (" + p1.year() + " vs " + p2.year() + ")");
                }

                if (differentDois) {
                    if (titleSim < 0.92 || authorSim < 0.50) {
                        continue;
                    }
                    category = "LINKED_VERSION";
                    score = Math.min(0.95, titleSim * 0.95);
                    reasons.add("DOIs diferents (mateix tipus, possible preprint/versió)");
                } else {
                    category = "FUZZY_METADATA";
                    boolean sameYear = p1.year() != null && Objects.equals(p1.year(), p2.year());
                    score = Math.min(0.97, 0.75 * titleSim + 0.20 * Math.min(1.0, authorSim * 1.5) + (sameYear ? 0.05 : 0.02));
                }

                matchesByPairKey.put(key, new CandidateMatch(
                        Math.min(i, j),
                        Math.max(i, j),
                        category,
                        score,
                        titleSim,
                        authorSim,
                        reasons
                ));
            }
        }
    }

    // ─── Anti-False-Positive Rules ───────────────────────────────────────────

    boolean isCorrectionMismatch(PublicationDuplicateProfile p1, PublicationDuplicateProfile p2) {
        boolean c1 = CORRECTION_PATTERN.matcher(p1.normalizedTitle()).find();
        boolean c2 = CORRECTION_PATTERN.matcher(p2.normalizedTitle()).find();
        return c1 != c2;
    }

    boolean hasConflictingPartMarkers(PublicationDuplicateProfile p1, PublicationDuplicateProfile p2) {
        String t1 = p1.normalizedTitle();
        String t2 = p2.normalizedTitle();

        String m1 = extractPartMarker(t1);
        String m2 = extractPartMarker(t2);
        if (m1 != null && m2 != null && !m1.equals(m2)) {
            return true;
        }

        Matcher trail1 = TRAILING_INDEX_PATTERN.matcher(t1);
        Matcher trail2 = TRAILING_INDEX_PATTERN.matcher(t2);
        if (trail1.matches() && trail2.matches()) {
            String end1 = trail1.group(2);
            String end2 = trail2.group(2);
            if (!end1.equals(end2)) {
                String prefix1 = trail1.group(1);
                String prefix2 = trail2.group(1);
                if (prefix1.equals(prefix2) || CurationTextNormalizer.calculateStringSimilarity(prefix1, prefix2) >= 0.90) {
                    return true;
                }
            }
        }
        return false;
    }

    private String extractPartMarker(String normalizedTitle) {
        Matcher m = PART_MARKER_PATTERN.matcher(normalizedTitle);
        String last = null;
        while (m.find()) {
            last = m.group(1) + ":" + m.group(2);
        }
        return last;
    }

    boolean isGenericShortTitle(PublicationDuplicateProfile p) {
        if (p.normalizedTitle().isEmpty()) return true;
        if (GENERIC_TITLES.contains(p.normalizedTitle())) return true;
        int contentTokens = 0;
        for (String tok : p.titleTokens()) {
            if (tok.length() >= 2 && !STOP_WORDS.contains(tok)) {
                contentTokens++;
            }
        }
        return contentTokens < 3 && p.titleTokens().length < 4;
    }

    private boolean matchesGenericShortConstraints(PublicationDuplicateProfile p1, PublicationDuplicateProfile p2, double authorSim) {
        if (authorSim <= 0.0) return false;
        if (p1.year() == null || p2.year() == null || !Objects.equals(p1.year(), p2.year())) return false;
        if (p1.pages().isBlank() || p2.pages().isBlank() || !p1.pages().equalsIgnoreCase(p2.pages())) return false;
        boolean sameJournalUuid = !p1.journalUuid().isBlank() && p1.journalUuid().equals(p2.journalUuid());
        boolean sameIssn = !p1.issn().isBlank() && p1.issn().equalsIgnoreCase(p2.issn());
        return sameJournalUuid || sameIssn;
    }

    private boolean passesYearWindow(PublicationDuplicateProfile p1, PublicationDuplicateProfile p2, int maxDiff) {
        if (p1.year() == null || p2.year() == null) return true;
        return Math.abs(p1.year() - p2.year()) <= maxDiff;
    }

    private boolean hasContradictoryDois(PublicationDuplicateProfile p1, PublicationDuplicateProfile p2) {
        return !p1.normalizedDois().isEmpty()
                && !p2.normalizedDois().isEmpty()
                && Collections.disjoint(p1.normalizedDois(), p2.normalizedDois());
    }

    boolean isSameType(PublicationDuplicateProfile p1, PublicationDuplicateProfile p2) {
        if (!p1.typeUri().isEmpty() && !p2.typeUri().isEmpty()) {
            if (!p1.typeUri().equalsIgnoreCase(p2.typeUri())) {
                return false;
            }
        }
        if (!p1.typeDiscriminator().isEmpty() && !p2.typeDiscriminator().isEmpty()) {
            if (!p1.typeDiscriminator().equalsIgnoreCase(p2.typeDiscriminator())) {
                return false;
            }
        }
        if (p1.typeUri().isEmpty() || p2.typeUri().isEmpty()) {
            if ((p1.typeDiscriminator().isEmpty() || p2.typeDiscriminator().isEmpty())
                    && !p1.typeLabel().isEmpty() && !p2.typeLabel().isEmpty()) {
                return p1.typeLabel().equalsIgnoreCase(p2.typeLabel());
            }
        }
        return true;
    }

    // ─── Similarity & Master Selection ───────────────────────────────────────

    double calculateTitleTokenSimilarity(String[] tokens1, String[] tokens2) {
        if (tokens1 == null || tokens2 == null || tokens1.length == 0 || tokens2.length == 0) {
            return 0.0;
        }
        if (Arrays.equals(tokens1, tokens2)) {
            return 1.0;
        }
        boolean[] used2 = new boolean[tokens2.length];
        int matches = 0;

        for (String t1 : tokens1) {
            boolean found = false;
            for (int j = 0; j < tokens2.length; j++) {
                if (!used2[j] && t1.equals(tokens2[j])) {
                    used2[j] = true;
                    matches++;
                    found = true;
                    break;
                }
            }
            if (!found && t1.length() >= 5) {
                for (int j = 0; j < tokens2.length; j++) {
                    if (!used2[j] && tokens2[j].length() >= 5 && Math.abs(t1.length() - tokens2[j].length()) <= 1) {
                        if (CurationTextNormalizer.levenshteinDistance(t1, tokens2[j]) <= 1) {
                            used2[j] = true;
                            matches++;
                            break;
                        }
                    }
                }
            }
        }
        int union = tokens1.length + tokens2.length - matches;
        return union == 0 ? 0.0 : (double) matches / union;
    }

    private double calculateTokenJaccard(String[] tokens1, String[] tokens2) {
        if (tokens1 == null || tokens2 == null || tokens1.length == 0 || tokens2.length == 0) {
            return 0.0;
        }
        Set<String> s1 = new HashSet<>(Arrays.asList(tokens1));
        Set<String> s2 = new HashSet<>(Arrays.asList(tokens2));
        Set<String> inter = new HashSet<>(s1);
        inter.retainAll(s2);
        int union = s1.size() + s2.size() - inter.size();
        return union == 0 ? 0.0 : (double) inter.size() / union;
    }

    double computeAuthorSimilarity(PublicationDuplicateProfile p1, PublicationDuplicateProfile p2) {
        if (!p1.internalAuthorUuids().isEmpty() && !p2.internalAuthorUuids().isEmpty()) {
            int commonUuid = 0;
            for (String u : p1.internalAuthorUuids()) {
                if (p2.internalAuthorUuids().contains(u)) commonUuid++;
            }
            if (commonUuid > 0) {
                int minSize = Math.min(p1.internalAuthorUuids().size(), p2.internalAuthorUuids().size());
                return (double) commonUuid / Math.max(1, minSize);
            }
        }
        Set<String> ln1 = p1.normalizedAuthorLastNames();
        Set<String> ln2 = p2.normalizedAuthorLastNames();
        if (ln1.isEmpty() || ln2.isEmpty()) {
            return 0.0;
        }
        int matches = 0;
        for (String a1 : ln1) {
            if (ln2.contains(a1)) {
                matches++;
                continue;
            }
            String firstWord1 = firstWord(a1);
            if (firstWord1.length() >= 3) {
                for (String a2 : ln2) {
                    if (firstWord1.equals(firstWord(a2))) {
                        matches++;
                        break;
                    }
                }
            }
        }
        return (double) matches / Math.max(1, Math.min(ln1.size(), ln2.size()));
    }

    private String firstWord(String s) {
        int sp = s.indexOf(' ');
        return sp > 0 ? s.substring(0, sp) : s;
    }

    public String chooseRecommendedMaster(PublicationDuplicateProfile p1, PublicationDuplicateProfile p2) {
        return compareMasterPriority(p1, p2) <= 0 ? p1.uuid() : p2.uuid();
    }

    private int compareMasterPriority(PublicationDuplicateProfile a, PublicationDuplicateProfile b) {
        int c = Integer.compare(b.completenessScore(), a.completenessScore());
        if (c != 0) return c;
        if (a.pureId() != null && b.pureId() != null) {
            c = Long.compare(a.pureId(), b.pureId());
            if (c != 0) return c;
        } else if (a.pureId() != null) {
            return -1;
        } else if (b.pureId() != null) {
            return 1;
        }
        return a.uuid().compareTo(b.uuid());
    }

    // ─── Connected Clusters ──────────────────────────────────────────────────

    private List<Map<String, Object>> buildClusters(
            List<PublicationDuplicateProfile> profiles,
            List<CandidateMatch> clusterEdges
    ) {
        if (clusterEdges.isEmpty()) {
            return List.of();
        }
        int n = profiles.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;

        for (CandidateMatch edge : clusterEdges) {
            union(parent, edge.leftIdx(), edge.rightIdx());
        }

        Map<Integer, List<Integer>> memberMap = new LinkedHashMap<>();
        Set<Integer> activeNodes = new HashSet<>();
        for (CandidateMatch edge : clusterEdges) {
            activeNodes.add(edge.leftIdx());
            activeNodes.add(edge.rightIdx());
        }
        for (int node : activeNodes) {
            int root = find(parent, node);
            memberMap.computeIfAbsent(root, k -> new ArrayList<>()).add(node);
        }

        Map<Integer, List<CandidateMatch>> edgesByRoot = new HashMap<>();
        for (CandidateMatch edge : clusterEdges) {
            int root = find(parent, edge.leftIdx());
            edgesByRoot.computeIfAbsent(root, k -> new ArrayList<>()).add(edge);
        }

        List<Map<String, Object>> clusters = new ArrayList<>();
        int clusterSeq = 1;
        for (Map.Entry<Integer, List<Integer>> entry : memberMap.entrySet()) {
            List<Integer> nodeIndices = entry.getValue();
            if (nodeIndices.size() < 2) continue;

            List<PublicationDuplicateProfile> members = nodeIndices.stream()
                    .map(profiles::get)
                    .sorted(this::compareMasterPriority)
                    .toList();

            List<CandidateMatch> edges = edgesByRoot.getOrDefault(entry.getKey(), List.of());
            double maxScore = edges.stream().mapToDouble(CandidateMatch::score).max().orElse(0.0);
            List<String> categories = edges.stream().map(CandidateMatch::matchCategory).distinct().toList();
            List<String> edgeIds = edges.stream()
                    .map(e -> PublicationDuplicateDecision.buildEdgeId(profiles.get(e.leftIdx()).uuid(), profiles.get(e.rightIdx()).uuid()))
                    .toList();

            String masterUuid = members.get(0).uuid();
            List<Map<String, Object>> serializedMembers = new ArrayList<>(members.size());
            for (int k = 0; k < members.size(); k++) {
                Map<String, Object> m = serializeProfile(members.get(k));
                m.put("role", k == 0 ? "MASTER" : "SECONDARY");
                serializedMembers.add(m);
            }

            Map<String, Object> clusterMap = new LinkedHashMap<>();
            clusterMap.put("clusterId", "CL-" + String.format("%04d", clusterSeq++));
            clusterMap.put("size", members.size());
            clusterMap.put("recommendedMasterUuid", masterUuid);
            clusterMap.put("maxScore", round4(maxScore));
            clusterMap.put("categories", categories);
            clusterMap.put("edgeIds", edgeIds);
            clusterMap.put("members", serializedMembers);
            clusters.add(clusterMap);
        }

        clusters.sort((a, b) -> {
            int c = Integer.compare((Integer) b.get("size"), (Integer) a.get("size"));
            if (c != 0) return c;
            return Double.compare(((Number) b.get("maxScore")).doubleValue(), ((Number) a.get("maxScore")).doubleValue());
        });
        return clusters;
    }

    private int find(int[] parent, int x) {
        while (parent[x] != x) {
            parent[x] = parent[parent[x]];
            x = parent[x];
        }
        return x;
    }

    private void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra != rb) parent[rb] = ra;
    }

    // ─── Inverted Token Index (Fuzzy Candidate Generation) ───────────────────

    private static final class TitleTokenIndex {
        private final int[][] tokensOf;
        private final int[][] postings;
        private final int[][] neighbours;

        private TitleTokenIndex(int[][] tokensOf, int[][] postings, int[][] neighbours) {
            this.tokensOf = tokensOf;
            this.postings = postings;
            this.neighbours = neighbours;
        }

        static TitleTokenIndex build(List<PublicationDuplicateProfile> profiles) {
            int n = profiles.size();
            Map<String, Integer> ids = new HashMap<>();
            List<String> vocab = new ArrayList<>();
            int[][] tokensOf = new int[n][];

            for (int i = 0; i < n; i++) {
                String[] tokens = profiles.get(i).titleTokens();
                int[] arr = new int[tokens.length];
                for (int k = 0; k < tokens.length; k++) {
                    Integer id = ids.get(tokens[k]);
                    if (id == null) {
                        id = vocab.size();
                        ids.put(tokens[k], id);
                        vocab.add(tokens[k]);
                    }
                    arr[k] = id;
                }
                tokensOf[i] = arr;
            }

            int v = vocab.size();
            int[] df = new int[v];
            for (int i = 0; i < n; i++) {
                for (int t : tokensOf[i]) {
                    df[t]++;
                }
            }
            int[][] postings = new int[v][];
            for (int t = 0; t < v; t++) {
                postings[t] = new int[df[t]];
            }
            int[] fill = new int[v];
            for (int i = 0; i < n; i++) {
                for (int t : tokensOf[i]) {
                    postings[t][fill[t]++] = i;
                }
            }
            return new TitleTokenIndex(tokensOf, postings, buildEditDistanceOneNeighbours(vocab));
        }

        /**
         * Deletion index for edit distance <= 1 on tokens of length >= 5.
         */
        private static int[][] buildEditDistanceOneNeighbours(List<String> vocab) {
            int v = vocab.size();
            int total = 0;
            for (String s : vocab) {
                if (s.length() >= 5) {
                    total += 1 + s.length();
                }
            }
            if (total == 0) {
                return new int[v][0];
            }
            long[] entries = new long[total];
            int m = 0;
            for (int id = 0; id < v; id++) {
                String s = vocab.get(id);
                if (s.length() < 5) continue;
                entries[m++] = pack(variantHash(s, -1), id);
                for (int a = 0; a < s.length(); a++) {
                    entries[m++] = pack(variantHash(s, a), id);
                }
            }
            Arrays.sort(entries, 0, m);

            long[] edges = new long[1024];
            int edgeCount = 0;
            int start = 0;
            while (start < m) {
                long key = entries[start] >>> 24;
                int end = start + 1;
                while (end < m && (entries[end] >>> 24) == key) end++;
                for (int a = start; a < end - 1; a++) {
                    int ida = (int) (entries[a] & 0xFFFFFFL);
                    String sa = vocab.get(ida);
                    for (int b = a + 1; b < end; b++) {
                        int idb = (int) (entries[b] & 0xFFFFFFL);
                        if (ida == idb) continue;
                        String sb = vocab.get(idb);
                        if (Math.abs(sa.length() - sb.length()) > 1) continue;
                        if (CurationTextNormalizer.levenshteinDistance(sa, sb) > 1) continue;
                        if (edgeCount == edges.length) edges = Arrays.copyOf(edges, edges.length * 2);
                        edges[edgeCount++] = ((long) Math.min(ida, idb) << 32) | Math.max(ida, idb);
                    }
                }
                start = end;
            }

            Arrays.sort(edges, 0, edgeCount);
            int[] degree = new int[v];
            long prev = -1;
            int unique = 0;
            for (int e = 0; e < edgeCount; e++) {
                if (edges[e] == prev) continue;
                prev = edges[e];
                edges[unique++] = prev;
                degree[(int) (prev >>> 32)]++;
                degree[(int) (prev & 0xFFFFFFFFL)]++;
            }
            int[][] neighbours = new int[v][];
            for (int t = 0; t < v; t++) neighbours[t] = new int[degree[t]];
            int[] pos = new int[v];
            for (int e = 0; e < unique; e++) {
                int a = (int) (edges[e] >>> 32);
                int b = (int) (edges[e] & 0xFFFFFFFFL);
                neighbours[a][pos[a]++] = b;
                neighbours[b][pos[b]++] = a;
            }
            return neighbours;
        }

        private static long pack(long hash, int id) {
            return ((hash >>> 24) << 24) | id;
        }

        private static long variantHash(String s, int skip) {
            long h = 0xcbf29ce484222325L;
            for (int k = 0; k < s.length(); k++) {
                if (k == skip) continue;
                h ^= s.charAt(k);
                h *= 0x100000001b3L;
            }
            return h ^ (h >>> 29);
        }

        int collectCandidates(int i, double threshold, int[] seen, int[] out) {
            int[] tokens = tokensOf[i];
            int len = tokens.length;
            if (len == 0) return 0;

            int need = Math.min(len, Math.max(1, (int) Math.ceil(threshold * len - 1e-9)));
            int probe = len - need + 1;

            Integer[] order = new Integer[len];
            for (int k = 0; k < len; k++) order[k] = tokens[k];
            Arrays.sort(order, (a, b) -> {
                int c = Integer.compare(postings[a].length, postings[b].length);
                return c != 0 ? c : Integer.compare(a, b);
            });

            int count = 0;
            int stamp = i + 1;
            for (int k = 0; k < probe; k++) {
                int token = order[k];
                count = collectFrom(postings[token], i, stamp, seen, out, count);
                for (int neighbour : neighbours[token]) {
                    count = collectFrom(postings[neighbour], i, stamp, seen, out, count);
                }
            }
            return count;
        }

        private static int collectFrom(int[] posting, int i, int stamp, int[] seen, int[] out, int count) {
            int idx = Arrays.binarySearch(posting, i);
            idx = idx >= 0 ? idx + 1 : -idx - 1;
            for (; idx < posting.length; idx++) {
                int j = posting[idx];
                if (seen[j] != stamp) {
                    seen[j] = stamp;
                    out[count++] = j;
                }
            }
            return count;
        }
    }

    // ─── Document Extraction & Normalization Helpers ─────────────────────────

    private String cleanTitleDisplay(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String cleaned = PublicacionDocumentUtils.cleanRawTitle(raw);
        cleaned = cleaned.replaceAll("\\\\[a-zA-Z]+[0-9]*\\s*", " ").replaceAll("\\s+", " ").trim();
        return cleaned;
    }

    String normalizeTitleForComparison(String rawTitle) {
        if (rawTitle == null || rawTitle.isBlank()) return "";
        String s = PublicacionDocumentUtils.decodeHtmlEntities(rawTitle);
        s = s.replaceAll("(?i)<[^>]+>", " ");
        s = s.replaceAll("\\\\[a-zA-Z]+[0-9]*", " ");
        s = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\s]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        return s;
    }

    private String[] extractUniqueTokens(String normalizedTitle) {
        if (normalizedTitle == null || normalizedTitle.isBlank()) {
            return new String[0];
        }
        String[] parts = normalizedTitle.split("\\s+");
        Set<String> unique = new LinkedHashSet<>();
        for (String part : parts) {
            if (!part.isBlank()) {
                unique.add(part);
            }
        }
        return unique.toArray(new String[0]);
    }

    private String extractTextNode(Object node) {
        if (node == null) return "";
        if (node instanceof String s) return s;
        if (node instanceof Document d) {
            for (String key : List.of("value", "en_GB", "ca_ES", "es_ES")) {
                Object val = d.get(key);
                if (val instanceof String s && !s.isBlank()) {
                    return s;
                }
            }
            for (Object val : d.values()) {
                if (val instanceof String s && !s.isBlank()) {
                    return s;
                }
            }
        }
        return "";
    }

    private Integer extractPublicationYear(Document doc) {
        Integer subYear = extractInt(doc.get("submissionYear"));
        if (subYear != null) return subYear;

        Document pubDate = doc.get("publicationDate") instanceof Document d ? d : null;
        if (pubDate != null) {
            Integer y = extractInt(pubDate.get("year"));
            if (y != null) return y;
        }

        List<Document> statuses = PublicacionDocumentUtils.getListDocument(doc, "publicationStatuses");
        for (Document st : statuses) {
            Document stDate = st.get("publicationDate") instanceof Document d ? d : null;
            if (stDate != null) {
                Integer y = extractInt(stDate.get("year"));
                if (y != null) return y;
            }
        }
        return null;
    }

    private String extractTypeLabel(Document typeDoc, String fallbackDiscriminator) {
        if (typeDoc != null && typeDoc.get("term") instanceof Document term) {
            for (String key : List.of("ca_ES", "es_ES", "en_GB")) {
                Object val = term.get(key);
                if (val instanceof String s && !s.isBlank()) {
                    return s.trim();
                }
            }
        }
        return trimToEmpty(fallbackDiscriminator);
    }

    private void extractIdentifiers(Document doc, Set<String> normalizedDois, Set<String> strongExternalIds) {
        List<Document> evs = PublicacionDocumentUtils.getListDocument(doc, "electronicVersions");
        for (Document ev : evs) {
            String doi = normalizeDoi(ev.getString("doi"));
            if (doi != null && !doi.isBlank()) {
                normalizedDois.add(doi);
            }
        }

        List<Document> ids = PublicacionDocumentUtils.getListDocument(doc, "identifiers");
        for (Document id : ids) {
            String rawVal = id.getString("value");
            if (rawVal == null || rawVal.isBlank()) {
                rawVal = id.getString("id");
            }
            if (rawVal == null || rawVal.isBlank()) continue;

            String idSource = trimToEmpty(id.getString("idSource")).toLowerCase(Locale.ROOT);
            String typeDisc = trimToEmpty(id.getString("typeDiscriminator")).toLowerCase(Locale.ROOT);
            String typeUri = trimToEmpty(PublicacionDocumentUtils.nestedString(id, "type", "uri")).toLowerCase(Locale.ROOT);
            String hint = idSource + " " + typeDisc + " " + typeUri;

            if (hint.contains("isbn") || hint.contains("issn")) {
                continue;
            }

            String candidateDoi = normalizeDoi(rawVal);
            if (hint.contains("doi") || (candidateDoi != null && candidateDoi.startsWith("10."))) {
                if (candidateDoi != null && !candidateDoi.isBlank()) {
                    normalizedDois.add(candidateDoi);
                }
                continue;
            }

            String cleanVal = rawVal.trim().toLowerCase(Locale.ROOT);
            if (hint.contains("scopus") || hint.contains("eid") || cleanVal.startsWith("2-s2.0-")) {
                strongExternalIds.add("scopus:" + cleanVal);
            } else if (hint.contains("wos") || hint.contains("isi") || hint.contains("webofscience") || cleanVal.startsWith("wos:")) {
                String stripped = cleanVal.startsWith("wos:") ? cleanVal.substring(4).trim() : cleanVal;
                if (!stripped.isEmpty()) strongExternalIds.add("wos:" + stripped);
            } else if (hint.contains("pubmed") || hint.contains("pmid")) {
                strongExternalIds.add("pmid:" + cleanVal);
            } else if (hint.contains("arxiv") || cleanVal.startsWith("arxiv:")) {
                String stripped = cleanVal.startsWith("arxiv:") ? cleanVal.substring(6).trim() : cleanVal;
                if (!stripped.isEmpty()) strongExternalIds.add("arxiv:" + stripped);
            }
        }
    }

    private String extractAuthors(
            Document doc,
            Set<String> internalAuthorUuids,
            Set<String> normalizedAuthorLastNames
    ) {
        List<Document> contributors = PublicacionDocumentUtils.getListDocument(doc, "contributors");
        if (contributors.isEmpty()) {
            return "Sense autors";
        }
        List<String> displayNames = new ArrayList<>();
        for (Document c : contributors) {
            Document person = c.get("person") instanceof Document d ? d : null;
            if (person != null) {
                String pUuid = trimToEmpty(person.getString("uuid"));
                if (!pUuid.isEmpty()) {
                    internalAuthorUuids.add(pUuid);
                }
            }
            Document name = c.get("name") instanceof Document d ? d : null;
            if (name != null) {
                String ln = trimToEmpty(name.getString("lastName"));
                String fn = trimToEmpty(name.getString("firstName"));
                if (!ln.isEmpty()) {
                    String normLn = CurationTextNormalizer.normalizeText(ln);
                    if (!normLn.isEmpty()) {
                        normalizedAuthorLastNames.add(normLn);
                    }
                }
                if (!ln.isEmpty() && !fn.isEmpty()) {
                    displayNames.add(ln + ", " + fn);
                } else if (!ln.isEmpty()) {
                    displayNames.add(ln);
                } else if (!fn.isEmpty()) {
                    displayNames.add(fn);
                }
            }
        }
        return displayNames.isEmpty() ? "Sense autors" : String.join(" | ", displayNames);
    }

    private String extractJournalTitle(Document journalAssoc) {
        if (journalAssoc == null) return "";
        String t = extractTextNode(journalAssoc.get("title"));
        if (!t.isBlank()) return t.trim();
        if (journalAssoc.get("journal") instanceof Document journal) {
            String jt = extractTextNode(journal.get("name"));
            if (!jt.isBlank()) return jt.trim();
            jt = extractTextNode(journal.get("title"));
            if (!jt.isBlank()) return jt.trim();
        }
        return "";
    }

    private String extractJournalIssn(Document journalAssoc) {
        if (journalAssoc == null) return "";
        Object issnObj = journalAssoc.get("issn");
        if (issnObj instanceof String s && !s.isBlank()) {
            return s.trim();
        }
        if (issnObj instanceof Document d) {
            String v = d.getString("issn");
            if (v == null || v.isBlank()) v = d.getString("value");
            if (v != null && !v.isBlank()) return v.trim();
        }
        return "";
    }

    private String extractStringField(Document doc, Document journalAssoc, String key) {
        Object val = doc.get(key);
        if (val == null && journalAssoc != null) {
            val = journalAssoc.get(key);
        }
        return val != null ? String.valueOf(val).trim() : "";
    }

    private boolean hasNonBlankAbstract(Document doc) {
        Object ab = doc.get("abstract");
        if (ab instanceof Document d) {
            for (Object v : d.values()) {
                if (v instanceof String s && !s.isBlank()) return true;
            }
        } else if (ab instanceof String s && !s.isBlank()) {
            return true;
        }
        return false;
    }

    private boolean hasOpenAccessOrFile(Document doc) {
        List<Document> evs = PublicacionDocumentUtils.getListDocument(doc, "electronicVersions");
        for (Document ev : evs) {
            if (!trimToEmpty(ev.getString("link")).isEmpty()) return true;
            if (ev.get("file") instanceof Document file) {
                if (!trimToEmpty(file.getString("url")).isEmpty() || !trimToEmpty(file.getString("fileURL")).isEmpty()) {
                    return true;
                }
            }
            if (ev.get("accessType") instanceof Document at) {
                String uri = trimToEmpty(at.getString("uri")).toLowerCase(Locale.ROOT);
                if (uri.contains("/open")) return true;
                if (at.get("term") instanceof Document term) {
                    for (Object v : term.values()) {
                        if (v instanceof String s) {
                            String ls = s.toLowerCase(Locale.ROOT);
                            if (ls.equals("open") || ls.equals("obert") || ls.equals("abierto")) return true;
                        }
                    }
                }
            }
        }
        List<Document> links = PublicacionDocumentUtils.getListDocument(doc, "links");
        for (Document lk : links) {
            if (!trimToEmpty(lk.getString("url")).isEmpty()) return true;
        }
        return false;
    }

    private Map<String, Object> serializeProfile(PublicationDuplicateProfile p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uuid", p.uuid());
        m.put("pureId", p.pureId());
        m.put("title", p.title());
        m.put("subTitle", p.subTitle());
        m.put("combinedTitle", p.combinedTitle());
        m.put("year", p.year());
        m.put("typeUri", p.typeUri());
        m.put("typeLabel", p.typeLabel());
        m.put("typeDiscriminator", p.typeDiscriminator());
        m.put("workflowStep", p.workflowStep());
        m.put("dois", new ArrayList<>(p.normalizedDois()));
        m.put("strongExternalIds", new ArrayList<>(p.strongExternalIds()));
        m.put("authorsDisplay", p.authorsDisplay());
        m.put("journalTitle", p.journalTitle());
        m.put("issn", p.issn());
        m.put("volume", p.volume());
        m.put("pages", p.pages());
        m.put("hasAbstract", p.hasAbstract());
        m.put("hasOpenAccessOrFile", p.hasOpenAccessOrFile());
        m.put("managingOrgUuid", p.managingOrgUuid());
        m.put("completenessScore", p.completenessScore());
        m.put("previousUuids", p.previousUuids() != null ? p.previousUuids() : List.of());
        return m;
    }

    private Map<String, Object> buildEmptyResult(int totalProfiles, double threshold, int maxPairs) {
        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("totalPairs", 0);
        kpis.put("totalClusters", 0);
        kpis.put("exactIdentifier", 0);
        kpis.put("exactTitleAuthor", 0);
        kpis.put("fuzzyMetadata", 0);
        kpis.put("linkedVersion", 0);
        kpis.put("pending", 0);
        kpis.put("confirmed", 0);
        kpis.put("resolved", 0);
        kpis.put("linkedDecisions", 0);
        kpis.put("falsePositives", 0);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("pairs", List.of());
        res.put("clusters", List.of());
        res.put("kpis", kpis);
        res.put("totalProfiles", totalProfiles);
        res.put("totalPairs", 0);
        res.put("totalClusters", 0);
        res.put("threshold", threshold);
        res.put("maxPairs", maxPairs);
        res.put("truncated", false);
        return res;
    }

    private static long packPairKey(int i, int j) {
        int a = Math.min(i, j);
        int b = Math.max(i, j);
        return ((long) a << 32) | (b & 0xFFFFFFFFL);
    }

    private String edgeIdFor(List<PublicationDuplicateProfile> profiles, CandidateMatch m) {
        return PublicationDuplicateDecision.buildEdgeId(
                profiles.get(m.leftIdx()).uuid(),
                profiles.get(m.rightIdx()).uuid()
        );
    }

    private static double round4(double val) {
        return Math.round(val * 10000.0) / 10000.0;
    }

    private static String trimToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    // ─── Publication Merge Logic ─────────────────────────────────────────────

    /**
     * Fusiona les metadades faltants d'una o més publicacions secundàries dins de la fitxa mestra,
     * tot registrant els UUIDs absorbits a {@code previousUuids} (i {@code prettyUrlIdentifiers})
     * seguint l'estàndard natiu de Pure/Egreta.
     */
    public Document mergePublicationDocuments(Document masterDoc, List<Document> sourceDocs) {
        if (masterDoc == null) {
            return null;
        }
        Document merged = deepCopyDocument(masterDoc);
        if (sourceDocs == null || sourceDocs.isEmpty()) {
            return merged;
        }

        String masterUuid = trimToEmpty(merged.getString("uuid"));
        Set<String> prevUuids = new LinkedHashSet<>(extractStringList(merged.get("previousUuids")));
        Set<String> prettyUrls = new LinkedHashSet<>(extractStringList(merged.get("prettyUrlIdentifiers")));

        for (Document source : sourceDocs) {
            if (source == null) continue;
            String srcUuid = trimToEmpty(source.getString("uuid"));
            if (!srcUuid.isEmpty() && !srcUuid.equals(masterUuid)) {
                prevUuids.add(srcUuid);
            }
            for (String oldUuid : extractStringList(source.get("previousUuids"))) {
                if (!oldUuid.equals(masterUuid)) {
                    prevUuids.add(oldUuid);
                }
            }
            prettyUrls.addAll(extractStringList(source.get("prettyUrlIdentifiers")));

            copySubDocIfMissingText(merged, source, "subTitle");
            copySubDocIfMissingText(merged, source, "translatedTitle");
            copyScalarIfMissing(merged, source, "volume");
            copyScalarIfMissing(merged, source, "pages");
            copyScalarIfMissing(merged, source, "articleNumber");
            copyScalarIfMissing(merged, source, "numberOfPages");
            copyScalarIfMissing(merged, source, "journalNumber");

            mergeJournalAssociation(merged, source);
            mergeAbstractMap(merged, source);
            mergeElectronicVersions(merged, source);
            mergeIdentifiersList(merged, source);
            mergeLinksList(merged, source);
            mergeStringListField(merged, source, "printISBNs");
            mergeStringListField(merged, source, "electronicISBNs");
            mergeContributorLinks(merged, source);
        }

        if (!prevUuids.isEmpty() || merged.containsKey("previousUuids")) {
            merged.put("previousUuids", new ArrayList<>(prevUuids));
        }
        if (!prettyUrls.isEmpty() || merged.containsKey("prettyUrlIdentifiers")) {
            merged.put("prettyUrlIdentifiers", new ArrayList<>(prettyUrls));
        }
        return merged;
    }

    private Document deepCopyDocument(Document src) {
        Document copy = new Document();
        for (Map.Entry<String, Object> entry : src.entrySet()) {
            copy.put(entry.getKey(), deepCopyValue(entry.getValue()));
        }
        return copy;
    }

    private Object deepCopyValue(Object val) {
        if (val instanceof Document d) {
            return deepCopyDocument(d);
        }
        if (val instanceof Map<?, ?> m) {
            Document d = new Document();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                d.put(String.valueOf(e.getKey()), deepCopyValue(e.getValue()));
            }
            return d;
        }
        if (val instanceof List<?> list) {
            List<Object> copiedList = new ArrayList<>(list.size());
            for (Object item : list) {
                copiedList.add(deepCopyValue(item));
            }
            return copiedList;
        }
        return val;
    }

    private List<String> extractStringList(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof String s && !s.isBlank()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    private void copySubDocIfMissingText(Document merged, Document source, String field) {
        if (extractTextNode(merged.get(field)).isBlank() && !extractTextNode(source.get(field)).isBlank()) {
            merged.put(field, deepCopyValue(source.get(field)));
        }
    }

    private void copyScalarIfMissing(Document merged, Document source, String field) {
        Object cur = merged.get(field);
        boolean empty = cur == null || String.valueOf(cur).isBlank();
        Object incoming = source.get(field);
        if (empty && incoming != null && !String.valueOf(incoming).isBlank()) {
            merged.put(field, deepCopyValue(incoming));
        }
    }

    private void mergeJournalAssociation(Document merged, Document source) {
        Object srcJaObj = source.get("journalAssociation");
        if (!(srcJaObj instanceof Document srcJa)) return;
        Object curJaObj = merged.get("journalAssociation");
        if (!(curJaObj instanceof Document curJa)) {
            merged.put("journalAssociation", deepCopyDocument(srcJa));
            return;
        }
        if (curJa.get("issn") == null && srcJa.get("issn") != null) {
            curJa.put("issn", deepCopyValue(srcJa.get("issn")));
        }
        if (curJa.get("journal") == null && srcJa.get("journal") != null) {
            curJa.put("journal", deepCopyValue(srcJa.get("journal")));
        }
        if (extractTextNode(curJa.get("title")).isBlank() && !extractTextNode(srcJa.get("title")).isBlank()) {
            curJa.put("title", deepCopyValue(srcJa.get("title")));
        }
    }

    private void mergeAbstractMap(Document merged, Document source) {
        Object srcAb = source.get("abstract");
        if (!(srcAb instanceof Document srcDoc) || srcDoc.isEmpty()) return;
        Object curAb = merged.get("abstract");
        Document curDoc = curAb instanceof Document d ? d : new Document();
        for (Map.Entry<String, Object> entry : srcDoc.entrySet()) {
            Object curVal = curDoc.get(entry.getKey());
            boolean curBlank = !(curVal instanceof String s) || s.isBlank();
            if (curBlank && entry.getValue() instanceof String srcText && !srcText.isBlank()) {
                curDoc.put(entry.getKey(), srcText);
            }
        }
        if (!curDoc.isEmpty()) {
            merged.put("abstract", curDoc);
        }
    }

    private void mergeElectronicVersions(Document merged, Document source) {
        List<Document> srcEvs = PublicacionDocumentUtils.getListDocument(source, "electronicVersions");
        if (srcEvs.isEmpty()) return;
        List<Document> curEvs = PublicacionDocumentUtils.getListDocument(merged, "electronicVersions");
        Set<String> seenKeys = new HashSet<>();
        for (Document ev : curEvs) {
            String k = electronicVersionKey(ev);
            if (!k.isEmpty()) seenKeys.add(k);
        }
        for (Document ev : srcEvs) {
            String k = electronicVersionKey(ev);
            if (k.isEmpty() || seenKeys.add(k)) {
                curEvs.add(deepCopyDocument(ev));
            }
        }
        merged.put("electronicVersions", curEvs);
    }

    private String electronicVersionKey(Document ev) {
        String doi = normalizeDoi(ev.getString("doi"));
        if (doi != null) return "doi:" + doi;
        String link = trimToEmpty(ev.getString("link")).toLowerCase(Locale.ROOT);
        if (!link.isEmpty()) return "link:" + link;
        String fileUrl = trimToEmpty(PublicacionDocumentUtils.nestedString(ev, "file", "url")).toLowerCase(Locale.ROOT);
        if (fileUrl.isEmpty()) fileUrl = trimToEmpty(PublicacionDocumentUtils.nestedString(ev, "file", "fileURL")).toLowerCase(Locale.ROOT);
        return fileUrl.isEmpty() ? "" : "file:" + fileUrl;
    }

    private void mergeIdentifiersList(Document merged, Document source) {
        List<Document> srcIds = PublicacionDocumentUtils.getListDocument(source, "identifiers");
        if (srcIds.isEmpty()) return;
        List<Document> curIds = PublicacionDocumentUtils.getListDocument(merged, "identifiers");
        Set<String> seenKeys = new HashSet<>();
        for (Document id : curIds) {
            String k = identifierKey(id);
            if (!k.isEmpty()) seenKeys.add(k);
        }
        for (Document id : srcIds) {
            String k = identifierKey(id);
            if (!k.isEmpty() && seenKeys.add(k)) {
                curIds.add(deepCopyDocument(id));
            }
        }
        merged.put("identifiers", curIds);
    }

    private String identifierKey(Document id) {
        String val = trimToEmpty(id.getString("value"));
        if (val.isEmpty()) val = trimToEmpty(id.getString("id"));
        if (val.isEmpty()) return "";
        String normDoi = normalizeDoi(val);
        String src = trimToEmpty(id.getString("idSource"));
        if (src.isEmpty()) src = trimToEmpty(id.getString("typeDiscriminator"));
        if ("doi".equalsIgnoreCase(src) || (normDoi != null && normDoi.startsWith("10."))) {
            return "doi:" + (normDoi != null ? normDoi : val.toLowerCase(Locale.ROOT));
        }
        return src.toLowerCase(Locale.ROOT) + ":" + val.toLowerCase(Locale.ROOT);
    }

    private void mergeLinksList(Document merged, Document source) {
        List<Document> srcLinks = PublicacionDocumentUtils.getListDocument(source, "links");
        if (srcLinks.isEmpty()) return;
        List<Document> curLinks = PublicacionDocumentUtils.getListDocument(merged, "links");
        Set<String> seenUrls = new HashSet<>();
        for (Document lk : curLinks) {
            String u = trimToEmpty(lk.getString("url")).toLowerCase(Locale.ROOT);
            if (!u.isEmpty()) seenUrls.add(u);
        }
        for (Document lk : srcLinks) {
            String u = trimToEmpty(lk.getString("url")).toLowerCase(Locale.ROOT);
            if (!u.isEmpty() && seenUrls.add(u)) {
                curLinks.add(deepCopyDocument(lk));
            }
        }
        merged.put("links", curLinks);
    }

    private void mergeStringListField(Document merged, Document source, String field) {
        List<String> srcVals = extractStringList(source.get(field));
        if (srcVals.isEmpty()) return;
        Set<String> all = new LinkedHashSet<>(extractStringList(merged.get(field)));
        all.addAll(srcVals);
        merged.put(field, new ArrayList<>(all));
    }

    private void mergeContributorLinks(Document merged, Document source) {
        List<Document> curContribs = PublicacionDocumentUtils.getListDocument(merged, "contributors");
        List<Document> srcContribs = PublicacionDocumentUtils.getListDocument(source, "contributors");
        if (curContribs.isEmpty() || srcContribs.isEmpty()) return;

        Map<String, Document> linkedByLastName = new HashMap<>();
        for (Document sc : srcContribs) {
            String pUuid = trimToEmpty(PublicacionDocumentUtils.nestedString(sc, "person", "uuid"));
            String lastName = CurationTextNormalizer.normalizeText(PublicacionDocumentUtils.nestedString(sc, "name", "lastName"));
            if (!pUuid.isEmpty() && !lastName.isEmpty()) {
                linkedByLastName.putIfAbsent(lastName, sc);
            }
        }
        if (linkedByLastName.isEmpty()) return;

        for (Document cc : curContribs) {
            String curPUuid = trimToEmpty(PublicacionDocumentUtils.nestedString(cc, "person", "uuid"));
            if (!curPUuid.isEmpty()) continue;
            String lastName = CurationTextNormalizer.normalizeText(PublicacionDocumentUtils.nestedString(cc, "name", "lastName"));
            Document match = linkedByLastName.get(lastName);
            if (match != null) {
                cc.put("person", deepCopyValue(match.get("person")));
                if (cc.get("organisationalUnits") == null && match.get("organisationalUnits") != null) {
                    cc.put("organisationalUnits", deepCopyValue(match.get("organisationalUnits")));
                }
            }
        }
        merged.put("contributors", curContribs);
    }

    private static Long extractLong(Object obj) {
        if (obj instanceof Number n) return n.longValue();
        if (obj instanceof String s && !s.isBlank()) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Integer extractInt(Object obj) {
        if (obj instanceof Number n) return n.intValue();
        if (obj instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private record CandidateMatch(
            int leftIdx,
            int rightIdx,
            String matchCategory,
            double score,
            double titleSimilarity,
            double authorSimilarity,
            List<String> reasons
    ) {}
}
