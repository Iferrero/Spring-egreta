package com.example.demo.controller;

import com.example.demo.curation.model.PublicationDuplicateDecision;
import com.example.demo.curation.model.PublicationDuplicateProfile;
import com.example.demo.curation.repository.PublicationDuplicateDecisionRepository;
import com.example.demo.curation.service.PublicationDuplicateEngine;
import com.example.demo.service.EgretaApiService;
import com.example.demo.util.PublicacionDocumentUtils;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReplaceOptions;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;

/**
 * Controlador REST per a la detecció, comparació i auditoria de publicacions duplicades (/api/pure/duplicates/*).
 */
@RestController
@RequestMapping("/api/pure/duplicates")
@CrossOrigin(origins = "*")
public class PublicationDuplicatesController {

    private static final long CACHE_TTL_MS = 5 * 60 * 1000L;
    private static final long JOB_TTL_MS = 30 * 60 * 1000L;
    private static final int BATCH_SIZE = 500;

    private static final Bson RESEARCHOUTPUTS_PROJECTION = Projections.fields(
            Projections.include(
                    "uuid", "pureId", "title", "subTitle",
                    "submissionYear", "publicationDate", "publicationStatuses.publicationDate",
                    "type", "typeDiscriminator", "workflow.step",
                    "electronicVersions", "identifiers",
                    "contributors.person.uuid", "contributors.name",
                    "journalAssociation", "volume", "pages",
                    "abstract", "links", "managingOrganization.uuid", "previousUuids"
            )
    );

    private final MongoTemplate mongoTemplate;
    private final PublicationDuplicateDecisionRepository decisionRepository;
    private final PublicationDuplicateEngine duplicateEngine;
    private final EgretaApiService egretaApiService;

    private final Map<String, CachedProfiles> profilesCache = new ConcurrentHashMap<>();
    private final Map<String, CachedResult> resultCache = new ConcurrentHashMap<>();
    private final Map<String, DuplicateJobState> jobs = new ConcurrentHashMap<>();

    private final ExecutorService jobExecutor = Executors.newFixedThreadPool(2, runnable -> {
        Thread t = new Thread(runnable, "pub-duplicates-job");
        t.setDaemon(true);
        return t;
    });

    public PublicationDuplicatesController(
            MongoTemplate mongoTemplate,
            PublicationDuplicateDecisionRepository decisionRepository,
            PublicationDuplicateEngine duplicateEngine
    ) {
        this(mongoTemplate, decisionRepository, duplicateEngine, null);
    }

    @Autowired
    public PublicationDuplicatesController(
            MongoTemplate mongoTemplate,
            PublicationDuplicateDecisionRepository decisionRepository,
            PublicationDuplicateEngine duplicateEngine,
            @Autowired(required = false) EgretaApiService egretaApiService
    ) {
        this.mongoTemplate = mongoTemplate;
        this.decisionRepository = decisionRepository;
        this.duplicateEngine = duplicateEngine;
        this.egretaApiService = egretaApiService;
    }

    @GetMapping("/pairs")
    public Map<String, Object> findDuplicatePairs(
            @RequestParam(required = false) Integer desde,
            @RequestParam(required = false) Integer hasta,
            @RequestParam(defaultValue = "false") boolean allYears,
            @RequestParam(required = false) String deptUuid,
            @RequestParam(required = false) String workflowStep,
            @RequestParam(required = false) String typeUri,
            @RequestParam(defaultValue = "0.82") double threshold,
            @RequestParam(defaultValue = "2500") int maxPairs,
            @RequestParam(defaultValue = "false") boolean includeIgnored,
            @RequestParam(defaultValue = "false") boolean refresh,
            @RequestParam(defaultValue = "prod") String env
    ) {
        FilterParams params = normalizeParams(desde, hasta, allYears, deptUuid, workflowStep, typeUri, threshold, maxPairs, includeIgnored, env);
        return computeDuplicateReport(params, refresh, null);
    }

    @GetMapping("/job/start")
    public Map<String, Object> startDuplicateJob(
            @RequestParam(required = false) Integer desde,
            @RequestParam(required = false) Integer hasta,
            @RequestParam(defaultValue = "false") boolean allYears,
            @RequestParam(required = false) String deptUuid,
            @RequestParam(required = false) String workflowStep,
            @RequestParam(required = false) String typeUri,
            @RequestParam(defaultValue = "0.82") double threshold,
            @RequestParam(defaultValue = "2500") int maxPairs,
            @RequestParam(defaultValue = "false") boolean includeIgnored,
            @RequestParam(defaultValue = "false") boolean refresh,
            @RequestParam(defaultValue = "prod") String env
    ) {
        cleanupOldJobs();
        FilterParams params = normalizeParams(desde, hasta, allYears, deptUuid, workflowStep, typeUri, threshold, maxPairs, includeIgnored, env);

        String jobId = UUID.randomUUID().toString();
        DuplicateJobState state = new DuplicateJobState(System.currentTimeMillis());
        state.status = "running";
        state.progress = 2;
        state.message = "Iniciant detecció de publicacions duplicades...";
        jobs.put(jobId, state);

        CompletableFuture.runAsync(() -> {
            try {
                Map<String, Object> payload = computeDuplicateReport(params, refresh, p -> {
                    state.progress = p;
                    if (p < 20) {
                        state.message = "Llegint publicacions de Researchoutputs...";
                    } else if (p < 88) {
                        state.message = "Analitzant identificadors, títols i autors...";
                    } else {
                        state.message = "Agrupant clústeres i preparant resum...";
                    }
                });
                state.result = payload;
                state.progress = 100;
                state.message = "Completat";
                state.status = "done";
            } catch (Exception ex) {
                state.error = ex.getMessage() != null ? ex.getMessage() : "unknown-error";
                state.message = "Error en el càlcul de duplicats";
                state.status = "error";
            }
        }, jobExecutor);

        return Map.of(
                "jobId", jobId,
                "status", state.status,
                "progress", state.progress,
                "message", state.message
        );
    }

    @GetMapping("/job/status")
    public Map<String, Object> getDuplicateJobStatus(@RequestParam String jobId) {
        DuplicateJobState state = jobs.get(jobId);
        if (state == null) {
            return Map.of(
                    "jobId", jobId,
                    "status", "not-found",
                    "progress", 0,
                    "message", "Job no trobat"
            );
        }

        if ("done".equals(state.status) && state.result != null) {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("jobId", jobId);
            res.put("status", state.status);
            res.put("progress", state.progress);
            res.put("message", state.message);
            res.put("result", state.result);
            return res;
        }

        if ("error".equals(state.status)) {
            return Map.of(
                    "jobId", jobId,
                    "status", state.status,
                    "progress", state.progress,
                    "message", state.message,
                    "error", state.error != null ? state.error : "unknown-error"
            );
        }

        return Map.of(
                "jobId", jobId,
                "status", state.status,
                "progress", state.progress,
                "message", state.message
        );
    }

    @PostMapping("/decision")
    public ResponseEntity<Map<String, Object>> saveDecision(@RequestBody Map<String, Object> body) {
        String leftUuid = body != null && body.get("leftUuid") != null ? String.valueOf(body.get("leftUuid")).trim() : "";
        String rightUuid = body != null && body.get("rightUuid") != null ? String.valueOf(body.get("rightUuid")).trim() : "";
        if (leftUuid.isEmpty() || rightUuid.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "leftUuid i rightUuid són obligatoris"
            ));
        }

        String status = body.get("status") != null ? String.valueOf(body.get("status")).trim() : "PENDING";
        String masterUuid = body.get("masterUuid") != null ? String.valueOf(body.get("masterUuid")).trim() : "";
        String observations = body.get("observations") != null ? String.valueOf(body.get("observations")) : "";

        PublicationDuplicateDecision decision = new PublicationDuplicateDecision(
                leftUuid,
                rightUuid,
                status.isEmpty() ? "PENDING" : status,
                masterUuid.isEmpty() ? null : masterUuid,
                observations,
                new Date()
        );
        PublicationDuplicateDecision saved = decisionRepository.save(decision);
        resultCache.clear();

        return ResponseEntity.ok(Map.of(
                "success", true,
                "decision", saved
        ));
    }

    @DeleteMapping("/decision")
    public ResponseEntity<Map<String, Object>> deleteDecision(
            @RequestParam(required = false) String edgeId,
            @RequestParam(required = false) String leftUuid,
            @RequestParam(required = false) String rightUuid
    ) {
        String resolvedEdgeId = edgeId != null ? edgeId.trim() : "";
        if (resolvedEdgeId.isEmpty() && leftUuid != null && !leftUuid.isBlank() && rightUuid != null && !rightUuid.isBlank()) {
            resolvedEdgeId = PublicationDuplicateDecision.buildEdgeId(leftUuid, rightUuid);
        }
        if (resolvedEdgeId.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "Cal indicar edgeId o bé leftUuid i rightUuid"
            ));
        }

        decisionRepository.deleteById(resolvedEdgeId);
        resultCache.clear();

        return ResponseEntity.ok(Map.of(
                "success", true,
                "edgeId", resolvedEdgeId
        ));
    }

    @GetMapping("/compare")
    public ResponseEntity<Map<String, Object>> comparePublications(
            @RequestParam String leftUuid,
            @RequestParam String rightUuid,
            @RequestParam(defaultValue = "prod") String env
    ) {
        String normalizedEnv = normalizeEnv(env);
        String databaseName = resolveDatabaseName(normalizedEnv);
        MongoCollection<Document> researchoutputsCollection = getResearchoutputsCollection(normalizedEnv);
        Document leftDoc = researchoutputsCollection.find(Filters.eq("uuid", leftUuid.trim())).first();
        Document rightDoc = researchoutputsCollection.find(Filters.eq("uuid", rightUuid.trim())).first();
        if (leftDoc == null && rightDoc == null) {
            return ResponseEntity.status(404).body(Map.of(
                    "success", false,
                    "message", "No s'ha trobat cap de les dues publicacions a Researchoutputs (" + databaseName + ")"
            ));
        }

        PublicationDuplicateProfile leftProfile = leftDoc != null ? duplicateEngine.buildProfile(leftDoc) : null;
        PublicationDuplicateProfile rightProfile = rightDoc != null ? duplicateEngine.buildProfile(rightDoc) : null;
        String recommendedMasterUuid;
        if (leftProfile != null && rightProfile != null) {
            recommendedMasterUuid = duplicateEngine.chooseRecommendedMaster(leftProfile, rightProfile);
        } else if (leftDoc != null) {
            recommendedMasterUuid = leftUuid.trim();
        } else {
            recommendedMasterUuid = rightUuid.trim();
        }

        String edgeId = PublicationDuplicateDecision.buildEdgeId(leftUuid, rightUuid);
        PublicationDuplicateDecision decision = decisionRepository.findById(edgeId).orElse(null);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("edgeId", edgeId);
        response.put("left", leftDoc != null
                ? buildDetailedComparisonMap(leftDoc, leftProfile)
                : buildDeletedComparisonMap(leftUuid.trim(), rightUuid.trim()));
        response.put("right", rightDoc != null
                ? buildDetailedComparisonMap(rightDoc, rightProfile)
                : buildDeletedComparisonMap(rightUuid.trim(), leftUuid.trim()));
        response.put("recommendedMasterUuid", recommendedMasterUuid);
        response.put("decision", decision);
        response.put("env", normalizedEnv);
        response.put("database", databaseName);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/merge")
    public ResponseEntity<Map<String, Object>> mergePublications(@RequestBody Map<String, Object> payload) {
        String masterUuid = payload != null && payload.get("masterUuid") != null
                ? String.valueOf(payload.get("masterUuid")).trim()
                : "";
        List<String> sourceUuids = extractSourceUuids(payload, masterUuid);
        boolean useEgreta = payload == null || payload.get("egreta") == null || Boolean.TRUE.equals(payload.get("egreta"));
        String env = payload != null && payload.get("env") != null
                ? String.valueOf(payload.get("env")).trim()
                : "prod";
        String normalizedEnv = normalizeEnv(env);
        String databaseName = resolveDatabaseName(normalizedEnv);
        String userObservations = payload != null && payload.get("observations") != null
                ? String.valueOf(payload.get("observations")).trim()
                : "";

        if (masterUuid.isEmpty() || sourceUuids.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "merged", false,
                    "reason", "missing-master-or-sources",
                    "message", "Cal indicar masterUuid i almenys un sourceUuid diferent"
            ));
        }

        MongoCollection<Document> researchoutputsCollection = getResearchoutputsCollection(normalizedEnv);
        Document masterDoc = researchoutputsCollection.find(Filters.eq("uuid", masterUuid)).first();
        if (masterDoc == null) {
            return ResponseEntity.status(404).body(Map.of(
                    "merged", false,
                    "reason", "master-not-found",
                    "masterUuid", masterUuid,
                    "database", databaseName
            ));
        }

        List<Document> sourceDocs = researchoutputsCollection
                .find(Filters.in("uuid", sourceUuids))
                .into(new ArrayList<>());
        if (sourceDocs == null || sourceDocs.isEmpty()) {
            return ResponseEntity.status(404).body(Map.of(
                    "merged", false,
                    "reason", "sources-not-found",
                    "sourceUuids", sourceUuids,
                    "database", databaseName
            ));
        }

        Document mergedDoc = duplicateEngine.mergePublicationDocuments(masterDoc, sourceDocs);
        List<String> removedUuids = sourceDocs.stream()
                .map(d -> d.getString("uuid"))
                .filter(u -> u != null && !u.isBlank() && !u.equals(masterUuid))
                .distinct()
                .toList();

        if (useEgreta && egretaApiService != null) {
            String putErr = egretaApiService.syncResearchOutputToEgreta(masterUuid, mergedDoc, normalizedEnv);
            if (putErr != null) {
                return ResponseEntity.status(502).body(Map.of(
                        "merged", false,
                        "reason", "egreta-put-failed",
                        "message", putErr
                ));
            }
            for (String srcUuid : removedUuids) {
                String delErr = egretaApiService.deleteResearchOutputFromEgreta(srcUuid, normalizedEnv);
                if (delErr != null) {
                    return ResponseEntity.status(502).body(Map.of(
                            "merged", false,
                            "reason", "egreta-delete-failed",
                            "failedUuid", srcUuid,
                            "message", delErr
                    ));
                }
            }
        }

        Bson masterFilter = masterDoc.get("_id") != null
                ? Filters.eq("_id", masterDoc.get("_id"))
                : Filters.eq("uuid", masterUuid);
        researchoutputsCollection.replaceOne(masterFilter, mergedDoc, new ReplaceOptions().upsert(true));
        if (!removedUuids.isEmpty()) {
            researchoutputsCollection.deleteMany(Filters.in("uuid", removedUuids));
        }

        for (String srcUuid : removedUuids) {
            String note = "Fusionat: conservat " + masterUuid + ", eliminat " + srcUuid + " (desat a previousUuids)";
            if (!userObservations.isEmpty()) {
                note += " | " + userObservations;
            }
            PublicationDuplicateDecision decision = new PublicationDuplicateDecision(
                    masterUuid,
                    srcUuid,
                    "RESOLVED",
                    masterUuid,
                    note,
                    new Date()
            );
            decisionRepository.save(decision);
        }

        profilesCache.clear();
        resultCache.clear();

        List<String> prevUuids = safeStringList(mergedDoc.get("previousUuids"));
        return ResponseEntity.ok(Map.of(
                "merged", true,
                "masterUuid", masterUuid,
                "removedUuids", removedUuids,
                "previousUuids", prevUuids,
                "egreta", useEgreta,
                "env", normalizedEnv,
                "database", databaseName
        ));
    }

    private List<String> extractSourceUuids(Map<String, Object> payload, String masterUuid) {
        if (payload == null) return List.of();
        Set<String> out = new LinkedHashSet<>();
        Object listObj = payload.get("sourceUuids");
        if (listObj instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null) {
                    String s = String.valueOf(item).trim();
                    if (!s.isEmpty() && !s.equals(masterUuid)) out.add(s);
                }
            }
        }
        Object singleObj = payload.get("sourceUuid");
        if (singleObj != null) {
            String s = String.valueOf(singleObj).trim();
            if (!s.isEmpty() && !s.equals(masterUuid)) out.add(s);
        }
        return new ArrayList<>(out);
    }

    private List<String> safeStringList(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof String s && !s.isBlank()) out.add(s);
        }
        return out;
    }

    // ─── Internal Computation & Caching ──────────────────────────────────────

    private Map<String, Object> computeDuplicateReport(FilterParams params, boolean refresh, IntConsumer progressCallback) {
        String resultKey = params.resultCacheKey();
        long now = System.currentTimeMillis();
        if (!refresh) {
            CachedResult cached = resultCache.get(resultKey);
            if (cached != null && (now - cached.timestamp()) <= CACHE_TTL_MS) {
                if (progressCallback != null) progressCallback.accept(98);
                return cached.payload();
            }
        }

        if (progressCallback != null) progressCallback.accept(5);
        List<PublicationDuplicateProfile> profiles = loadProfiles(params, refresh);

        if (progressCallback != null) progressCallback.accept(20);
        Map<String, PublicationDuplicateDecision> decisionsMap = loadDecisionsMap();

        IntConsumer engineProgress = progressCallback == null ? null : p -> {
            int mapped = 22 + (int) Math.round(p * 0.76);
            progressCallback.accept(Math.min(98, mapped));
        };

        Map<String, Object> result = duplicateEngine.findDuplicates(
                profiles,
                params.threshold(),
                params.maxPairs(),
                decisionsMap,
                params.includeIgnored(),
                engineProgress
        );

        Map<String, Object> enriched = new LinkedHashMap<>(result);
        enriched.put("filters", Map.of(
                "desde", params.desde() != null ? params.desde() : "",
                "hasta", params.hasta() != null ? params.hasta() : "",
                "allYears", params.allYears(),
                "deptUuid", params.deptUuid(),
                "workflowStep", params.workflowStep(),
                "typeUri", params.typeUri(),
                "env", params.env()
        ));
        enriched.put("database", resolveDatabaseName(params.env()));

        resultCache.put(resultKey, new CachedResult(enriched, System.currentTimeMillis()));
        pruneExpiredCaches();
        return enriched;
    }

    private List<PublicationDuplicateProfile> loadProfiles(FilterParams params, boolean refresh) {
        String profileKey = params.profileCacheKey();
        long now = System.currentTimeMillis();
        if (!refresh) {
            CachedProfiles cached = profilesCache.get(profileKey);
            if (cached != null && (now - cached.timestamp()) <= CACHE_TTL_MS) {
                return cached.profiles();
            }
        }

        MongoCollection<Document> coll = getResearchoutputsCollection(params.env());
        Bson filter = buildMongoFilter(params);
        FindIterable<Document> iterable = filter == null ? coll.find() : coll.find(filter);

        List<PublicationDuplicateProfile> profiles = new ArrayList<>();
        try (MongoCursor<Document> cursor = iterable.projection(RESEARCHOUTPUTS_PROJECTION).batchSize(BATCH_SIZE).iterator()) {
            while (cursor.hasNext()) {
                Document doc = cursor.next();
                PublicationDuplicateProfile profile = duplicateEngine.buildProfile(doc);
                if (profile != null) {
                    profiles.add(profile);
                }
            }
        }

        profilesCache.put(profileKey, new CachedProfiles(profiles, System.currentTimeMillis()));
        return profiles;
    }

    private Bson buildMongoFilter(FilterParams params) {
        List<Bson> conditions = new ArrayList<>();

        if (!params.allYears() && (params.desde() != null || params.hasta() != null)) {
            Bson subYearCond = buildRangeCondition("submissionYear", params.desde(), params.hasta());
            Bson pubYearCond = buildRangeCondition("publicationDate.year", params.desde(), params.hasta());
            conditions.add(Filters.or(subYearCond, pubYearCond));
        }

        if (!params.deptUuid().isEmpty()) {
            conditions.add(Filters.or(
                    Filters.eq("managingOrganization.uuid", params.deptUuid()),
                    Filters.eq("organisationalUnits.uuid", params.deptUuid())
            ));
        }

        if (!params.workflowStep().isEmpty()) {
            conditions.add(Filters.eq("workflow.step", params.workflowStep()));
        }

        if (!params.typeUri().isEmpty()) {
            conditions.add(Filters.or(
                    Filters.eq("type.uri", params.typeUri()),
                    Filters.eq("typeDiscriminator", params.typeUri())
            ));
        }

        if (conditions.isEmpty()) {
            return null;
        }
        return conditions.size() == 1 ? conditions.get(0) : Filters.and(conditions);
    }

    private Bson buildRangeCondition(String field, Integer desde, Integer hasta) {
        if (desde != null && hasta != null) {
            return Filters.and(Filters.gte(field, desde), Filters.lte(field, hasta));
        } else if (desde != null) {
            return Filters.gte(field, desde);
        } else {
            return Filters.lte(field, hasta);
        }
    }

    private Map<String, PublicationDuplicateDecision> loadDecisionsMap() {
        List<PublicationDuplicateDecision> list = decisionRepository.findAll();
        if (list == null || list.isEmpty()) {
            return Map.of();
        }
        Map<String, PublicationDuplicateDecision> map = new HashMap<>();
        for (PublicationDuplicateDecision d : list) {
            if (d != null && d.getId() != null) {
                map.put(d.getId(), d);
            }
        }
        return map;
    }

    private Map<String, Object> buildDeletedComparisonMap(String deletedUuid, String absorbedIntoMasterUuid) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uuid", deletedUuid);
        m.put("pureId", null);
        m.put("title", "(Publicació eliminada / absorbida per fusió)");
        m.put("subTitle", "");
        m.put("combinedTitle", "(Publicació eliminada / absorbida per fusió)");
        m.put("year", null);
        m.put("typeLabel", "Eliminada per fusió");
        m.put("typeUri", "");
        m.put("typeDiscriminator", "");
        m.put("workflowStep", "ELIMINADA (FUSIONADA)");
        m.put("completenessScore", 0);
        m.put("dois", List.of());
        m.put("strongExternalIds", List.of());
        m.put("journalTitle", "");
        m.put("issn", "");
        m.put("volume", "");
        m.put("pages", "");
        m.put("managingOrgUuid", "");
        m.put("previousUuids", List.of());
        m.put("abstracts", Map.of());
        m.put("contributors", List.of());
        m.put("identifiers", List.of());
        m.put("electronicVersions", List.of());
        m.put("links", List.of());
        m.put("deletedByMerge", true);
        m.put("absorbedIntoMasterUuid", absorbedIntoMasterUuid != null ? absorbedIntoMasterUuid : "");
        return m;
    }

    private Map<String, Object> buildDetailedComparisonMap(Document doc, PublicationDuplicateProfile profile) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uuid", profile != null ? profile.uuid() : doc.getString("uuid"));
        m.put("pureId", profile != null ? profile.pureId() : doc.get("pureId"));
        m.put("title", profile != null ? profile.title() : "");
        m.put("subTitle", profile != null ? profile.subTitle() : "");
        m.put("combinedTitle", profile != null ? profile.combinedTitle() : "");
        m.put("year", profile != null ? profile.year() : null);
        m.put("typeLabel", profile != null ? profile.typeLabel() : "");
        m.put("typeUri", profile != null ? profile.typeUri() : "");
        m.put("typeDiscriminator", profile != null ? profile.typeDiscriminator() : "");
        m.put("workflowStep", profile != null ? profile.workflowStep() : "");
        m.put("completenessScore", profile != null ? profile.completenessScore() : 0);
        m.put("dois", profile != null ? new ArrayList<>(profile.normalizedDois()) : List.of());
        m.put("strongExternalIds", profile != null ? new ArrayList<>(profile.strongExternalIds()) : List.of());
        m.put("journalTitle", profile != null ? profile.journalTitle() : "");
        m.put("issn", profile != null ? profile.issn() : "");
        m.put("volume", profile != null ? profile.volume() : "");
        m.put("pages", profile != null ? profile.pages() : "");
        m.put("managingOrgUuid", profile != null ? profile.managingOrgUuid() : "");
        m.put("previousUuids", safeStringList(doc.get("previousUuids")));

        Map<String, String> abstractsMap = new LinkedHashMap<>();
        Object ab = doc.get("abstract");
        if (ab instanceof Document abDoc) {
            for (Map.Entry<String, Object> entry : abDoc.entrySet()) {
                if (entry.getValue() instanceof String s && !s.isBlank()) {
                    abstractsMap.put(entry.getKey(), s.trim());
                }
            }
        } else if (ab instanceof String s && !s.isBlank()) {
            abstractsMap.put("value", s.trim());
        }
        m.put("abstracts", abstractsMap);

        List<Map<String, Object>> contributors = new ArrayList<>();
        for (Document c : PublicacionDocumentUtils.getListDocument(doc, "contributors")) {
            String personUuid = PublicacionDocumentUtils.nestedString(c, "person", "uuid");
            String firstName = PublicacionDocumentUtils.nestedString(c, "name", "firstName");
            String lastName = PublicacionDocumentUtils.nestedString(c, "name", "lastName");
            String fullName = ((lastName != null ? lastName : "") + (firstName != null && !firstName.isBlank() ? ", " + firstName : "")).trim();
            if (fullName.startsWith(",")) fullName = fullName.substring(1).trim();
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("fullName", fullName.isEmpty() ? "(Sense nom)" : fullName);
            cm.put("personUuid", personUuid != null ? personUuid : "");
            cm.put("isUab", personUuid != null && !personUuid.isBlank());
            contributors.add(cm);
        }
        m.put("contributors", contributors);

        List<Map<String, String>> identifiers = new ArrayList<>();
        for (Document id : PublicacionDocumentUtils.getListDocument(doc, "identifiers")) {
            String val = id.getString("value");
            if (val == null || val.isBlank()) val = id.getString("id");
            if (val == null || val.isBlank()) continue;
            String source = id.getString("idSource");
            if (source == null || source.isBlank()) source = id.getString("typeDiscriminator");
            identifiers.add(Map.of(
                    "source", source != null ? source : "id",
                    "value", val.trim()
            ));
        }
        m.put("identifiers", identifiers);

        List<Map<String, String>> electronicVersions = new ArrayList<>();
        for (Document ev : PublicacionDocumentUtils.getListDocument(doc, "electronicVersions")) {
            Map<String, String> evMap = new LinkedHashMap<>();
            evMap.put("doi", ev.getString("doi") != null ? ev.getString("doi") : "");
            evMap.put("link", ev.getString("link") != null ? ev.getString("link") : "");
            String fileUrl = PublicacionDocumentUtils.nestedString(ev, "file", "url");
            if (fileUrl == null) fileUrl = PublicacionDocumentUtils.nestedString(ev, "file", "fileURL");
            evMap.put("fileUrl", fileUrl != null ? fileUrl : "");
            String accessUri = PublicacionDocumentUtils.nestedString(ev, "accessType", "uri");
            evMap.put("accessType", accessUri != null ? accessUri : "");
            electronicVersions.add(evMap);
        }
        m.put("electronicVersions", electronicVersions);

        List<Map<String, String>> links = new ArrayList<>();
        for (Document lk : PublicacionDocumentUtils.getListDocument(doc, "links")) {
            String url = lk.getString("url");
            if (url != null && !url.isBlank()) {
                String desc = PublicacionDocumentUtils.nestedString(lk, "description", "value");
                links.add(Map.of(
                        "url", url.trim(),
                        "description", desc != null ? desc : ""
                ));
            }
        }
        m.put("links", links);

        return m;
    }

    String resolveDatabaseName(String env) {
        return "test".equalsIgnoreCase(env != null ? env.trim() : "") ? "kraken_test" : "kraken";
    }

    private String normalizeEnv(String env) {
        return "test".equalsIgnoreCase(env != null ? env.trim() : "") ? "test" : "prod";
    }

    private MongoCollection<Document> getResearchoutputsCollection(String env) {
        String dbName = resolveDatabaseName(env);
        if (mongoTemplate.getMongoDatabaseFactory() != null) {
            return mongoTemplate.getMongoDatabaseFactory()
                    .getMongoDatabase(dbName)
                    .getCollection("Researchoutputs");
        }
        return mongoTemplate.getCollection("Researchoutputs");
    }

    private FilterParams normalizeParams(
            Integer desde,
            Integer hasta,
            boolean allYears,
            String deptUuid,
            String workflowStep,
            String typeUri,
            double threshold,
            int maxPairs,
            boolean includeIgnored,
            String env
    ) {
        Integer effDesde = desde;
        Integer effHasta = hasta;
        if (!allYears && effDesde == null && effHasta == null) {
            int currentYear = LocalDate.now().getYear();
            effDesde = currentYear - 4;
            effHasta = currentYear;
        }
        double clampedThreshold = Math.max(0.0, Math.min(1.0, threshold));
        int clampedMaxPairs = Math.max(1, Math.min(20000, maxPairs));
        return new FilterParams(
                effDesde,
                effHasta,
                allYears,
                deptUuid == null ? "" : deptUuid.trim(),
                workflowStep == null ? "" : workflowStep.trim(),
                typeUri == null ? "" : typeUri.trim(),
                clampedThreshold,
                clampedMaxPairs,
                includeIgnored,
                normalizeEnv(env)
        );
    }

    private void pruneExpiredCaches() {
        long now = System.currentTimeMillis();
        if (profilesCache.size() > 25) {
            profilesCache.entrySet().removeIf(e -> (now - e.getValue().timestamp()) > CACHE_TTL_MS);
        }
        if (resultCache.size() > 50) {
            resultCache.entrySet().removeIf(e -> (now - e.getValue().timestamp()) > CACHE_TTL_MS);
        }
    }

    private void cleanupOldJobs() {
        long now = System.currentTimeMillis();
        jobs.entrySet().removeIf(e -> (now - e.getValue().createdAt) > JOB_TTL_MS);
    }

    private record FilterParams(
            Integer desde,
            Integer hasta,
            boolean allYears,
            String deptUuid,
            String workflowStep,
            String typeUri,
            double threshold,
            int maxPairs,
            boolean includeIgnored,
            String env
    ) {
        String profileCacheKey() {
            return String.format(Locale.ROOT, "%s|%s|%s|%s|%s|%s|%s",
                    env, desde, hasta, allYears, deptUuid, workflowStep, typeUri);
        }

        String resultCacheKey() {
            return String.format(Locale.ROOT, "%s|%.4f|%d|%s",
                    profileCacheKey(), threshold, maxPairs, includeIgnored);
        }
    }

    private record CachedProfiles(List<PublicationDuplicateProfile> profiles, long timestamp) {}

    private record CachedResult(Map<String, Object> payload, long timestamp) {}

    private static final class DuplicateJobState {
        final long createdAt;
        volatile String status = "running";
        volatile int progress = 0;
        volatile String message = "";
        volatile String error = null;
        volatile Map<String, Object> result = null;

        DuplicateJobState(long createdAt) {
            this.createdAt = createdAt;
        }
    }
}
