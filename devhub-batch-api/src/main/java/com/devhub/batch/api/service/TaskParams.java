package com.devhub.batch.api.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Task parameter contract (JSON object of key → value):
 *
 *  - Task defaults live in SYS_SCHEDULED_TASKS.PARAMETERS; a manual "Chạy ngay"
 *    may send a per-run override. Effective parameters = defaults + override
 *    (override wins per key).
 *  - Values of sensitive-looking keys (password, secret, token, api key,
 *    credential...) are masked BEFORE any persistence — the log/UI never see
 *    them in plain text. Secrets must be referenced (e.g. "vault:db/main"),
 *    never inlined; the runner reads the same masked snapshot, which keeps
 *    SYS_TASK_EXECUTION_LOGS.PARAMETERS_SNAPSHOT safe to inspect and replay.
 *  - Everything is a shallow merge of a flat JSON object; nested values are
 *    allowed but replaced as a whole.
 */
public final class TaskParams {

    private TaskParams() {}

    /** Hard cap so a bad request cannot bloat task rows / log snapshots. */
    private static final int MAX_JSON_BYTES = 10_000;
    private static final String MASK = "***MASKED***";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Set<String> SENSITIVE_FRAGMENTS = Set.of(
            "password", "passwd", "pwd", "secret", "token", "apikey", "api_key",
            "access_key", "private_key", "credential", "auth", "authorization",
            "session_key", "client_secret");

    /** Throws {@link IllegalArgumentException} when the payload is not a usable JSON object. */
    public static String normalize(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim();
        JsonNode node;
        try {
            node = MAPPER.readTree(trimmed);
        } catch (Exception e) {
            throw new IllegalArgumentException(fieldName + " phải là JSON object hợp lệ (invalid JSON: " + e.getMessage() + ")");
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException(fieldName + " phải là JSON object (ví dụ {\"batchSize\": 100})");
        }
        ObjectNode obj = (ObjectNode) node;
        Iterator<String> keys = obj.fieldNames();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException(fieldName + " có key rỗng (empty parameter key)");
            }
        }
        String compact = obj.toString();
        if (compact.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException(fieldName + " quá lớn (giới hạn " + MAX_JSON_BYTES + " bytes)");
        }
        return compact;
    }

    /** Shallow merge of defaults + override; both may be null. Override wins per key. */
    public static String merge(String defaultsJson, String overrideJson) {
        String defaults = normalize(defaultsJson, "parameters");
        String override = normalize(overrideJson, "parametersOverride");
        if (defaults == null && override == null) return null;
        if (defaults == null) return override;
        if (override == null) return defaults;
        try {
            ObjectNode merged = (ObjectNode) MAPPER.readTree(defaults).deepCopy();
            JsonNode over = MAPPER.readTree(override);
            over.fields().forEachRemaining(entry -> merged.set(entry.getKey(), entry.getValue()));
            return merged.toString();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Không gộp được parameters (merge failed): " + e.getMessage());
        }
    }

    /** Mask values of sensitive-looking keys (recursively). Returns null for blank input. */
    public static String mask(String json) {
        String normalized = normalize(json, "parameters");
        if (normalized == null) return null;
        try {
            JsonNode node = MAPPER.readTree(normalized);
            maskNode(node);
            return node.toString();
        } catch (Exception e) {
            return normalized; // unreachable — normalize() already validated
        }
    }

    /** Pretty-print for the UI (run dialog preview / log detail). */
    public static String pretty(String json) {
        String normalized = normalize(json, "parameters");
        if (normalized == null) return null;
        try {
            Object node = MAPPER.readTree(normalized);
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(node);
        } catch (Exception e) {
            return normalized;
        }
    }

    private static void maskNode(JsonNode node) {
        if (node instanceof ObjectNode obj) {
            Iterator<Map.Entry<String, JsonNode>> fields = obj.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                String key = field.getKey().toLowerCase().replace("-", "_");
                JsonNode value = field.getValue();
                if (isSensitiveKey(key) && !(value.isObject() || value.isArray())) {
                    obj.put(field.getKey(), MASK);
                } else {
                    maskNode(value);
                }
            }
        } else if (node instanceof ArrayNode array) {
            array.forEach(TaskParams::maskNode);
        }
    }

    private static boolean isSensitiveKey(String lowercaseKey) {
        for (String fragment : SENSITIVE_FRAGMENTS) {
            if (lowercaseKey.contains(fragment)) return true;
        }
        return false;
    }

    /** Keys present in the JSON (used by the UI fallback and diagnostics). */
    public static Set<String> keys(String json) {
        String normalized = normalize(json, "parameters");
        if (normalized == null) return new TreeSet<>();
        try {
            JsonNode node = MAPPER.readTree(normalized);
            Set<String> keys = new TreeSet<>();
            node.fieldNames().forEachRemaining(keys::add);
            return keys;
        } catch (Exception e) {
            return new TreeSet<>();
        }
    }
}
