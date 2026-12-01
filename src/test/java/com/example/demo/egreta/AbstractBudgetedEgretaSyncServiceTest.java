package com.example.demo.egreta;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AbstractBudgetedEgretaSyncServiceTest {

    @Test
    void extractsBudgetsNestedInsideItems() {
        Map<String, Object> budget = Map.of("pureId", 1, "accounts", List.of());
        Map<String, Object> body = Map.of("count", 1,
                "items", List.of(Map.of("pureId", 99, "budgets", List.of(budget))));

        List<Map<String, Object>> result = AbstractBudgetedEgretaSyncService.extractBudgets(body, "items");

        assertEquals(List.of(budget), result);
    }

    @Test
    void itemWithoutBudgetsFieldYieldsEmptyList() {
        // Formato real de una application sin partidas: solo pureId y visibility
        Map<String, Object> body = Map.of("count", 1,
                "items", List.of(Map.of("pureId", 27216449, "visibility", Map.of("key", "BACKEND"))));

        assertTrue(AbstractBudgetedEgretaSyncService.extractBudgets(body, "items").isEmpty());
    }

    @Test
    void budgetsAreStoredOnlyWhenPresent() {
        Map<String, Object> withBudgets = new HashMap<>(Map.of("uuid", "a"));
        AbstractBudgetedEgretaSyncService.applyBudgets(withBudgets, List.of(Map.of("pureId", 1)));
        assertTrue(withBudgets.containsKey("budgets"));

        Map<String, Object> empty = new HashMap<>(Map.of("uuid", "b"));
        AbstractBudgetedEgretaSyncService.applyBudgets(empty, new ArrayList<>());
        assertFalse(empty.containsKey("budgets"));

        Map<String, Object> failed = new HashMap<>(Map.of("uuid", "c"));
        AbstractBudgetedEgretaSyncService.applyBudgets(failed, null);
        assertFalse(failed.containsKey("budgets"));
    }
}
