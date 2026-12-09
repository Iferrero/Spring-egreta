package com.example.demo.cvn.export;

import com.example.demo.cvn.mapper.EgretaCvnConfigLoader;
import com.example.demo.cvn.model.CvnAnalyzedItem;
import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.CvnProfile;
import com.example.demo.cvn.model.PureEntityType;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds a Pure/Egreta REST API-compatible JSON import bundle grouped by entity type,
 * using classification URIs from Egreta's official CvnMappingConfiguration XML.
 */
@Component
public class CvnPurePayloadExporter {

    private final EgretaCvnConfigLoader configLoader;

    public CvnPurePayloadExporter() {
        this.configLoader = EgretaCvnConfigLoader.loadDefault();
    }

    public Map<String, Object> buildPureImportBundle(CvnProfile profile, List<CvnAnalyzedItem> items) {
        String personUuid = profile != null ? profile.egretaPersonUuid() : null;
        List<Map<String, Object>> researchOutputs = new ArrayList<>();
        List<Map<String, Object>> activities = new ArrayList<>();
        List<Map<String, Object>> prizes = new ArrayList<>();
        List<Map<String, Object>> awards = new ArrayList<>();
        List<Map<String, Object>> projects = new ArrayList<>();
        List<Map<String, Object>> studentTheses = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();

        if (items != null) {
            for (CvnAnalyzedItem entry : items) {
                if (entry == null || entry.item() == null) {
                    continue;
                }
                CvnItem item = entry.item();
                if (!entry.loadable() || entry.pureType() == PureEntityType.PROFILE_ONLY) {
                    Map<String, Object> skip = new LinkedHashMap<>();
                    skip.put("itemId", item.itemId());
                    skip.put("cvnSectionCode", item.cvnSectionCode());
                    skip.put("title", item.title());
                    skip.put("reason", entry.mappingReason());
                    skipped.add(skip);
                    continue;
                }
                switch (entry.pureType()) {
                    case RESEARCH_OUTPUT -> researchOutputs.add(toResearchOutput(entry, personUuid));
                    case ACTIVITY -> activities.add(toActivity(entry, personUuid));
                    case PRIZE -> prizes.add(toPrize(entry, personUuid));
                    case AWARD -> awards.add(toAward(entry, personUuid));
                    case PROJECT -> projects.add(toProject(entry, personUuid));
                    case STUDENT_THESIS -> studentTheses.add(toStudentThesis(entry, personUuid));
                    case PROFILE_ONLY -> { }
                }
            }
        }

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("personUuid", personUuid);
        meta.put("fullName", profile != null ? profile.fullName() : null);
        meta.put("orcid", profile != null ? profile.orcid() : null);
        meta.put("generatedAt", Instant.now().toString());
        meta.put("counts", Map.of(
                "researchOutputs", researchOutputs.size(),
                "activities", activities.size(),
                "prizes", prizes.size(),
                "awards", awards.size(),
                "projects", projects.size(),
                "studentTheses", studentTheses.size(),
                "skipped", skipped.size()
        ));

        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("metadata", meta);
        bundle.put("researchOutputs", researchOutputs);
        bundle.put("activities", activities);
        bundle.put("prizes", prizes);
        bundle.put("awards", awards);
        bundle.put("projects", projects);
        bundle.put("studentTheses", studentTheses);
        bundle.put("skipped", skipped);
        return bundle;
    }

    private Map<String, Object> toResearchOutput(CvnAnalyzedItem entry, String personUuid) {
        CvnItem item = entry.item();
        String typeUri = resolveFromTable("CVN_PUBLICATION_A", item,
                "/dk/atira/pure/researchoutput/researchoutputtypes/contributiontojournal/article");
        String discriminator = discriminatorForResearchOutput(typeUri, entry.suggestedSubtype());

        Map<String, Object> ro = new LinkedHashMap<>();
        ro.put("typeDiscriminator", discriminator);
        ro.put("type", Map.of("uri", typeUri));
        String catUri = item.cvnSectionCode() != null && item.cvnSectionCode().startsWith("030.070")
                ? "/dk/atira/pure/researchoutput/category/teaching"
                : "/dk/atira/pure/researchoutput/category/research";
        ro.put("category", Map.of("uri", catUri));
        ro.put("title", Map.of("value", nullToEmpty(item.title())));

        if (item.year() != null) {
            ro.put("publicationStatuses", List.of(Map.of(
                    "current", true,
                    "publicationStatus", Map.of("uri", "/dk/atira/pure/researchoutput/status/published"),
                    "publicationDate", Map.of("year", item.year())
            )));
        }
        if (personUuid != null && !personUuid.isBlank()) {
            ro.put("contributors", List.of(Map.of(
                    "typeDiscriminator", "InternalContributorAssociation",
                    "person", Map.of("uuid", personUuid),
                    "role", Map.of("uri", "/dk/atira/pure/researchoutput/roles/contributiontojournal/author")
            )));
        }
        if (item.identifiers() != null && item.identifiers().containsKey("doi")) {
            ro.put("electronicVersions", List.of(Map.of(
                    "typeDiscriminator", "DoiElectronicVersion",
                    "doi", item.identifiers().get("doi")
            )));
        }
        ro.put("_cvnSourceId", item.itemId());
        return ro;
    }

    private Map<String, Object> toActivity(CvnAnalyzedItem entry, String personUuid) {
        CvnItem item = entry.item();
        String sub = entry.suggestedSubtype() == null ? "" : entry.suggestedSubtype();
        String discriminator = switch (sub) {
            case "conference", "seminar", "dissemination", "teaching_conference" -> "Talk";
            case "visitother" -> "VisitOther";
            case "membership_committee", "membership_society", "cooperation_network" -> "Membership";
            case "attendance_organising", "forum_committee" -> "Attendance";
            case "editorial_council", "evaluation_peer_review" -> "EditorialWork";
            case "thesis_supervision", "tutoring" -> "Examination";
            default -> "OtherActivity";
        };
        String typeUri = switch (sub) {
            case "conference", "seminar" -> "/dk/atira/pure/activity/activitytypes/talk/presented_talk";
            case "visitother" -> "/dk/atira/pure/activity/activitytypes/visitother/visitother";
            case "membership_society" -> "/dk/atira/pure/activity/activitytypes/membership/membership_scientific_society_or_professional_association";
            case "membership_committee" -> "/dk/atira/pure/activity/activitytypes/membership/committee";
            case "attendance_organising" -> "/dk/atira/pure/activity/activitytypes/attendance/organising";
            case "editorial_council" -> "/dk/atira/pure/activity/activitytypes/editorialwork/editorial_work";
            case "evaluation_peer_review" -> "/dk/atira/pure/activity/activitytypes/editorialwork/publication_peer_review";
            case "thesis_supervision" -> "/dk/atira/pure/activity/activitytypes/examination/supervisor_doctoral_thesis";
            default -> "/dk/atira/pure/activity/activitytypes/otheractivity/other_personal_activities";
        };

        Map<String, Object> act = new LinkedHashMap<>();
        act.put("typeDiscriminator", discriminator);
        act.put("type", Map.of("uri", typeUri));
        act.put("category", Map.of("uri", "/dk/atira/pure/activity/category/research"));
        act.put("title", Map.of("es_ES", nullToEmpty(item.title())));
        if (item.year() != null) {
            act.put("period", Map.of("startDate", Map.of("year", item.year())));
        }
        if (personUuid != null && !personUuid.isBlank()) {
            act.put("persons", List.of(Map.of(
                    "person", Map.of("uuid", personUuid)
            )));
        }
        act.put("_cvnSourceId", item.itemId());
        return act;
    }

    private Map<String, Object> toPrize(CvnAnalyzedItem entry, String personUuid) {
        CvnItem item = entry.item();
        String typeUri = resolveFromTable("CVN_PRIZE_A", item, "/dk/atira/pure/prize/prizetypes/prize/prize");

        Map<String, Object> prize = new LinkedHashMap<>();
        prize.put("type", Map.of("uri", typeUri));
        prize.put("title", Map.of("es_ES", nullToEmpty(item.title())));
        if (item.year() != null) {
            prize.put("awardDate", Map.of("year", item.year()));
        }
        if (personUuid != null && !personUuid.isBlank()) {
            prize.put("receiversOfPrize", List.of(Map.of("person", Map.of("uuid", personUuid))));
        }
        prize.put("_cvnSourceId", item.itemId());
        return prize;
    }

    private Map<String, Object> toAward(CvnAnalyzedItem entry, String personUuid) {
        CvnItem item = entry.item();
        Map<String, Object> award = new LinkedHashMap<>();
        award.put("type", Map.of("uri", "/dk/atira/pure/award/awardtypes/award/other_grants/award"));
        award.put("title", Map.of("es_ES", nullToEmpty(item.title())));
        if (item.year() != null) {
            award.put("actualPeriod", Map.of("startDate", Map.of("year", item.year())));
        }
        if (personUuid != null && !personUuid.isBlank()) {
            award.put("awardHolders", List.of(Map.of("person", Map.of("uuid", personUuid))));
        }
        if (item.identifiers() != null && item.identifiers().containsKey("projectCode")) {
            award.put("identifiers", List.of(Map.of(
                    "typeDiscriminator", "ClassifiedId",
                    "id", item.identifiers().get("projectCode")
            )));
        }
        award.put("_cvnSourceId", item.itemId());
        return award;
    }

    private Map<String, Object> toProject(CvnAnalyzedItem entry, String personUuid) {
        CvnItem item = entry.item();
        Map<String, Object> proj = new LinkedHashMap<>();
        proj.put("type", Map.of("uri", "/dk/atira/pure/award/awardtypes/award/research_projects_and_other_grants/award"));
        proj.put("title", Map.of("es_ES", nullToEmpty(item.title())));
        if (item.year() != null) {
            proj.put("period", Map.of("startDate", Map.of("year", item.year())));
        }
        if (personUuid != null && !personUuid.isBlank()) {
            proj.put("participants", List.of(Map.of("person", Map.of("uuid", personUuid))));
        }
        if (item.identifiers() != null && item.identifiers().containsKey("projectCode")) {
            proj.put("identifiers", List.of(Map.of(
                    "typeDiscriminator", "ClassifiedId",
                    "id", item.identifiers().get("projectCode")
            )));
        }
        proj.put("_cvnSourceId", item.itemId());
        return proj;
    }

    private Map<String, Object> toStudentThesis(CvnAnalyzedItem entry, String personUuid) {
        CvnItem item = entry.item();
        Map<String, Object> thesis = new LinkedHashMap<>();
        thesis.put("type", Map.of("uri", "/dk/atira/pure/studentthesis/studentthesistypes/studentthesis/doc"));
        thesis.put("title", Map.of("es_ES", nullToEmpty(item.title())));
        if (item.year() != null) {
            thesis.put("awardDate", Map.of("year", item.year()));
        }
        if (personUuid != null && !personUuid.isBlank()) {
            thesis.put("supervisors", List.of(Map.of("person", Map.of("uuid", personUuid))));
        }
        thesis.put("_cvnSourceId", item.itemId());
        return thesis;
    }

    private String resolveFromTable(String tableName, CvnItem item, String fallbackUri) {
        if (item.rawFields() != null) {
            for (String val : item.rawFields().values()) {
                List<String> uris = configLoader.reverseLookup(tableName, val);
                if (!uris.isEmpty()) {
                    return uris.get(0);
                }
            }
        }
        return fallbackUri;
    }

    private String discriminatorForResearchOutput(String typeUri, String subtype) {
        if ("patent".equals(subtype) || "technological_result".equals(subtype) || typeUri.contains("/patent/")) {
            return "Patent";
        }
        if (typeUri.contains("/contributiontobookanthology/")) {
            return "ContributionToBookAnthology";
        }
        if (typeUri.contains("/bookanthology/")) {
            return "BookAnthology";
        }
        if (typeUri.contains("/nontextual/")) {
            return "NonTextual";
        }
        return "ContributionToJournal";
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
