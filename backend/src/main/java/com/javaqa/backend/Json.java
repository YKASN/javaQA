package com.javaqa.backend;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class Json {
    final ObjectMapper mapper;
    public Json(ObjectMapper mapper) { this.mapper = mapper; }
    public JsonNode read(String value) {
        try { return mapper.readTree(value); } catch (Exception e) { throw new ApiException(500, "stored_data_invalid"); }
    }
    public String write(Object value) {
        try { return mapper.writeValueAsString(value); } catch (Exception e) { throw new IllegalArgumentException("invalid_json"); }
    }
    public ObjectNode object() { return mapper.createObjectNode(); }
    public ArrayNode array() { return mapper.createArrayNode(); }
    public JsonNode node(Object value) { return mapper.valueToTree(value); }
    public static String text(JsonNode node, String key, String fallback) {
        JsonNode value = node.path(key); return value.isTextual() ? value.asText() : fallback;
    }
    public static String id() { return UUID.randomUUID().toString(); }
    public static long now() { return System.currentTimeMillis(); }
    public static String hash(String value) { return hash(value.getBytes(StandardCharsets.UTF_8)); }
    public static String hash(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    public static boolean equal(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
    public static String required(JsonNode body, String key, int max) {
        String value = text(body, key, "").trim();
        if (value.isEmpty() || value.length() > max) throw new ApiException(422, "invalid_" + key);
        return value;
    }
    public static List<String> strings(JsonNode array, int max) {
        if (array.isMissingNode() || array.isNull()) return List.of();
        if (!array.isArray() || array.size() > max) throw new ApiException(422, "invalid_list");
        List<String> values = new ArrayList<>();
        for (JsonNode item : array) {
            if (!item.isTextual() || item.asText().length() > 256) throw new ApiException(422, "invalid_list");
            if (!values.contains(item.asText())) values.add(item.asText());
        }
        return values;
    }
}
