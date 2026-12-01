package com.example.demo.egreta;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class AwardsSyncService extends AbstractBudgetedEgretaSyncService {
    @Override
    protected String getEndpoint() {
        return "awards";
    }

    @Override
    protected int getPageSize() {
        return 500;
    }

    @Override
    protected int getMaxBufferSizeMB() {
        return 20;
    }

    @Override
    protected String getCollectionName() {
        return "Awards";
    }

    @Override
    protected void postProcess() {
        var collection = mongoTemplate.getCollection(getCollectionName());
        logger.info("[Awards] Iniciando post-procesado optimizado con Bulk Writes...");

        List<com.mongodb.client.model.WriteModel<org.bson.Document>> bulkWrites = new ArrayList<>();
        int dateErrors = 0;
        int floatErrors = 0;

        for (var doc : collection.find()) {
            org.bson.Document setUpdates = new org.bson.Document();

            // --- PASO 1: nuevoUuid ---
            String managing = null;
            try {
                var managingOrg = (org.bson.Document) doc.get("managingOrganization");
                if (managingOrg != null) managing = managingOrg.getString("uuid");
            } catch (Exception ignored) {}
            String nuevoUuid = null;
            try {
                var coManaging = (java.util.List<?>) doc.get("coManagingOrganizations");
                if (coManaging != null && !coManaging.isEmpty()) {
                    var first = (org.bson.Document) coManaging.get(0);
                    nuevoUuid = first.getString("uuid");
                } else {
                    nuevoUuid = managing;
                }
            } catch (Exception e) {
                nuevoUuid = managing;
            }
            if (nuevoUuid != null) {
                setUpdates.append("nuevoUuid", nuevoUuid);
            }

            // --- PASO 3: Conversión de fechas ---
            Object awardDateObj = doc.get("awardDate");
            java.util.Date awardDate = null;
            try {
                if (awardDateObj instanceof String s) {
                    awardDate = java.sql.Date.valueOf(s);
                } else if (awardDateObj instanceof java.util.Date d) {
                    awardDate = d;
                }
            } catch (Exception e) {
                dateErrors++;
            }
            if (awardDate != null) {
                setUpdates.append("awardDate", awardDate);
            }
            try {
                var actualPeriod = (org.bson.Document) doc.get("actualPeriod");
                if (actualPeriod != null) {
                    String start = actualPeriod.getString("startDate");
                    String end = actualPeriod.getString("endDate");
                    if (start != null) setUpdates.append("actualPeriod.startDate", java.sql.Date.valueOf(start));
                    if (end != null) setUpdates.append("actualPeriod.endDate", java.sql.Date.valueOf(end));
                }
            } catch (Exception ignored) {}

            // --- PASO 4: institutionalPart.value string -> float ---
            try {
                var fundings = (java.util.List<?>) doc.get("fundings");
                if (fundings != null && !fundings.isEmpty()) {
                    var funding = (org.bson.Document) fundings.get(0);
                    var collaborators = (java.util.List<?>) funding.get("fundingCollaborators");
                    if (collaborators != null && !collaborators.isEmpty()) {
                        var collab = (org.bson.Document) collaborators.get(0);
                        var instPart = (org.bson.Document) collab.get("institutionalPart");
                        if (instPart != null) {
                            Object value = instPart.get("value");
                            if (value instanceof String s) {
                                double f = Double.parseDouble(s.replace(",", "."));
                                setUpdates.append("fundings.0.fundingCollaborators.0.institutionalPart.value", f);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                floatErrors++;
            }

            if (!setUpdates.isEmpty()) {
                bulkWrites.add(new com.mongodb.client.model.UpdateOneModel<>(
                    new org.bson.Document("_id", doc.get("_id")),
                    new org.bson.Document("$set", setUpdates)
                ));
            }
        }

        // Ejecutar Bulk Writes en lotes de 1000
        if (!bulkWrites.isEmpty()) {
            logger.info("[Awards] Ejecutando {} actualizaciones en lote...", bulkWrites.size());
            int batchSize = 1000;
            for (int i = 0; i < bulkWrites.size(); i += batchSize) {
                List<com.mongodb.client.model.WriteModel<org.bson.Document>> subList =
                    bulkWrites.subList(i, Math.min(i + batchSize, bulkWrites.size()));
                try {
                    collection.bulkWrite(subList, new com.mongodb.client.model.BulkWriteOptions().ordered(false));
                } catch (Exception e) {
                    logger.error("[Awards] Error ejecutando lote de actualización: {}", e.getMessage(), e);
                }
            }
        }

        if (dateErrors > 0) logger.warn("[Awards] Paso 3: {} documentos con errores de fecha", dateErrors);
        if (floatErrors > 0) logger.warn("[Awards] Paso 4: {} documentos con errores en conversión de institutionalPart", floatErrors);

        // Paso 2: enriquecimiento de tipo y categoria
        logger.info("[Awards] Paso 2: enriqueciendo type.term y categoria...");
        for (var enrich : AwardTypeEnrichment.values()) {
            var filter = new org.bson.Document("type.uri", enrich.uri);
            var set = new org.bson.Document();
            if (enrich.ca != null) set.append("type.term.ca_ES", enrich.ca);
            if (enrich.es != null) set.append("type.term.es_ES", enrich.es);
            if (enrich.en != null) set.append("type.term.en_GB", enrich.en);
            if (enrich.categoria != null) set.append("categoria", enrich.categoria);
            try {
                collection.updateMany(filter, new org.bson.Document("$set", set));
            } catch (Exception e) {
                logger.error("[Awards] Error en enriquecimiento para uri {}: {}", enrich.uri, e.getMessage());
            }
        }
        logger.info("[Awards] Post-procesado completado");
    }


    @Override
    protected void rebuildIndexes() {
        super.rebuildIndexes();
        try {
            var col = mongoTemplate.getCollection(getCollectionName());
            col.createIndex(new org.bson.Document("workflow.step", 1).append("managingOrganization.uuid", 1));
            col.createIndex(new org.bson.Document("fundings.fundingCollaborators.collaborator.uuid", 1));
            col.createIndex(new org.bson.Document("workflow.step", 1).append("awardDate.year", 1));
            logger.info("[{}] Rebuilt custom indexes", getCollectionName());
        } catch (Exception e) {
            throw new RuntimeException("Error rebuilding custom indexes for '" + getCollectionName() + "': " + e.getMessage(), e);
        }
    }
}
