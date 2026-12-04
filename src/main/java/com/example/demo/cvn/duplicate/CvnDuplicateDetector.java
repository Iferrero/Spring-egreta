package com.example.demo.cvn.duplicate;

import com.example.demo.cvn.mapper.CvnPureMapper;
import com.example.demo.cvn.mapper.PureMappingResult;
import com.example.demo.cvn.model.CvnAnalyzedItem;
import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.CvnProfile;
import com.example.demo.cvn.model.DuplicateCandidate;
import com.example.demo.cvn.model.DuplicateStatus;
import com.example.demo.cvn.model.PureEntityType;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Two-layer duplicate detector: fast deterministic MongoDB matching + optional Pure REST API lookup.
 */
@Service
public class CvnDuplicateDetector {

    private static final int MAX_CANDIDATES = 3;
    private static final int MONGO_SCAN_LIMIT = 500;
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9\\s]");

    private final MongoTemplate mongoTemplate;
    private final PureApiClient pureApiClient;
    private final CvnPureMapper pureMapper;

    public CvnDuplicateDetector(MongoTemplate mongoTemplate, PureApiClient pureApiClient, CvnPureMapper pureMapper) {
        this.mongoTemplate = mongoTemplate;
        this.pureApiClient = pureApiClient;
        this.pureMapper = pureMapper;
    }

    public String resolvePersonUuid(CvnProfile profile) {
        if (profile == null) {
            return null;
        }
        try {
            MongoCollection<Document> persons = mongoTemplate.getCollection("Persons");
            if (persons == null) {
                return null;
            }
            String orcid = normalizeOrcid(profile.orcid());
            if (!orcid.isBlank()) {
                List<Document> byOrcid = persons.find(Filters.or(
                        Filters.eq("orcid", orcid),
                        Filters.eq("orcid", "https://orcid.org/" + orcid),
                        Filters.eq("identifiers.value.value", orcid)
                )).limit(1).into(new ArrayList<>());
                if (!byOrcid.isEmpty()) {
                    return byOrcid.get(0).getString("uuid");
                }
            }
            if (profile.fullName() != null && !profile.fullName().isBlank()) {
                String normTarget = normalizeText(profile.fullName());
                for (Document p : persons.find().limit(MONGO_SCAN_LIMIT).into(new ArrayList<>())) {
                    String name = extractPersonName(p);
                    if (!name.isBlank() && tokenSimilarity(normTarget, normalizeText(name)) >= 0.85) {
                        return p.getString("uuid");
                    }
                }
            }
        } catch (Exception ignored) {
            // Person lookup failure must not block CVN analysis
        }
        return null;
    }

    public List<CvnAnalyzedItem> detect(
            CvnProfile profile,
            List<CvnItem> items,
            String env,
            boolean livePureCheck,
            List<String> warningsOut
    ) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        String personUuid = resolvePersonUuid(profile);
        Map<String, List<Document>> collectionCache = new HashMap<>();
        List<CvnAnalyzedItem> analyzed = new ArrayList<>();
        boolean pureApiFailed = false;
        boolean mongoWarningRecorded = false;

        for (CvnItem item : items) {
            if (item == null) {
                continue;
            }
            PureMappingResult mapping = pureMapper.map(item);
            if (!mapping.loadable() || mapping.pureType() == PureEntityType.PROFILE_ONLY) {
                analyzed.add(new CvnAnalyzedItem(
                        item, mapping.pureType(), mapping.suggestedSubtype(), false,
                        mapping.mappingReason(), DuplicateStatus.NOT_APPLICABLE, List.of()
                ));
                continue;
            }

            List<DuplicateCandidate> candidates = new ArrayList<>();
            try {
                candidates.addAll(searchMongo(mapping.pureType(), item, personUuid, collectionCache));
            } catch (Exception e) {
                if (!mongoWarningRecorded && warningsOut != null) {
                    warningsOut.add("Error consultando MongoDB: " + e.getMessage());
                    mongoWarningRecorded = true;
                }
            }

            if (livePureCheck && !pureApiFailed) {
                try {
                    List<DuplicateCandidate> live = pureApiClient.searchCandidates(mapping.pureType(), item, personUuid, env);
                    if (live != null) {
                        candidates.addAll(live);
                    }
                } catch (Exception e) {
                    pureApiFailed = true;
                    if (warningsOut != null) {
                        warningsOut.add("Pure API no disponible o timeout: " + e.getMessage());
                    }
                }
            }

            List<DuplicateCandidate> top = deduplicateAndSort(candidates);
            DuplicateStatus status = classifyStatus(top, item.year());
            analyzed.add(new CvnAnalyzedItem(
                    item, mapping.pureType(), mapping.suggestedSubtype(), true,
                    mapping.mappingReason(), status, top
            ));
        }
        return analyzed;
    }

    private List<DuplicateCandidate> deduplicateAndSort(List<DuplicateCandidate> candidates) {
        Map<String, DuplicateCandidate> byUuid = new LinkedHashMap<>();
        candidates.stream()
                .sorted(Comparator.comparingDouble(DuplicateCandidate::matchScore).reversed())
                .forEach(c -> byUuid.putIfAbsent(c.uuid(), c));
        return byUuid.values().stream().limit(MAX_CANDIDATES).toList();
    }

    private List<DuplicateCandidate> searchMongo(
            PureEntityType type,
            CvnItem item,
            String personUuid,
            Map<String, List<Document>> cache
    ) {
        List<String> collections = switch (type) {
            case RESEARCH_OUTPUT -> List.of("Researchoutputs");
            case PROJECT -> List.of("Projects", "Awards", "Applications");
            case AWARD -> List.of("Awards", "Applications");
            case ACTIVITY -> List.of("Activities");
            case PRIZE -> List.of("Prizes");
            case STUDENT_THESIS -> List.of("StudentTheses");
            case PROFILE_ONLY -> List.of();
        };
        List<DuplicateCandidate> matches = new ArrayList<>();
        String itemDoi = normalizeDoi(item.identifiers() != null ? item.identifiers().get("doi") : null);
        String itemProjectCode = item.identifiers() != null ? item.identifiers().get("projectCode") : null;
        String itemIsbn = item.identifiers() != null ? item.identifiers().get("isbn") : null;
        String itemIssn = item.identifiers() != null ? item.identifiers().get("issn") : null;
        String normItemTitle = normalizeText(item.title());

        for (String colName : collections) {
            List<Document> docs = cache.computeIfAbsent(colName, name -> loadDocsForCollection(name, personUuid));
            for (Document doc : docs) {
                String uuid = doc.getString("uuid");
                String docTitle = extractDocTitle(doc);
                Integer docYear = extractDocYear(doc);
                List<String> reasons = new ArrayList<>();
                double score = 0.0;

                if (!itemDoi.isBlank() && docHasNormalizedDoi(doc, itemDoi)) {
                    score = 1.0;
                    reasons.add("DOI exacto: " + itemDoi);
                } else if (itemProjectCode != null && !itemProjectCode.isBlank() && docHasExactToken(doc, itemProjectCode)) {
                    score = 1.0;
                    reasons.add("Código proyecto exacto: " + itemProjectCode);
                } else if (itemIsbn != null && !itemIsbn.isBlank() && docHasExactToken(doc, itemIsbn)) {
                    score = 0.92;
                    reasons.add("ISBN coincidente: " + itemIsbn);
                } else if (itemIssn != null && !itemIssn.isBlank() && !normItemTitle.isBlank() && docHasExactToken(doc, itemIssn)) {
                    double sim = tokenSimilarity(normItemTitle, normalizeText(docTitle));
                    if (sim >= 0.70) {
                        score = Math.min(1.0, sim + 0.1);
                        reasons.add("ISSN + título coincidente");
                    }
                }

                if (score == 0.0 && !normItemTitle.isBlank() && !docTitle.isBlank()) {
                    double sim = tokenSimilarity(normItemTitle, normalizeText(docTitle));
                    if (sim >= 0.70) {
                        score = sim;
                        reasons.add(String.format(Locale.ROOT, "Similitud título %.0f%%", sim * 100));
                        if (item.year() != null && docYear != null && item.year().equals(docYear)) {
                            score = Math.min(1.0, score + 0.05);
                            reasons.add("Año coincidente (" + docYear + ")");
                        }
                    }
                }

                if (score >= 0.70) {
                    matches.add(new DuplicateCandidate(
                            uuid != null ? uuid : String.valueOf(doc.get("_id")),
                            docTitle,
                            type.name(),
                            docYear,
                            score,
                            reasons,
                            "MONGODB"
                    ));
                }
            }
        }
        return matches;
    }

    private List<Document> loadDocsForCollection(String colName, String personUuid) {
        MongoCollection<Document> col = mongoTemplate.getCollection(colName);
        if (col == null) {
            return List.of();
        }
        if (personUuid != null && !personUuid.isBlank()) {
            Bson personFilter = Filters.or(
                    Filters.eq("contributors.person.uuid", personUuid),
                    Filters.eq("awardHolders.person.uuid", personUuid),
                    Filters.eq("persons.person.uuid", personUuid),
                    Filters.eq("supervisors.person.uuid", personUuid),
                    Filters.eq("participants.person.uuid", personUuid),
                    Filters.eq("applicants.person.uuid", personUuid)
            );
            List<Document> filtered = col.find(personFilter).limit(MONGO_SCAN_LIMIT).into(new ArrayList<>());
            if (!filtered.isEmpty()) {
                return filtered;
            }
        }
        return col.find().limit(MONGO_SCAN_LIMIT).into(new ArrayList<>());
    }

    private DuplicateStatus classifyStatus(List<DuplicateCandidate> top, Integer itemYear) {
        if (top.isEmpty()) {
            return DuplicateStatus.NEW;
        }
        DuplicateCandidate best = top.get(0);
        boolean yearConflict = itemYear != null && best.year() != null && !itemYear.equals(best.year());
        if (best.matchScore() >= 0.90 && !yearConflict) {
            return DuplicateStatus.LIKELY_IN_EGRETA;
        }
        return DuplicateStatus.POSSIBLE_DUPLICATE;
    }

    private boolean docHasNormalizedDoi(Document doc, String normalizedDoi) {
        String json = doc.toJson().toLowerCase(Locale.ROOT);
        return json.contains("\"" + normalizedDoi + "\"") || json.contains("doi.org/" + normalizedDoi + "\"");
    }

    private boolean docHasExactToken(Document doc, String token) {
        String json = doc.toJson().toLowerCase(Locale.ROOT);
        String t = token.trim().toLowerCase(Locale.ROOT);
        return json.contains("\"" + t + "\"");
    }

    private String extractDocTitle(Document doc) {
        String fromTitle = extractLocalizedField(doc.get("title"));
        if (!fromTitle.isBlank()) return fromTitle;
        String fromName = extractLocalizedField(doc.get("name"));
        if (!fromName.isBlank()) return fromName;
        if (doc.get("event") instanceof Document ev) {
            String fromEvent = extractLocalizedField(ev.get("title"));
            if (!fromEvent.isBlank()) return fromEvent;
        }
        return "";
    }

    private String extractLocalizedField(Object field) {
        if (field instanceof String s) {
            return s;
        }
        if (field instanceof Document td) {
            Object val = td.get("value");
            if (val != null) return String.valueOf(val);
            Object text = td.get("text");
            if (text instanceof Document textDoc && !textDoc.isEmpty()) {
                return String.valueOf(textDoc.values().iterator().next());
            }
            if (text instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Document item && item.get("value") != null) {
                return String.valueOf(item.get("value"));
            }
            for (String lang : List.of("ca_ES", "es_ES", "en_GB")) {
                if (td.get(lang) != null) return String.valueOf(td.get(lang));
            }
            if (!td.isEmpty()) {
                Object first = td.values().iterator().next();
                if (first instanceof String s) return s;
            }
        }
        return "";
    }

    private Integer extractDocYear(Document doc) {
        Object statuses = doc.get("publicationStatuses");
        if (statuses instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Document st) {
            Object pubDate = st.get("publicationDate");
            if (pubDate instanceof Document pd && pd.get("year") instanceof Number n) {
                return n.intValue();
            }
        }
        if (doc.get("submissionYear") instanceof Number n) return n.intValue();
        if (doc.get("awardDate") instanceof Document ad && ad.get("year") instanceof Number n) return n.intValue();
        if (doc.get("period") instanceof Document per && per.get("startDate") instanceof Document sd && sd.get("year") instanceof Number n) {
            return n.intValue();
        }
        if (doc.get("actualPeriod") instanceof Document per && per.get("startDate") instanceof Document sd && sd.get("year") instanceof Number n) {
            return n.intValue();
        }
        if (doc.get("year") instanceof Number n) return n.intValue();
        return null;
    }

    private String extractPersonName(Document p) {
        Object name = p.get("name");
        if (name instanceof Document nd) {
            String first = nd.getString("firstName");
            String last = nd.getString("lastName");
            return ((first != null ? first : "") + " " + (last != null ? last : "")).trim();
        }
        return "";
    }

    private static String normalizeOrcid(String orcid) {
        if (orcid == null) return "";
        return orcid.trim().replaceFirst("^https?://orcid\\.org/", "");
    }

    private static String normalizeDoi(String doi) {
        if (doi == null) return "";
        return doi.trim().toLowerCase(Locale.ROOT).replaceFirst("^https?://(dx\\.)?doi\\.org/", "");
    }

    static String normalizeText(String input) {
        if (input == null) {
            return "";
        }
        String nfd = Normalizer.normalize(input, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        return NON_ALNUM.matcher(nfd.toLowerCase(Locale.ROOT)).replaceAll(" ").replaceAll("\\s+", " ").trim();
    }

    static double tokenSimilarity(String a, String b) {
        if (a.isBlank() || b.isBlank()) {
            return 0.0;
        }
        if (a.equals(b)) {
            return 1.0;
        }
        Set<String> tokensA = new HashSet<>(Arrays.asList(a.split(" ")));
        Set<String> tokensB = new HashSet<>(Arrays.asList(b.split(" ")));
        Set<String> intersection = new HashSet<>(tokensA);
        intersection.retainAll(tokensB);
        Set<String> union = new HashSet<>(tokensA);
        union.addAll(tokensB);
        return union.isEmpty() ? 0.0 : (double) intersection.size() / union.size();
    }
}
