package com.example.demo.egreta;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/egreta")
@Hidden
public class EgretaSyncController {

    private static final long STATS_CACHE_TTL_MS = 5 * 60 * 1000L;

    private final Map<String, Long> cachedPureCounts = new ConcurrentHashMap<>();
    private volatile long statsLastRefreshedAt = 0L;

    @Autowired
    private List<AbstractEgretaSyncService> syncServices;

    @Autowired
    private ActivitiesSyncService activitiesSyncService;

    @Autowired
    private AwardsSyncService awardsSyncService;

    @Autowired
    private OrganizationsSyncService organizationsSyncService;

    @Autowired
    private ApplicationsSyncService applicationsSyncService;

    @Autowired
    private SyncProgressRegistry syncProgressRegistry;

    @Autowired private AuthorcollaborationsSyncService authorcollaborationsSyncService;
    @Autowired private ClassificationschemesSyncService classificationschemesSyncService;
    @Autowired private ConceptsSyncService conceptsSyncService;
    @Autowired private CoursesSyncService coursesSyncService;
    @Autowired private DatasetsSyncService datasetsSyncService;
    @Autowired private EquipmentsSyncService equipmentsSyncService;
    @Autowired private EventsSyncService eventsSyncService;
    @Autowired private ExternalorganizationsSyncService externalorganizationsSyncService;
    @Autowired private ExternalpersonsSyncService externalpersonsSyncService;
    @Autowired private FingerprintsSyncService fingerprintsSyncService;
    @Autowired private FundingoppportunitiesSyncService fundingoppportunitiesSyncService;
    @Autowired private JournalsSyncService journalsSyncService;
    @Autowired private PersonsSyncService personsSyncService;
    @Autowired private PressmediaSyncService pressmediaSyncService;
    @Autowired private PrizesSyncService prizesSyncService;
    @Autowired private ProjectsSyncService projectsSyncService;
    @Autowired private PublishersSyncService publishersSyncService;
    @Autowired private ResearchoutputsSyncService researchoutputsSyncService;
    @Autowired private StudentthesesSyncService studentthesesSyncService;
    @Autowired private UsersSyncService usersSyncService;
    @Autowired private EthicalReviewsSyncService ethicalReviewsSyncService;
    @Autowired private ImpactsSyncService impactsSyncService;
    @Autowired private MilestonesSyncService milestonesSyncService;
    @Autowired private PersonExpertisesSyncService personExpertisesSyncService;
    @Autowired private ThesauriSyncService thesauriSyncService;

    private ResponseEntity<String> triggerSync(AbstractEgretaSyncService service, String label) {
        if (service.isSyncInProgress()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("La sincronització de '" + label + "' ja està en curs.");
        }
        service.sync();
        return ResponseEntity.ok("Sincronització de '" + label + "' iniciada.");
    }

    @PostMapping("/sync/activities")
    public ResponseEntity<String> syncActivities() {
        return triggerSync(activitiesSyncService, "activities");
    }

    @PostMapping("/sync/awards")
    public ResponseEntity<String> syncAwards() {
        return triggerSync(awardsSyncService, "awards");
    }

    @PostMapping("/sync/organizations")
    public ResponseEntity<String> syncOrganizations() {
        return triggerSync(organizationsSyncService, "organizations");
    }

    @PostMapping("/sync/applications")
    public ResponseEntity<String> syncApplications() {
        return triggerSync(applicationsSyncService, "applications");
    }

    @GetMapping("/sync/progress/{collection}")
    public ResponseEntity<SyncProgressRegistry.SyncProgress> getProgress(@PathVariable String collection) {
        return ResponseEntity.ok(syncProgressRegistry.getProgress(collection));
    }

    @GetMapping("/sync/stats")
    public ResponseEntity<Map<String, Map<String, Long>>> getSyncStats(
            @RequestParam(defaultValue = "false") boolean refresh) {
        long now = System.currentTimeMillis();
        boolean cacheStale = refresh || cachedPureCounts.isEmpty() || (now - statsLastRefreshedAt) >= STATS_CACHE_TTL_MS;

        if (cacheStale) {
            synchronized (cachedPureCounts) {
                long innerNow = System.currentTimeMillis();
                if (refresh || cachedPureCounts.isEmpty() || (innerNow - statsLastRefreshedAt) >= STATS_CACHE_TTL_MS) {
                    for (AbstractEgretaSyncService service : syncServices) {
                        cachedPureCounts.put(service.collectionName(), service.getSourceCollectionCount());
                    }
                    statsLastRefreshedAt = System.currentTimeMillis();
                }
            }
        }

        Map<String, Map<String, Long>> stats = new LinkedHashMap<>();
        for (AbstractEgretaSyncService service : syncServices) {
            Map<String, Long> counts = new LinkedHashMap<>();
            counts.put("mongo", service.getMongoCount());
            counts.put("collection", cachedPureCounts.getOrDefault(service.collectionName(), 0L));
            stats.put(service.collectionName(), counts);
        }

        return ResponseEntity.ok(stats);
    }

    @PostMapping("/sync/authorcollaborations")
    public ResponseEntity<String> syncAuthorcollaborations() {
        return triggerSync(authorcollaborationsSyncService, "authorcollaborations");
    }

    @PostMapping({"/sync/classificationschemes", "/sync/classification-schemes"})
    public ResponseEntity<String> syncClassificationschemes() {
        return triggerSync(classificationschemesSyncService, "classificationschemes");
    }

    @PostMapping("/sync/concepts")
    public ResponseEntity<String> syncConcepts() {
        return triggerSync(conceptsSyncService, "concepts");
    }

    @PostMapping("/sync/courses")
    public ResponseEntity<String> syncCourses() {
        return triggerSync(coursesSyncService, "courses");
    }

    @PostMapping("/sync/datasets")
    public ResponseEntity<String> syncDatasets() {
        return triggerSync(datasetsSyncService, "datasets");
    }

    @PostMapping("/sync/equipments")
    public ResponseEntity<String> syncEquipments() {
        return triggerSync(equipmentsSyncService, "equipments");
    }

    @PostMapping("/sync/events")
    public ResponseEntity<String> syncEvents() {
        return triggerSync(eventsSyncService, "events");
    }

    @PostMapping("/sync/externalorganizations")
    public ResponseEntity<String> syncExternalorganizations() {
        return triggerSync(externalorganizationsSyncService, "externalorganizations");
    }

    @PostMapping("/sync/externalpersons")
    public ResponseEntity<String> syncExternalpersons() {
        return triggerSync(externalpersonsSyncService, "externalpersons");
    }

    @PostMapping("/sync/fingerprints")
    public ResponseEntity<String> syncFingerprints() {
        return triggerSync(fingerprintsSyncService, "fingerprints");
    }

    @PostMapping("/sync/fundingoppportunities")
    public ResponseEntity<String> syncFundingoppportunities() {
        return triggerSync(fundingoppportunitiesSyncService, "fundingoppportunities");
    }

    @PostMapping("/sync/journals")
    public ResponseEntity<String> syncJournals() {
        return triggerSync(journalsSyncService, "journals");
    }

    @PostMapping("/sync/persons")
    public ResponseEntity<String> syncPersons() {
        return triggerSync(personsSyncService, "persons");
    }

    @PostMapping("/sync/pressmedia")
    public ResponseEntity<String> syncPressmedia() {
        return triggerSync(pressmediaSyncService, "pressmedia");
    }

    @PostMapping("/sync/prizes")
    public ResponseEntity<String> syncPrizes() {
        return triggerSync(prizesSyncService, "prizes");
    }

    @PostMapping("/sync/projects")
    public ResponseEntity<String> syncProjects() {
        return triggerSync(projectsSyncService, "projects");
    }

    @PostMapping("/sync/publishers")
    public ResponseEntity<String> syncPublishers() {
        return triggerSync(publishersSyncService, "publishers");
    }

    @PostMapping("/sync/researchoutputs")
    public ResponseEntity<String> syncResearchoutputs() {
        return triggerSync(researchoutputsSyncService, "researchoutputs");
    }

    @PostMapping("/sync/researchoutputs/{uuid}")
    public ResponseEntity<Map<String, Object>> syncResearchoutputOne(@PathVariable String uuid) {
        Map<String, Object> updated = researchoutputsSyncService.syncOne(uuid);
        return ResponseEntity.ok(updated);
    }

    @PostMapping("/sync/{collection}/{uuid}")
    public ResponseEntity<Map<String, Object>> syncOneGeneric(
            @PathVariable String collection,
            @PathVariable String uuid) {
        for (AbstractEgretaSyncService service : syncServices) {
            if (service.collectionName().equalsIgnoreCase(collection) || service.getEndpoint().equalsIgnoreCase(collection)) {
                Map<String, Object> updated = service.syncOne(uuid);
                return ResponseEntity.ok(updated);
            }
        }
        return ResponseEntity.notFound().build();
    }

    @PostMapping("/sync/studenttheses")
    public ResponseEntity<String> syncStudenttheses() {
        return triggerSync(studentthesesSyncService, "studenttheses");
    }

    @PostMapping("/sync/users")
    public ResponseEntity<String> syncUsers() {
        return triggerSync(usersSyncService, "users");
    }

    @PostMapping({"/sync/ethicalreviews", "/sync/ethical-reviews"})
    public ResponseEntity<String> syncEthicalReviews() {
        return triggerSync(ethicalReviewsSyncService, "ethical-reviews");
    }

    @PostMapping("/sync/impacts")
    public ResponseEntity<String> syncImpacts() {
        return triggerSync(impactsSyncService, "impacts");
    }

    @PostMapping("/sync/milestones")
    public ResponseEntity<String> syncMilestones() {
        return triggerSync(milestonesSyncService, "milestones");
    }

    @PostMapping({"/sync/personexpertises", "/sync/person-expertises"})
    public ResponseEntity<String> syncPersonExpertises() {
        return triggerSync(personExpertisesSyncService, "person-expertises");
    }

    @PostMapping("/sync/thesauri")
    public ResponseEntity<String> syncThesauri() {
        return triggerSync(thesauriSyncService, "thesauri");
    }

    @PostMapping("/sync/{collection}")
    public ResponseEntity<String> syncCollectionGeneric(@PathVariable String collection) {
        String cleanParam = collection.replace("-", "").toLowerCase();
        for (AbstractEgretaSyncService service : syncServices) {
            String colClean = service.collectionName().replace("-", "").toLowerCase();
            String epClean = service.getEndpoint().replace("-", "").toLowerCase();
            if (colClean.equals(cleanParam) || epClean.equals(cleanParam)) {
                return triggerSync(service, service.collectionName());
            }
        }
        return ResponseEntity.notFound().build();
    }
}
