// PURPOSE: Allowlisted remote MQTT ops for OWC500 (m100–m107, authority, timing commit).
package com.biopower.plc;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class PlcRemoteControl {

    private static final Pattern REMOTE_COIL = Pattern.compile("^m10[0-7]$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> COIL_OPS = Set.of("pulse", "set", "reset");

    private PlcRemoteControl() {
    }

    public static boolean isRemoteCoil(String equipment) {
        return equipment != null && REMOTE_COIL.matcher(equipment.trim()).matches();
    }

    public static boolean isWritableEquipment(String equipment, String type) {
        if (PlcAuthority.isAuthorityEquipment(equipment)) {
            return true;
        }
        if (isRemoteCoil(equipment)) {
            return true;
        }
        if (type != null && ("TIMING".equalsIgnoreCase(type) || "AUTHORITY".equalsIgnoreCase(type))) {
            return true;
        }
        return false;
    }

    public static boolean isPhysicalOutputMonitor(String equipment, String type) {
        if (equipment == null) {
            return false;
        }
        String id = equipment.trim().toLowerCase(Locale.ROOT);
        if (id.matches("^y\\d+$") || id.startsWith("y")) {
            return true;
        }
        return type != null && "OUTPUT_MONITOR".equalsIgnoreCase(type);
    }

    public static boolean isAllowlistedCommand(String equipment, String commandId, String kind) {
        if (PlcAuthority.isAuthorityEquipment(equipment)
                || PlcAuthority.KIND.equalsIgnoreCase(kind)) {
            return PlcAuthority.isGrantOrRelease(commandId);
        }
        if ("timing_commit".equalsIgnoreCase(kind)) {
            return true;
        }
        if (!isRemoteCoil(equipment)) {
            return false;
        }
        String op = commandId == null ? "" : commandId.trim().toLowerCase(Locale.ROOT);
        return COIL_OPS.contains(op);
    }

    /** Default OWC500 timing_commit parameter defs when DISCOVERY/schema omit them. */
    public static Map<String, PlcSchema.Parameter> defaultTimingParameters() {
        Map<String, PlcSchema.Parameter> out = new LinkedHashMap<>();
        out.put("mainOn", param("number", "100ms", "s", 10.0, 150.0, 18000.0, "Main ON"));
        out.put("mainOff", param("number", "min", "min", 1.0, 5.0, 240.0, "Main OFF"));
        out.put("blowOn", param("number", "100ms", "s", 10.0, 100.0, 18000.0, "Blower ON"));
        out.put("blowOff", param("number", "100ms", "s", 10.0, 600.0, 30000.0, "Blower OFF"));
        return out;
    }

    public static Map<String, Object> defaultTimingParametersAsMaps() {
        Map<String, Object> out = new LinkedHashMap<>();
        defaultTimingParameters().forEach((key, value) -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("dataType", value.getDataType());
            map.put("unit", value.getUnit());
            map.put("displayUnit", value.getDisplayUnit());
            map.put("rawScale", value.getRawScale());
            map.put("min", value.getMin());
            map.put("max", value.getMax());
            map.put("required", value.isRequired());
            map.put("label", value.getLabel());
            out.put(key, map);
        });
        return out;
    }

    private static PlcSchema.Parameter param(String dataType, String unit, String displayUnit,
                                            Double rawScale, Double min, Double max, String label) {
        PlcSchema.Parameter p = new PlcSchema.Parameter();
        p.setDataType(dataType);
        p.setUnit(unit);
        p.setDisplayUnit(displayUnit);
        p.setRawScale(rawScale);
        p.setMin(min);
        p.setMax(max);
        p.setRequired(true);
        p.setLabel(label);
        return p;
    }

    /** Grant expects REMOTE/TECH HOLD; release expects LOCAL. */
    public static boolean authorityMatchesPending(String pendingStatus, String reportedAuthority) {
        String pending = pendingStatus == null ? "" : pendingStatus.trim().toUpperCase(Locale.ROOT);
        String authority = PlcAuthority.displayState(reportedAuthority);
        if (authority == null) {
            return false;
        }
        if ("GRANT".equals(pending) || "ARM".equals(pending)) {
            return "REMOTE".equals(authority) || "TECH HOLD".equals(authority);
        }
        if ("RELEASE".equals(pending) || "DISARM".equals(pending)) {
            return "LOCAL".equals(authority);
        }
        return false;
    }
}
