package com.example.demo.egreta;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import org.bson.Document;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Sincronización de entidades de Pure que exponen sus partidas presupuestarias
 * en un subrecurso aparte: {@code /{endpoint}/{uuid}/budgets} (awards y
 * applications). El listado principal no las incluye, así que cada página se
 * completa descargando los budgets de cada documento a través de {@code PureRequestGate}.
 *
 * <p>Para evitar peticiones N+1 innecesarias, si el documento ya existe en MongoDB
 * con el mismo {@code modifiedDate} (o {@code info.modifiedDate}), se reutilizan
 * sus partidas cacheadas sin llamar de nuevo a Pure.
 *
 * <p>El campo {@code budgets} solo se guarda cuando la entidad tiene alguna
 * partida; si no tiene (o la descarga falla) el documento se guarda sin él.
 */
public abstract class AbstractBudgetedEgretaSyncService extends AbstractEgretaSyncService {

    static final String BUDGETS_FIELD = "budgets";
    private static final ObjectMapper BUDGET_MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    /**
     * Nº de hilos para descargar budgets dentro de cada página.
     * Capado a un máximo de 4 (y limitado globalmente por {@code PureRequestGate})
     * para cumplir con las políticas de rate-limit de Pure.
     */
    protected int getBudgetWorkers() {
        return Math.min(Math.max(1, getMaxWorkers()), 4);
    }

    private record BudgetFetchResult(String uuid, List<Map<String, Object>> budgets, String error) {}

    record CachedBudgetEntry(String modifiedDate, List<Map<String, Object>> budgets) {}

    @Override
    protected List<Map<String, Object>> normalizeBatch(List<Map<String, Object>> items) {
        List<Map<String, Object>> docs = new ArrayList<>(items.size());
        List<String> uuids = new ArrayList<>(items.size());
        for (Map<String, Object> item : items) {
            Map<String, Object> doc = new HashMap<>(normalize(item));
            docs.add(doc);
            Object uuidObj = doc.get("uuid");
            if (uuidObj != null) {
                uuids.add(uuidObj.toString());
            }
        }

        Map<String, CachedBudgetEntry> cachedByUuid = loadCachedBudgets(uuids);
        ExecutorService executor = Executors.newFixedThreadPool(getBudgetWorkers());
        Map<Future<BudgetFetchResult>, Integer> futures = new HashMap<>();
        String tag = "[" + getCollectionName() + "]";
        int reusedCount = 0;

        try {
            for (int idx = 0; idx < docs.size(); idx++) {
                Map<String, Object> doc = docs.get(idx);
                Object uuidObj = doc.get("uuid");
                if (uuidObj == null) continue;
                String uuid = uuidObj.toString();

                String incomingModifiedDate = extractModifiedDate(doc);
                CachedBudgetEntry cached = cachedByUuid.get(uuid);
                if (cached != null
                        && incomingModifiedDate != null
                        && Objects.equals(incomingModifiedDate, cached.modifiedDate())) {
                    applyBudgets(doc, cached.budgets());
                    reusedCount++;
                    continue;
                }

                futures.put(executor.submit(() -> fetchBudgetsForUuid(null, uuid)), idx);
            }

            if (reusedCount > 0 || !futures.isEmpty()) {
                logger.info("{} normalizeBatch: {} budgets reutilitzats de Mongo, {} consultats a Pure",
                        tag, reusedCount, futures.size());
            }

            for (Map.Entry<Future<BudgetFetchResult>, Integer> entry : futures.entrySet()) {
                int idx = entry.getValue();
                try {
                    BudgetFetchResult result = entry.getKey().get();
                    if (result.error() != null) {
                        logger.error("{} normalizeBatch: error budgets uuid={}: {}",
                                tag, result.uuid(), result.error());
                    }
                    applyBudgets(docs.get(idx), result.budgets());
                } catch (InterruptedException | ExecutionException e) {
                    logger.error("{} normalizeBatch: excepción esperando budgets (idx={}): {}",
                            tag, idx, e.getMessage(), e);
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        } finally {
            executor.shutdown();
            try {
                executor.awaitTermination(5, TimeUnit.MINUTES);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        return docs;
    }

    /**
     * Carga desde la colección actual en MongoDB los {@code modifiedDate} y {@code budgets}
     * existentes para los UUID indicados, evitando pedir a Pure subrecursos sin cambios.
     */
    protected Map<String, CachedBudgetEntry> loadCachedBudgets(List<String> uuids) {
        Map<String, CachedBudgetEntry> cached = new HashMap<>();
        if (mongoTemplate == null || uuids == null || uuids.isEmpty()) {
            return cached;
        }
        try {
            if (!mongoTemplate.collectionExists(getCollectionName())) {
                return cached;
            }
            var docs = mongoTemplate.getCollection(getCollectionName())
                    .find(Filters.in("uuid", uuids))
                    .projection(Projections.include("uuid", "modifiedDate", "info.modifiedDate", BUDGETS_FIELD));

            for (Document existing : docs) {
                String uuid = existing.getString("uuid");
                String modDate = extractModifiedDate(existing);
                if (uuid == null || modDate == null) {
                    continue;
                }
                List<Map<String, Object>> budgets = toBudgetList(existing.get(BUDGETS_FIELD));
                cached.put(uuid, new CachedBudgetEntry(modDate, budgets));
            }
        } catch (Exception e) {
            logger.debug("[{}] No s'ha pogut llegir la caché de budgets a Mongo: {}", getCollectionName(), e.getMessage());
        }
        return cached;
    }

    static String extractModifiedDate(Map<?, ?> doc) {
        if (doc == null) {
            return null;
        }
        Object top = doc.get("modifiedDate");
        if (top != null) {
            return String.valueOf(top);
        }
        Object infoObj = doc.get("info");
        if (infoObj instanceof Map<?, ?> info) {
            Object nested = info.get("modifiedDate");
            if (nested != null) {
                return String.valueOf(nested);
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> toBudgetList(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                result.add(new HashMap<>((Map<String, Object>) m));
            }
        }
        return result.isEmpty() ? null : result;
    }

    /**
     * Añade las partidas al documento solo si hay alguna. Si el listado
     * principal ya traía un campo {@code budgets} vacío, se elimina para que
     * "sin budgets" se represente siempre igual (campo ausente).
     */
    static void applyBudgets(Map<String, Object> doc, List<Map<String, Object>> budgets) {
        if (budgets != null && !budgets.isEmpty()) {
            doc.put(BUDGETS_FIELD, budgets);
        } else if (doc.get(BUDGETS_FIELD) instanceof List<?> existing && existing.isEmpty()) {
            doc.remove(BUDGETS_FIELD);
        }
    }

    /**
     * Extrae las partidas de la respuesta de {@code /{endpoint}/{uuid}/budgets}.
     * La respuesta sigue el formato paginado habitual ({"count": N, "items": [...]})
     * y el campo 'budgets' real está dentro de cada elemento de 'items'.
     */
    static List<Map<String, Object>> extractBudgets(Map<String, Object> body, String itemsField) {
        Object itemsObj = body.containsKey(itemsField) ? body.get(itemsField) : body;
        List<?> rawItems = itemsObj instanceof List<?> list ? list : List.of(itemsObj);

        List<Map<String, Object>> budgets = new ArrayList<>();
        for (Object rawItem : rawItems) {
            if (rawItem instanceof Map<?, ?> map && map.get(BUDGETS_FIELD) instanceof List<?> budgetList) {
                for (Object budget : budgetList) {
                    if (budget instanceof Map<?, ?>) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> budgetMap = (Map<String, Object>) budget;
                        budgets.add(budgetMap);
                    }
                }
            }
        }
        return budgets;
    }

    /**
     * Descarga los budgets de una entidad concreta a través de {@code PureRequestGate}.
     * budgets es null si hubo error o el endpoint devolvió 404 (entidad sin budgets).
     */
    private BudgetFetchResult fetchBudgetsForUuid(WebClient client, String uuid) {
        String url = getApiBaseUrl() + "/" + getEndpoint() + "/" + uuid + "/budgets";
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(getResponseTimeoutSeconds()))
                    .header("api-key", getApiKey())
                    .header("Accept", "application/json")
                    .GET()
                    .build();

            HttpResponse<String> response = getPureGate().send(request);
            int status = response.statusCode();
            if (status == 404) {
                return new BudgetFetchResult(uuid, null, null);
            }
            if (status < 200 || status >= 300) {
                String snippet = response.body();
                if (snippet != null && snippet.length() > 200) {
                    snippet = snippet.substring(0, 200);
                }
                return new BudgetFetchResult(uuid, null, "HTTP " + status + (snippet != null ? ": " + snippet : ""));
            }

            if (response.body() == null || response.body().isBlank()) {
                return new BudgetFetchResult(uuid, null, "JSON inválido o respuesta vacía");
            }
            Map<String, Object> body = BUDGET_MAPPER.readValue(response.body(), MAP_TYPE);
            return new BudgetFetchResult(uuid, extractBudgets(body, getItemsField()), null);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return new BudgetFetchResult(uuid, null, "Interrumpido");
        } catch (Exception e) {
            return new BudgetFetchResult(uuid, null, e.getMessage());
        }
    }
}
