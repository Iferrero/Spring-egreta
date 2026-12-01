package com.example.demo.curation.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;

/**
 * Decisió de revisió humana sobre un parell de publicacions candidates a duplicat.
 */
@Document(collection = "PublicationDuplicateDecisions")
@JsonIgnoreProperties(ignoreUnknown = true)
public class PublicationDuplicateDecision {

    @Id
    private String id;

    private String leftUuid;
    private String rightUuid;
    private String status;
    private String masterUuid;
    private String observations;
    private Date updatedAt;

    public PublicationDuplicateDecision() {
    }

    public PublicationDuplicateDecision(String leftUuid, String rightUuid, String status, String masterUuid, String observations, Date updatedAt) {
        String u1 = leftUuid == null ? "" : leftUuid.trim();
        String u2 = rightUuid == null ? "" : rightUuid.trim();
        if (u1.compareTo(u2) <= 0) {
            this.leftUuid = u1;
            this.rightUuid = u2;
        } else {
            this.leftUuid = u2;
            this.rightUuid = u1;
        }
        this.id = buildEdgeId(this.leftUuid, this.rightUuid);
        this.status = status;
        this.masterUuid = masterUuid;
        this.observations = observations;
        this.updatedAt = updatedAt;
    }

    public static String buildEdgeId(String uuid1, String uuid2) {
        String u1 = uuid1 == null ? "" : uuid1.trim();
        String u2 = uuid2 == null ? "" : uuid2.trim();
        return u1.compareTo(u2) <= 0 ? u1 + "|" + u2 : u2 + "|" + u1;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getLeftUuid() {
        return leftUuid;
    }

    public void setLeftUuid(String leftUuid) {
        this.leftUuid = leftUuid;
    }

    public String getRightUuid() {
        return rightUuid;
    }

    public void setRightUuid(String rightUuid) {
        this.rightUuid = rightUuid;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getMasterUuid() {
        return masterUuid;
    }

    public void setMasterUuid(String masterUuid) {
        this.masterUuid = masterUuid;
    }

    public String getObservations() {
        return observations;
    }

    public void setObservations(String observations) {
        this.observations = observations;
    }

    public Date getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Date updatedAt) {
        this.updatedAt = updatedAt;
    }
}
