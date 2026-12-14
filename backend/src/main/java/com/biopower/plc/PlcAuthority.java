// PURPOSE: Sticky LOCAL / REMOTE / TECH HOLD Arm grant (hub RC3.4) — not a 120 s lease.
package com.biopower.plc;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class PlcAuthority {

    public static final String EQUIPMENT_ID = "authority";
    public static final String GRANT = "grant";
    public static final String RELEASE = "release";
    public static final String KIND = "authority";
    public static final String TYPE = "AUTHORITY";

    private PlcAuthority() {
    }

    public static boolean isAuthorityEquipment(String equipment) {
        return equipment != null && EQUIPMENT_ID.equalsIgnoreCase(equipment.trim());
    }

    /** Hub aliases: arm = grant, disarm = release. Wire id is always grant/release. */
    public static String canonicalizeOperation(String commandId) {
        if (commandId == null || commandId.isBlank()) {
            return null;
        }
        String id = commandId.trim().toLowerCase(Locale.ROOT);
        if ("arm".equals(id)) {
            return GRANT;
        }
        if ("disarm".equals(id)) {
            return RELEASE;
        }
        return id;
    }

    public static boolean isGrantOrRelease(String commandId) {
        String id = canonicalizeOperation(commandId);
        return GRANT.equals(id) || RELEASE.equals(id);
    }

    public static PlcSchema.Command syntheticCommand(String commandId) {
        String id = canonicalizeOperation(commandId);
        PlcSchema.Command command = new PlcSchema.Command();
        command.setId(id);
        command.setKind(KIND);
        command.setPayload(Map.of());
        command.setParameters(new LinkedHashMap<>());
        if (GRANT.equals(id)) {
            command.setLabel("Arm REMOTE");
        } else if (RELEASE.equals(id)) {
            command.setLabel("Release LOCAL");
        } else {
            command.setLabel(id);
        }
        return command;
    }

    public static List<Map<String, Object>> builtinCommands() {
        return List.of(commandMap(GRANT, "Arm REMOTE"), commandMap(RELEASE, "Release LOCAL"));
    }

    private static Map<String, Object> commandMap(String id, String label) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        map.put("label", label);
        map.put("kind", KIND);
        map.put("payload", Map.of());
        map.put("parameters", Map.of());
        return map;
    }

    /** Display form used on hub badge and SWARM: LOCAL / REMOTE / TECH HOLD. */
    public static String displayState(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String compact = raw.trim().toUpperCase(Locale.ROOT).replace('-', ' ').replace('_', ' ')
                .replaceAll("\\s+", " ");
        if ("TECH HOLD".equals(compact) || "TECHHOLD".equals(compact.replace(" ", ""))) {
            return "TECH HOLD";
        }
        if ("REMOTE".equals(compact)) {
            return "REMOTE";
        }
        if ("LOCAL".equals(compact)) {
            return "LOCAL";
        }
        return compact;
    }
}
