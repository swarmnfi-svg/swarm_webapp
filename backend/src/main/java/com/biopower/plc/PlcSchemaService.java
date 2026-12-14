// PURPOSE: Generate expected MQTT JSON and validate messages against a stored PLC schema.
package com.biopower.plc;

import com.biopower.exception.BadRequestException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class PlcSchemaService {

    private final ObjectMapper objectMapper;

    public PlcSchemaService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public PlcSchema parse(JsonNode schemaJson) {
        if (schemaJson == null || schemaJson.isNull() || schemaJson.isMissingNode()) {
            PlcSchema empty = new PlcSchema();
            empty.setSchemaVersion(1);
            return empty;
        }
        try {
            PlcSchema schema = objectMapper.treeToValue(schemaJson, PlcSchema.class);
            if (schema.getEquipment() == null) {
                schema.setEquipment(new ArrayList<>());
            }
            if (schema.getSchemaVersion() <= 0) {
                schema.setSchemaVersion(1);
            }
            if (schema.getProtocolVersion() == null || schema.getProtocolVersion().isBlank()) {
                schema.setProtocolVersion(schema.getSchemaVersion() >= 2 ? "2.0" : "1.0");
            }
            validateDefinition(schema);
            return schema;
        } catch (BadRequestException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BadRequestException("Invalid PLC schema JSON");
        }
    }

    public void validateDefinition(PlcSchema schema) {
        if (schema.getEquipment() == null) {
            return;
        }
        for (PlcSchema.Equipment eq : schema.getEquipment()) {
            if (eq.getId() == null || eq.getId().isBlank()) {
                throw new BadRequestException("Each equipment definition requires id");
            }
            if (!eq.getId().trim().matches("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")) {
                throw new BadRequestException("Invalid equipment id: " + eq.getId());
            }
            eq.setId(eq.getId().trim().toLowerCase(Locale.ROOT));
            if (eq.getFields() == null) {
                eq.setFields(new ArrayList<>());
            }
            if (eq.getCommands() == null) {
                eq.setCommands(new ArrayList<>());
            }
            for (PlcSchema.Field field : eq.getFields()) {
                if (field.getKey() == null || field.getKey().isBlank()) {
                    throw new BadRequestException("Field key is required on equipment " + eq.getId());
                }
                field.setKey(field.getKey().trim());
                if (field.getType() == null || field.getType().isBlank()) {
                    field.setType("string");
                }
                field.setType(field.getType().trim().toLowerCase(Locale.ROOT));
            }
            for (PlcSchema.Command command : eq.getCommands()) {
                if (command.getId() == null || command.getId().isBlank()) {
                    throw new BadRequestException("Command id is required on equipment " + eq.getId());
                }
                command.setId(command.getId().trim());
                if (command.getPayload() == null) {
                    command.setPayload(Map.of());
                }
                if (command.getParameters() == null) {
                    command.setParameters(new java.util.LinkedHashMap<>());
                }
                if (command.getKind() == null || command.getKind().isBlank()) {
                    if (PlcAuthority.isAuthorityEquipment(eq.getId())
                            || PlcAuthority.TYPE.equalsIgnoreCase(eq.getType())) {
                        command.setKind(PlcAuthority.KIND);
                    } else {
                        command.setKind(command.getParameters().isEmpty() ? "coil" : "timing_commit");
                    }
                }
                if (PlcAuthority.isAuthorityEquipment(eq.getId())) {
                    command.setId(PlcAuthority.canonicalizeOperation(command.getId()));
                }
                for (Map.Entry<String, PlcSchema.Parameter> entry : command.getParameters().entrySet()) {
                    PlcSchema.Parameter param = entry.getValue();
                    if (param == null) {
                        throw new BadRequestException("Null parameter definition for " + entry.getKey());
                    }
                    if (param.getDataType() == null || param.getDataType().isBlank()) {
                        param.setDataType("number");
                    }
                    param.setDataType(param.getDataType().trim().toLowerCase(Locale.ROOT));
                    if (param.getMin() != null && param.getMax() != null && param.getMin() > param.getMax()) {
                        throw new BadRequestException("Invalid min/max for parameter " + entry.getKey());
                    }
                }
            }
        }
    }

    /**
     * Validates numeric command parameters against schema definitions.
     * Accepts either flat numbers or {@code { "value": n }} objects (hub wire form).
     */
    public void validateCommandParameters(PlcSchema.Command command, Map<String, Object> parameters) {
        Map<String, PlcSchema.Parameter> defs = command.getParameters() == null
                ? Map.of()
                : command.getParameters();
        if (defs.isEmpty()) {
            return;
        }
        Map<String, Object> provided = parameters == null ? Map.of() : parameters;
        for (Map.Entry<String, PlcSchema.Parameter> entry : defs.entrySet()) {
            String key = entry.getKey();
            PlcSchema.Parameter def = entry.getValue();
            Object raw = provided.get(key);
            if (raw == null) {
                if (def.isRequired()) {
                    throw new BadRequestException("Missing required parameter " + key);
                }
                continue;
            }
            Double number = toNumber(raw);
            if (number == null) {
                throw new BadRequestException("Parameter " + key + " must be numeric");
            }
            if (def.getMin() != null && number < def.getMin()) {
                throw new BadRequestException("Parameter " + key + " below minimum " + def.getMin());
            }
            if (def.getMax() != null && number > def.getMax()) {
                throw new BadRequestException("Parameter " + key + " above maximum " + def.getMax());
            }
        }
    }

    public boolean isProtocolV2(PlcSchema schema) {
        if (schema == null) {
            return false;
        }
        String protocol = schema.getProtocolVersion();
        return schema.getSchemaVersion() >= 2
                || (protocol != null && protocol.trim().startsWith("2"));
    }

    public static Double toNumber(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            return number.doubleValue();
        }
        if (raw instanceof Map<?, ?> map) {
            Object value = map.get("value");
            return toNumber(value);
        }
        if (raw instanceof JsonNode node) {
            if (node.isNumber()) {
                return node.asDouble();
            }
            if (node.isObject() && node.has("value")) {
                return toNumber(node.get("value"));
            }
            return null;
        }
        try {
            return Double.parseDouble(String.valueOf(raw).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public ObjectNode inboundExample(PlcSchema schema, String deviceUid, Long plantId) {
        ObjectNode root = envelope(deviceUid, plantId, "unique-message-id");
        ArrayNode equipment = root.putArray("equipment");
        if (schema.getEquipment() != null) {
            for (PlcSchema.Equipment eq : schema.getEquipment()) {
                ObjectNode item = equipment.addObject();
                item.put("id", eq.getId());
                if (eq.getName() != null) {
                    item.put("name", eq.getName());
                }
                for (PlcSchema.Field field : eq.getFields()) {
                    putExample(item, field);
                }
            }
        }
        return root;
    }

    public ObjectNode outboundExample(PlcSchema schema, String deviceUid, Long plantId) {
        ObjectNode root = envelope(deviceUid, plantId, "plc-command-id");
        PlcSchema.Equipment first = firstWithCommand(schema);
        if (first == null) {
            root.put("equipment", "equipment-id");
            root.put("commandId", "command-id");
            return root;
        }
        PlcSchema.Command command = first.getCommands().get(0);
        root.put("equipment", first.getId());
        root.put("commandId", command.getId());
        if (command.getPayload() != null) {
            command.getPayload().forEach((key, value) -> root.set(key, objectMapper.valueToTree(value)));
        }
        return root;
    }

    public List<String> validateTelemetry(PlcSchema schema, JsonNode root) {
        List<String> errors = new ArrayList<>();
        List<JsonNode> items = extractEquipmentNodes(root);
        if (items.isEmpty()) {
            errors.add("PLC telemetry requires equipment objects (array, map, or equipment+fields)");
            return errors;
        }
        if (schema.getEquipment() == null || schema.getEquipment().isEmpty()) {
            errors.add("No PLC schema is configured for this device");
            return errors;
        }
        for (JsonNode item : items) {
            String id = equipmentId(item);
            if (id == null) {
                errors.add("Equipment id is required");
                continue;
            }
            PlcSchema.Equipment def = findEquipment(schema, id);
            if (def == null) {
                // Hub always advertises virtual Arm equipment; extra mapped coils are OK.
                if (PlcAuthority.isAuthorityEquipment(id)) {
                    continue;
                }
                errors.add("Unknown equipment '" + id + "' for this device schema");
                continue;
            }
            for (PlcSchema.Field field : def.getFields()) {
                JsonNode value = item.get(field.getKey());
                if ((value == null || value.isNull()) && field.isRequired()) {
                    errors.add("Missing required field " + def.getId() + "." + field.getKey());
                    continue;
                }
                if (value != null && !value.isNull()) {
                    String typeError = typeError(def.getId(), field, value);
                    if (typeError != null) {
                        errors.add(typeError);
                    }
                }
            }
        }
        return errors;
    }

    public PlcSchema.Command requireCommand(PlcSchema schema, String equipmentId, String commandId) {
        PlcSchema.Equipment def = findEquipment(schema, equipmentId);
        if (def == null) {
            throw new BadRequestException("Unknown equipment '" + equipmentId + "'");
        }
        return def.getCommands().stream()
                .filter(c -> commandId.equalsIgnoreCase(c.getId()))
                .findFirst()
                .orElseThrow(() -> new BadRequestException(
                        "Unknown command '" + commandId + "' for equipment " + equipmentId));
    }

    public List<JsonNode> extractEquipmentNodes(JsonNode root) {
        List<JsonNode> items = new ArrayList<>();
        if (root == null) {
            return items;
        }
        JsonNode equipment = root.get("equipment");
        if (equipment != null && equipment.isArray()) {
            equipment.forEach(items::add);
            return items;
        }
        if (equipment != null && equipment.isObject() && !equipment.has("id") && !equipment.has("status")) {
            Iterator<Map.Entry<String, JsonNode>> fields = equipment.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                ObjectNode copy = objectMapper.createObjectNode();
                if (entry.getValue().isObject()) {
                    copy.setAll((ObjectNode) entry.getValue());
                }
                copy.put("id", entry.getKey());
                items.add(copy);
            }
            return items;
        }
        if (equipment != null && equipment.isTextual()) {
            ObjectNode copy = objectMapper.createObjectNode();
            copy.put("id", equipment.asText());
            root.fields().forEachRemaining(entry -> {
                if (!"equipment".equals(entry.getKey())
                        && !"schemaVersion".equals(entry.getKey())
                        && !"deviceId".equals(entry.getKey())
                        && !"plantId".equals(entry.getKey())
                        && !"tenantId".equals(entry.getKey())
                        && !"messageId".equals(entry.getKey())
                        && !"timestamp".equals(entry.getKey())
                        && !"readings".equals(entry.getKey())
                        && !"commandId".equals(entry.getKey())) {
                    copy.set(entry.getKey(), entry.getValue());
                }
            });
            items.add(copy);
        }
        return items;
    }

    public PlcSchema.Equipment findEquipment(PlcSchema schema, String id) {
        if (schema.getEquipment() == null || id == null) {
            return null;
        }
        String needle = id.trim().toLowerCase(Locale.ROOT);
        return schema.getEquipment().stream()
                .filter(eq -> needle.equals(eq.getId()))
                .findFirst()
                .orElse(null);
    }

    private ObjectNode envelope(String deviceUid, Long plantId, String messageId) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("schemaVersion", "1.0");
        if (deviceUid != null) {
            root.put("deviceId", deviceUid);
        }
        if (plantId != null) {
            root.put("plantId", plantId);
        }
        root.put("messageId", messageId);
        root.put("timestamp", "2026-01-01T00:00:00Z");
        return root;
    }

    private PlcSchema.Equipment firstWithCommand(PlcSchema schema) {
        if (schema.getEquipment() == null) {
            return null;
        }
        return schema.getEquipment().stream()
                .filter(eq -> eq.getCommands() != null && !eq.getCommands().isEmpty())
                .findFirst()
                .orElse(null);
    }

    private void putExample(ObjectNode item, PlcSchema.Field field) {
        if (field.getExample() != null) {
            item.set(field.getKey(), objectMapper.valueToTree(field.getExample()));
            return;
        }
        String type = field.getType() == null ? "string" : field.getType();
        switch (type) {
            case "number", "integer" -> item.put(field.getKey(), 0);
            case "boolean" -> item.put(field.getKey(), false);
            case "enum" -> {
                if (field.getValues() != null && !field.getValues().isEmpty()) {
                    item.put(field.getKey(), field.getValues().get(0));
                } else {
                    item.put(field.getKey(), "VALUE");
                }
            }
            default -> item.put(field.getKey(), field.getValues() != null && !field.getValues().isEmpty()
                    ? field.getValues().get(0) : "value");
        }
    }

    private String equipmentId(JsonNode item) {
        if (item.hasNonNull("id")) {
            return item.get("id").asText().trim().toLowerCase(Locale.ROOT);
        }
        if (item.hasNonNull("equipment")) {
            return item.get("equipment").asText().trim().toLowerCase(Locale.ROOT);
        }
        return null;
    }

    private String typeError(String equipmentId, PlcSchema.Field field, JsonNode value) {
        String type = field.getType() == null ? "string" : field.getType();
        return switch (type) {
            case "number" -> {
                if (!value.isNumber()) {
                    yield equipmentId + "." + field.getKey() + " must be a number";
                }
                yield rangeError(equipmentId, field, value.asDouble());
            }
            case "integer" -> {
                if (!value.isIntegralNumber()) {
                    yield equipmentId + "." + field.getKey() + " must be an integer";
                }
                yield rangeError(equipmentId, field, value.asDouble());
            }
            case "boolean" -> value.isBoolean() ? null
                    : equipmentId + "." + field.getKey() + " must be a boolean";
            case "enum" -> {
                if (field.getValues() == null || field.getValues().isEmpty()) {
                    yield null;
                }
                String text = value.asText();
                boolean ok = field.getValues().stream().anyMatch(v -> enumMatches(v, text));
                yield ok ? null : equipmentId + "." + field.getKey() + " must be one of " + field.getValues();
            }
            default -> value.isTextual() || value.isNumber() || value.isBoolean() ? null
                    : equipmentId + "." + field.getKey() + " has an unsupported value";
        };
    }

    private String rangeError(String equipmentId, PlcSchema.Field field, double number) {
        if (field.getMin() != null && number < field.getMin()) {
            return equipmentId + "." + field.getKey() + " below minimum " + field.getMin();
        }
        if (field.getMax() != null && number > field.getMax()) {
            return equipmentId + "." + field.getKey() + " above maximum " + field.getMax();
        }
        return null;
    }

    private static boolean enumMatches(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        if (expected.equalsIgnoreCase(actual)) {
            return true;
        }
        String a = expected.trim().replaceAll("[\\s_]+", "_");
        String b = actual.trim().replaceAll("[\\s_]+", "_");
        return a.equalsIgnoreCase(b);
    }
}
