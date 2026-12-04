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
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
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
            if (profile.orcid() != null && !profile.orcid().isBlank()) {
                List<Document> byOrcid = persons.find(new Document("orcid", profile.orcid())).limit(1).into(new ArrayList<>());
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
        String personUuid = resolvePersonUuid(profile);
        List<CvnAnalyzedItem> analyzed = new ArrayList<>();
        boolean pureWarningRecorded = false;

        for (CvnItem item : items) {
            PureMappingResult mapping = pureMapper.map(item);
            if (!mapping.loadable() || mapping.pureType() == PureEntityType.PROFILE_ONLY) {
                analyzed.add(new CvnAnalyzedItem(
                        item, mapping.pureType(), mapping.suggestedSubtype(), false,
                        mapping.mappingReason(), DuplicateStatus.NOT_APPLICABLE, List.of()
                ));
                continue;
            }

            List<DuplicateCandidate> candidates = new ArrayList<>(searchMongo(mapping.pureType(), item));

            if (livePureCheck || mapping.pureType() == PureEntityType.PRIZE || mapping.pureType() == PureEntityType.PROJECT) {
                if (livePureCheck) {
                    try {
                        List<DuplicateCandidate> live = pureApiClient.searchCandidates(mapping.pureType(), item, personUuid, env);
                        if (live != null) {
                            candidates.addAll(live);
                        }
                    } catch (Exception e) {
                        if (!pureWarningRecorded && warningsOut != null) {
                            warningsOut.add("Pure API no disponible o timeout: " + e.getMessage());
                            pureWarningRecorded = true;
                        }
                    }
                }
            }

            List<DuplicateCandidate> top = candidates.stream()
                    .sorted(Comparator.comparingDouble(DuplicateCandidate::matchScore).reversed())
                    .limit(MAX_CANDIDATES)
                    .toList();

            DuplicateStatus status = classifyStatus(top);
            analyzed.add(new CvnAnalyzedItem(
                    item, mapping.pureType(), mapping.suggestedSubtype(), true,
                    mapping.mappingReason(), status, top
            ));
        }
        return analyzed;
    }

    private List<DuplicateCandidate> searchMongo(PureEntityType type, CvnItem item) {
        List<String> collections = switch (type) {
            case RESEARCH_OUTPUT -> List.of("Researchoutputs");
            case PROJECT, AWARD -> List.of("Awards", "Applications");
            case ACTIVITY -> List.of("Activities");
            case STUDENT_THESIS -> List.of("StudentTheses");
            case PRIZE, PROFILE_ONLY -> List.of();
        };
        List<DuplicateCandidate> matches = new ArrayList<>();
        String itemDoi = item.identifiers() != null ? item.identifiers().get("doi") : null;
        String itemProjectCode = item.identifiers() != null ? item.identifiers().get("projectCode") : null;
        String normItemTitle = normalizeText(item.title());

        for (String colName : collections) {
            MongoCollection<Document> col = mongoTemplate.getCollection(colName);
            if (col == null) {
                continue;
            }
            for (Document doc : col.find().limit(MONGO_SCAN_LIMIT).into(new ArrayList<>())) {
                String uuid = doc.getString("uuid");
                String docTitle = extractDocTitle(doc);
                Integer docYear = extractDocYear(doc);
                List<String> reasons = new ArrayList<>();
                double score = 0.0;

                if (itemDoi != null && !itemDoi.isBlank() && docContainsValue(doc, itemDoi)) {
                    score = 1.0;
                    reasons.add("DOI exacto: " + itemDoi);
                } else if (itemProjectCode != null && !itemProjectCode.isBlank() && docContainsValue(doc, itemProjectCode)) {
                    score = 1.0;
                    reasons.add("Código proyecto exacto: " + itemProjectCode);
                } else if (!normItemTitle.isBlank() && !docTitle.isBlank()) {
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

    private DuplicateStatus classifyStatus(List<DuplicateCandidate> top) {
        if (top.isEmpty()) {
            return DuplicateStatus.NEW;
        }
        double best = top.get(0).matchScore();
        if (best >= 0.90) {
            return DuplicateStatus.LIKELY_IN_EGRETA;
        }
        return DuplicateStatus.POSSIBLE_DUPLICATE;
    }

    @SuppressWarnings("unchecked")
    private boolean docContainsValue(Document doc, String target) {
        String targetLower = target.toLowerCase(Locale.ROOT);
        return doc.toJson().toLowerCase(Locale.ROOT).contains(targetLower);
    }

    private String extractDocTitle(Document doc) {
        Object titleObj = doc.get("title");
        if (titleObj instanceof String s) {
            return s;
        }
        if (titleObj instanceof Document td) {
            Object val = td.get("value");
            if (val != null) return String.valueOf(val);
            Object text = td.get("text");
            if (text instanceof Document textDoc && !textDoc.isEmpty()) {
                return String.valueOf(textDoc.values().iterator().next());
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
        if (doc.get("year") instanceof Number n) {
            return n.intValue();
        }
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
