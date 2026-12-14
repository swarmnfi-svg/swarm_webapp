// PURPOSE: Numeric timing parameter schema validation for PLC V2 cycle commits.
package com.biopower.plc;

import com.biopower.exception.BadRequestException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PlcSchemaNumericCommandTest {

    PlcSchemaService service;

    @BeforeEach
    void setUp() {
        service = new PlcSchemaService(new ObjectMapper());
    }

    @Test
    void acceptsTimingParametersWithinRange() {
        PlcSchema schema = timingSchema();
        PlcSchema.Command cmd = schema.getEquipment().get(0).getCommands().get(0);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("mainOn", Map.of("value", 1800));
        params.put("mainOff", 60);
        params.put("blowOn", 600);
        params.put("blowOff", Map.of("value", 9000));
        assertDoesNotThrow(() -> service.validateCommandParameters(cmd, params));
    }

    @Test
    void rejectsOutOfRangeTiming() {
        PlcSchema schema = timingSchema();
        PlcSchema.Command cmd = schema.getEquipment().get(0).getCommands().get(0);
        Map<String, Object> params = Map.of(
                "mainOn", 10,
                "mainOff", 60,
                "blowOn", 600,
                "blowOff", 9000
        );
        assertThrows(BadRequestException.class, () -> service.validateCommandParameters(cmd, params));
    }

    @Test
    void parsesProtocolV2Flag() {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode root = mapper.createObjectNode();
        root.put("schemaVersion", 2);
        root.put("protocolVersion", "2.0");
        root.putArray("equipment");
        PlcSchema schema = service.parse(root);
        assertTrue(service.isProtocolV2(schema));
    }

    private PlcSchema timingSchema() {
        PlcSchema schema = new PlcSchema();
        schema.setSchemaVersion(2);
        schema.setProtocolVersion("2.0");
        PlcSchema.Equipment eq = new PlcSchema.Equipment();
        eq.setId("cycle");
        PlcSchema.Command cmd = new PlcSchema.Command();
        cmd.setId("set_cycle");
        cmd.setKind("timing_commit");
        Map<String, PlcSchema.Parameter> parameters = new LinkedHashMap<>();
        parameters.put("mainOn", param(150, 18000));
        parameters.put("mainOff", param(5, 240));
        parameters.put("blowOn", param(100, 18000));
        parameters.put("blowOff", param(600, 30000));
        cmd.setParameters(parameters);
        eq.setCommands(List.of(cmd));
        schema.setEquipment(List.of(eq));
        service.validateDefinition(schema);
        return schema;
    }

    private PlcSchema.Parameter param(double min, double max) {
        PlcSchema.Parameter p = new PlcSchema.Parameter();
        p.setDataType("number");
        p.setMin(min);
        p.setMax(max);
        p.setRequired(true);
        return p;
    }
}
