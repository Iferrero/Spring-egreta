package com.example.demo.egreta;

import org.springframework.http.ResponseEntity;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Sincronización de entidades de Pure que exponen sus partidas presupuestarias
 * en un subrecurso aparte: {@code /{endpoint}/{uuid}/budgets} (awards y
 * applications). El listado principal no las incluye, así que cada página se
 * completa descargando los budgets de cada documento en paralelo.
 *
 * <p>El campo {@code budgets} solo se guarda cuando la entidad tiene alguna
 * partida; si no tiene (o la descarga falla) el documento se guarda sin él.
 */
public abstract class AbstractBudgetedEgretaSyncService extends AbstractEgretaSyncService {

    static final String BUDGETS_FIELD = "budgets";

    /**
     * Nº de hilos para descargar budgets en paralelo dentro de cada página.
     * Al ser peticiones ligeras (una sola entidad cada una) admiten más
     * concurrencia que getMaxWorkers(), pensado para descargar páginas
     * enteras del endpoint principal.
     */
    protected int getBudgetWorkers() {
        return Math.max(getMaxWorkers() * 4, 16);
    }

    private record BudgetFetchResult(String uuid, List<Map<String, Object>> budgets, String error) {}

    @Override
    protected List<Map<String, Object>> normalizeBatch(List<Map<String, Object>> items) {
        List<Map<String, Object>> docs = new ArrayList<>(items.size());
        for (Map<String, Object> item : items) {
            docs.add(new HashMap<>(normalize(item)));
        }

        WebClient client = buildClient();
        ExecutorService executor = Executors.newFixedThreadPool(getBudgetWorkers());
        Map<Future<BudgetFetchResult>, Integer> futures = new HashMap<>();
        String tag = "[" + getCollectionName() + "]";

        try {
            for (int idx = 0; idx < docs.size(); idx++) {
                Object uuidObj = docs.get(idx).get("uuid");
                if (uuidObj == null) continue;
                String uuid = uuidObj.toString();
                futures.put(executor.submit(() -> fetchBudgetsForUuid(client, uuid)), idx);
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
     * Descarga los budgets de una entidad concreta.
     * budgets es null si hubo error o el endpoint devolvió 404 (entidad sin budgets).
     */
    private BudgetFetchResult fetchBudgetsForUuid(WebClient client, String uuid) {
        String url = getApiBaseUrl() + "/" + getEndpoint() + "/" + uuid + "/budgets";
        try {
            ResponseEntity<Map> response = client.get()
                    .uri(url)
                    .header("api-key", getApiKey())
                    .retrieve()
                    .toEntity(Map.class)
                    .block();

            if (response == null) {
                return new BudgetFetchResult(uuid, null, "Respuesta nula");
            }
            if (!response.getStatusCode().is2xxSuccessful()) {
                return new BudgetFetchResult(uuid, null, "HTTP " + response.getStatusCode());
            }

            @SuppressWarnings("unchecked")
            Map<String, Object> body = response.getBody();
            if (body == null) {
                return new BudgetFetchResult(uuid, null, "JSON inválido o respuesta vacía");
            }
            return new BudgetFetchResult(uuid, extractBudgets(body, getItemsField()), null);
        } catch (WebClientResponseException.NotFound e) {
            return new BudgetFetchResult(uuid, null, null);
        } catch (WebClientResponseException e) {
            String bodySnippet = e.getResponseBodyAsString();
            if (bodySnippet != null && bodySnippet.length() > 200) {
                bodySnippet = bodySnippet.substring(0, 200);
            }
            return new BudgetFetchResult(uuid, null, "HTTP " + e.getStatusCode() + ": " + bodySnippet);
        } catch (Exception e) {
            return new BudgetFetchResult(uuid, null, e.getMessage());
        }
    }
}
