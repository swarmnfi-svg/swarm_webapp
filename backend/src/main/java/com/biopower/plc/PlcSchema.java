// PURPOSE: Configurable PLC telemetry/command schema stored as JSONB (not hardcoded equipment).
package com.biopower.plc;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PlcSchema {
    private int schemaVersion = 1;
    /** Wire protocol: "1.0" (legacy equipment/status) or "2.0" (DISCOVERY/TELEMETRY/COMMAND). */
    private String protocolVersion = "1.0";
    private List<Equipment> equipment = new ArrayList<>();

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Equipment {
        private String id;
        private String name;
        private String type;
        private String role;
        private List<Field> fields = new ArrayList<>();
        private List<Command> commands = new ArrayList<>();
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Field {
        private String key;
        private String type;
        private String unit;
        private boolean required;
        private Double min;
        private Double max;
        private List<String> values = new ArrayList<>();
        private Object example;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Command {
        private String id;
        private String label;
        /** coil | timing_commit | authority | generic */
        private String kind;
        private Map<String, Object> payload = new LinkedHashMap<>();
        /** Numeric/string parameter definitions for V2 commands (e.g. cycle timings). */
        private Map<String, Parameter> parameters = new LinkedHashMap<>();
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Parameter {
        private String dataType = "number";
        private String unit;
        /** Engineering unit shown in UI (seconds/minutes); raw values go on the wire. */
        private String displayUnit;
        /** Multiply engineering value by this to get PLC raw (e.g. 10 for 100 ms ticks). */
        private Double rawScale;
        private Double min;
        private Double max;
        private boolean required;
        private String label;
    }
}
