// PURPOSE: PLC V2 TELEMETRY ingest + numeric SET_CYCLE command payload shape.
package com.biopower.service;

import com.biopower.dto.request.PlcCommandRequest;
import com.biopower.dto.response.PlcCommandResponse;
import com.biopower.model.entity.Device;
import com.biopower.model.entity.DevicePayloadConfig;
import com.biopower.model.entity.Plant;
import com.biopower.model.entity.PlcCommand;
import com.biopower.model.entity.PlcEquipment;
import com.biopower.model.enums.DeviceKind;
import com.biopower.model.enums.DeviceLifecycle;
import com.biopower.model.enums.PlcCommandState;
import com.biopower.mqtt.MqttBrokerProperties;
import com.biopower.mqtt.MqttCommandPublisher;
import com.biopower.plc.PlcSchemaService;
import com.biopower.repository.DevicePayloadConfigRepository;
import com.biopower.repository.DeviceRepository;
import com.biopower.repository.PlantRepository;
import com.biopower.repository.PlcCommandRepository;
import com.biopower.repository.PlcEquipmentRepository;
import com.biopower.security.UserPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PlcV2IngestAndCommandTest {

    @Mock PlantAccessService plantAccessService;
    @Mock PlantRepository plantRepository;
    @Mock DeviceRepository deviceRepository;
    @Mock PlcEquipmentRepository plcEquipmentRepository;
    @Mock PlcCommandRepository plcCommandRepository;
    @Mock MqttCommandPublisher mqttCommandPublisher;
    @Mock MqttBrokerProperties mqttBrokerProperties;
    @Mock DevicePayloadConfigRepository payloadConfigRepository;
    @Mock DevicePayloadConfigService devicePayloadConfigService;
    @Spy ObjectMapper objectMapper = new ObjectMapper();
    @Spy PlcSchemaService plcSchemaService = new PlcSchemaService(new ObjectMapper());

    @InjectMocks
    PlcCommandService commandService;

    @InjectMocks
    PlcIngestService ingestService;

    UUID tenantId;
    UserPrincipal admin;
    Plant plant;
    Device device;

    @BeforeEach
    void setUp() {
        tenantId = UUID.fromString("00000000-0000-4000-8000-000000000003");
        admin = new UserPrincipal(1L, "Admin", "admin@example.com", "x",
                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN")),
                true, List.of(7L), List.of(), tenantId);
        plant = Plant.builder().plantId(7L).plantName("OWC500").plcEnabled(true).build();
        device = Device.builder()
                .id(11L)
                .plantId(7L)
                .tenantId(tenantId)
                .deviceUid("SWARM-HUB-ABCD")
                .deviceName("Hub")
                .deviceKind(DeviceKind.ESP_HUB)
                .lifecycle(DeviceLifecycle.ACTIVE)
                .build();
        lenient().when(plantAccessService.isSuperAdmin(admin)).thenReturn(true);
        lenient().when(plantAccessService.resolveAccessiblePlantIds(admin)).thenReturn(List.of(7L));
    }

    @Test
    void ingestsV2TelemetryPlantSummaryAndTiming() {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("schemaVersion", "2.0");
        root.put("messageType", "TELEMETRY");
        root.put("deviceId", "SWARM-HUB-ABCD");
        root.put("messageId", "t-1");
        ObjectNode plc = root.putObject("plc");
        plc.put("connected", true);
        plc.put("cpuStatus", "RUN");
        plc.put("machineStatus", "RUNNING");
        plc.put("operatingMode", "AUTO");
        plc.put("quality", "GOOD");
        plc.put("emergencyStop", "INACTIVE");
        plc.put("remoteAvailability", "ENABLED");
        ObjectNode timing = root.putObject("timing");
        timing.put("commitState", "IDLE");
        ObjectNode live = timing.putObject("live");
        live.put("mainOn", 1800);
        live.put("mainOff", 60);
        live.put("blowOn", 600);
        live.put("blowOff", 9000);
        ArrayNode equipment = root.putArray("equipment");
        ObjectNode plantItem = equipment.addObject();
        plantItem.put("id", "PLANT");
        plantItem.put("status", "RUNNING");
        plantItem.put("controlMode", "AUTO");
        ObjectNode y0 = equipment.addObject();
        y0.put("id", "y0");
        y0.put("status", "ON");
        y0.put("quality", "GOOD");

        when(deviceRepository.findFirstByDeviceUid("SWARM-HUB-ABCD")).thenReturn(Optional.of(device));
        when(plcEquipmentRepository.findByDeviceIdAndEquipment(eq(11L), any()))
                .thenReturn(Optional.empty());
        when(plcEquipmentRepository.save(any())).thenAnswer(inv -> {
            PlcEquipment row = inv.getArgument(0);
            if (row.getId() == null) {
                row.setId(row.getEquipment().equals("plant") ? 1L : 2L);
            }
            return row;
        });
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ingestService.ingestPayload(device, root, "swarm/v1/devices/SWARM-HUB-ABCD/plc");

        ArgumentCaptor<PlcEquipment> captor = ArgumentCaptor.forClass(PlcEquipment.class);
        verify(plcEquipmentRepository, org.mockito.Mockito.atLeast(2)).save(captor.capture());
        assertTrue(captor.getAllValues().stream().anyMatch(r -> "plant".equals(r.getEquipment())));
        PlcEquipment plantRow = captor.getAllValues().stream()
                .filter(r -> "plant".equals(r.getEquipment()))
                .findFirst()
                .orElseThrow();
        assertEquals("RUNNING", plantRow.getReportedStatus());
        assertNotNull(plantRow.getParameters());
        assertTrue(plantRow.getParameters().has("timing"));
        assertEquals(1800, plantRow.getParameters().get("timing").get("live").get("mainOn").asInt());
    }

    @Test
    void buildsV2TimingCommitCommand() throws Exception {
        ObjectNode schemaJson = objectMapper.createObjectNode();
        schemaJson.put("schemaVersion", 2);
        schemaJson.put("protocolVersion", "2.0");
        ArrayNode equipment = schemaJson.putArray("equipment");
        ObjectNode cycle = equipment.addObject();
        cycle.put("id", "cycle");
        ArrayNode commands = cycle.putArray("commands");
        ObjectNode setCycle = commands.addObject();
        setCycle.put("id", "set_cycle");
        setCycle.put("kind", "timing_commit");
        ObjectNode parameters = setCycle.putObject("parameters");
        putParam(parameters, "mainOn", 150, 18000);
        putParam(parameters, "mainOff", 5, 240);
        putParam(parameters, "blowOn", 100, 18000);
        putParam(parameters, "blowOff", 600, 30000);

        DevicePayloadConfig config = DevicePayloadConfig.builder()
                .id(9L)
                .deviceId(11L)
                .version(3)
                .active(true)
                .schemaJson(schemaJson)
                .build();

        when(plantRepository.findById(7L)).thenReturn(Optional.of(plant));
        when(deviceRepository.findById(11L)).thenReturn(Optional.of(device));
        when(payloadConfigRepository.findFirstByDeviceIdAndActiveTrueOrderByVersionDesc(11L))
                .thenReturn(Optional.of(config));
        when(plcEquipmentRepository.findByDeviceIdAndEquipment(11L, "cycle"))
                .thenReturn(Optional.of(PlcEquipment.builder()
                        .id(5L).tenantId(tenantId).plantId(7L).deviceId(11L)
                        .equipment("cycle").reportedStatus("MONITOR").build()));
        when(plcCommandRepository.save(any())).thenAnswer(inv -> {
            PlcCommand cmd = inv.getArgument(0);
            if (cmd.getId() == null) {
                cmd.setId(88L);
            }
            return cmd;
        });
        when(mqttBrokerProperties.getPlcWriteTopicTemplate())
                .thenReturn("swarm/v1/devices/{deviceUid}/plc/command");
        when(mqttCommandPublisher.publish(any(), any()))
                .thenReturn(new MqttCommandPublisher.Result(true, null));

        PlcCommandRequest request = new PlcCommandRequest();
        request.setPlantId(7L);
        request.setDeviceId(11L);
        request.setEquipment("cycle");
        request.setCommandId("set_cycle");
        request.setStatus("APPLY");
        request.setPayload(Map.of(
                "parameters", Map.of(
                        "mainOn", Map.of("value", 1800),
                        "mainOff", 60,
                        "blowOn", 600,
                        "blowOff", 9000
                )
        ));

        PlcCommandResponse response = commandService.sendCommand(request, admin);
        assertEquals(PlcCommandState.PUBLISHED, response.getCommandState());
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(mqttCommandPublisher).publish(eq("swarm/v1/devices/SWARM-HUB-ABCD/plc/command"), payload.capture());
        JsonNode body = objectMapper.readTree(payload.getValue());
        assertEquals("2.0", body.get("schemaVersion").asText());
        assertEquals("COMMAND", body.get("messageType").asText());
        assertEquals("cycle", body.get("equipmentId").asText());
        assertEquals("set_cycle", body.get("operation").get("id").asText());
        assertEquals(1800, body.get("parameters").get("mainOn").get("value").asInt());
        assertEquals(60, body.get("parameters").get("mainOff").get("value").asInt());
    }

    @Test
    void publishesAuthorityGrantWithoutSchemaOrDiscovery() throws Exception {
        when(plantRepository.findById(7L)).thenReturn(Optional.of(plant));
        when(deviceRepository.findById(11L)).thenReturn(Optional.of(device));
        when(payloadConfigRepository.findFirstByDeviceIdAndActiveTrueOrderByVersionDesc(11L))
                .thenReturn(Optional.empty());
        when(plcEquipmentRepository.findByDeviceIdAndEquipment(11L, "authority"))
                .thenReturn(Optional.empty());
        when(plcEquipmentRepository.save(any())).thenAnswer(inv -> {
            PlcEquipment row = inv.getArgument(0);
            if (row.getId() == null) {
                row.setId(21L);
            }
            return row;
        });
        when(plcCommandRepository.save(any())).thenAnswer(inv -> {
            PlcCommand cmd = inv.getArgument(0);
            if (cmd.getId() == null) {
                cmd.setId(99L);
            }
            return cmd;
        });
        when(mqttBrokerProperties.getPlcWriteTopicTemplate())
                .thenReturn("swarm/v1/devices/{deviceUid}/plc/command");
        when(mqttCommandPublisher.publish(any(), any()))
                .thenReturn(new MqttCommandPublisher.Result(true, null));

        PlcCommandRequest request = new PlcCommandRequest();
        request.setPlantId(7L);
        request.setDeviceId(11L);
        request.setEquipment("authority");
        request.setCommandId("arm");
        request.setPayload(Map.of());

        PlcCommandResponse response = commandService.sendCommand(request, admin);
        assertEquals(PlcCommandState.PUBLISHED, response.getCommandState());
        assertEquals("GRANT", response.getRequestedStatus());
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(mqttCommandPublisher).publish(eq("swarm/v1/devices/SWARM-HUB-ABCD/plc/command"), payload.capture());
        JsonNode body = objectMapper.readTree(payload.getValue());
        assertEquals("2.0", body.get("schemaVersion").asText());
        assertEquals("COMMAND", body.get("messageType").asText());
        assertEquals("authority", body.get("equipmentId").asText());
        assertEquals("grant", body.get("operation").get("id").asText());
        assertEquals("authority", body.get("operation").get("kind").asText());
        assertTrue(body.get("parameters").isObject());
        assertEquals(0, body.get("parameters").size());
        assertFalse(payload.getValue().contains("m100"));
    }

    @Test
    void ingestsTechHoldAuthorityAndSurfacesOnPlantSummary() {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("schemaVersion", "2.0");
        root.put("messageType", "TELEMETRY");
        root.put("deviceId", "SWARM-HUB-ABCD");
        ObjectNode plc = root.putObject("plc");
        plc.put("connected", true);
        plc.put("authority", "TECH HOLD");
        plc.put("armGranted", true);
        plc.put("techHold", true);
        plc.put("remoteAvailability", "ENABLED");
        ArrayNode equipment = root.putArray("equipment");
        ObjectNode plantItem = equipment.addObject();
        plantItem.put("id", "PLANT");
        plantItem.put("status", "STOPPED");
        plantItem.put("authority", "TECH HOLD");
        ObjectNode authItem = equipment.addObject();
        authItem.put("id", "authority");
        authItem.put("status", "TECH HOLD");
        authItem.put("armGranted", true);

        when(deviceRepository.findFirstByDeviceUid("SWARM-HUB-ABCD")).thenReturn(Optional.of(device));
        when(plcEquipmentRepository.findByDeviceIdAndEquipment(eq(11L), any()))
                .thenReturn(Optional.empty());
        when(plcEquipmentRepository.save(any())).thenAnswer(inv -> {
            PlcEquipment row = inv.getArgument(0);
            if (row.getId() == null) {
                row.setId("authority".equals(row.getEquipment()) ? 3L : 1L);
            }
            return row;
        });
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ingestService.ingestPayload(device, root, "swarm/v1/devices/SWARM-HUB-ABCD/plc");

        ArgumentCaptor<PlcEquipment> captor = ArgumentCaptor.forClass(PlcEquipment.class);
        verify(plcEquipmentRepository, org.mockito.Mockito.atLeast(2)).save(captor.capture());
        PlcEquipment authRow = captor.getAllValues().stream()
                .filter(r -> "authority".equals(r.getEquipment()))
                .findFirst()
                .orElseThrow();
        assertEquals("TECH_HOLD", authRow.getReportedStatus());
        PlcEquipment plantRow = captor.getAllValues().stream()
                .filter(r -> "plant".equals(r.getEquipment()))
                .reduce((a, b) -> b)
                .orElseThrow();

        when(plantRepository.findById(7L)).thenReturn(Optional.of(plant));
        when(deviceRepository.findById(11L)).thenReturn(Optional.of(device));
        when(deviceRepository.findByPlantId(7L)).thenReturn(List.of(device));
        when(plcEquipmentRepository.findByPlantIdInOrderByPlantIdAscEquipmentAsc(List.of(7L)))
                .thenReturn(List.of(plantRow, authRow));
        when(payloadConfigRepository.findFirstByDeviceIdAndActiveTrueOrderByVersionDesc(11L))
                .thenReturn(Optional.empty());

        var summary = commandService.plantSummary(admin, 7L);
        assertEquals("TECH HOLD", summary.getAuthority());
        assertEquals(Boolean.TRUE, summary.getArmGranted());
        assertEquals(Boolean.TRUE, summary.getTechHold());
    }

    @Test
    void authorityTelemetryAcksPendingReleaseWithoutMatchingStatusString() {
        PlcEquipment authRow = PlcEquipment.builder()
                .id(3L)
                .tenantId(tenantId)
                .plantId(7L)
                .deviceId(11L)
                .equipment("authority")
                .reportedStatus("REMOTE")
                .pendingStatus("RELEASE")
                .pendingCommandId(55L)
                .build();
        PlcCommand pending = PlcCommand.builder()
                .id(55L)
                .tenantId(tenantId)
                .plantId(7L)
                .deviceId(11L)
                .equipment("authority")
                .requestedStatus("RELEASE")
                .commandState(PlcCommandState.PUBLISHED)
                .messageId("plc-release-pending")
                .build();
        when(deviceRepository.findFirstByDeviceUid("SWARM-HUB-ABCD")).thenReturn(Optional.of(device));
        when(plcEquipmentRepository.findByDeviceIdAndEquipment(11L, "authority"))
                .thenReturn(Optional.of(authRow));
        when(plcCommandRepository.findById(55L)).thenReturn(Optional.of(pending));
        when(plcCommandRepository.findTop20ByDeviceIdAndEquipmentOrderByCreatedAtDesc(11L, "authority"))
                .thenReturn(List.of(pending));
        when(plcEquipmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(plcCommandRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ObjectNode root = objectMapper.createObjectNode();
        root.put("schemaVersion", "2.0");
        root.put("messageType", "TELEMETRY");
        root.put("deviceId", "SWARM-HUB-ABCD");
        ArrayNode equipment = root.putArray("equipment");
        ObjectNode authItem = equipment.addObject();
        authItem.put("id", "authority");
        authItem.put("status", "LOCAL");
        authItem.put("actualState", "LOCAL");

        ingestService.ingestPayload(device, root, "swarm/v1/devices/SWARM-HUB-ABCD/plc");

        assertNull(authRow.getPendingStatus());
        assertEquals(PlcCommandState.ACKNOWLEDGED, pending.getCommandState());
        assertEquals("LOCAL", authRow.getReportedStatus());
    }

    @Test
    void timingCommitUsesDefaultParametersWhenDiscoveryOmitsThem() throws Exception {
        when(plantRepository.findById(7L)).thenReturn(Optional.of(plant));
        when(deviceRepository.findById(11L)).thenReturn(Optional.of(device));
        when(payloadConfigRepository.findFirstByDeviceIdAndActiveTrueOrderByVersionDesc(11L))
                .thenReturn(Optional.empty());
        when(plcEquipmentRepository.findByDeviceIdAndEquipment(11L, "d500_main_on"))
                .thenReturn(Optional.empty());
        when(plcEquipmentRepository.save(any())).thenAnswer(inv -> {
            PlcEquipment row = inv.getArgument(0);
            if (row.getId() == null) {
                row.setId(77L);
            }
            return row;
        });
        when(plcCommandRepository.save(any())).thenAnswer(inv -> {
            PlcCommand cmd = inv.getArgument(0);
            if (cmd.getId() == null) {
                cmd.setId(78L);
            }
            return cmd;
        });
        when(mqttBrokerProperties.getPlcWriteTopicTemplate())
                .thenReturn("swarm/v1/devices/{deviceUid}/plc/command");
        when(mqttCommandPublisher.publish(any(), any()))
                .thenReturn(new MqttCommandPublisher.Result(true, null));

        PlcCommandRequest request = new PlcCommandRequest();
        request.setPlantId(7L);
        request.setDeviceId(11L);
        request.setEquipment("d500_main_on");
        request.setCommandId("set_cycle");
        request.setStatus("APPLY");
        request.setPayload(Map.of(
                "parameters", Map.of(
                        "mainOn", Map.of("value", 1800),
                        "mainOff", 60,
                        "blowOn", 600,
                        "blowOff", 9000
                )
        ));

        PlcCommandResponse response = commandService.sendCommand(request, admin);
        assertEquals(PlcCommandState.PUBLISHED, response.getCommandState());
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(mqttCommandPublisher).publish(eq("swarm/v1/devices/SWARM-HUB-ABCD/plc/command"), payload.capture());
        JsonNode body = objectMapper.readTree(payload.getValue());
        assertEquals("d500_main_on", body.get("equipmentId").asText());
        assertEquals("set_cycle", body.get("operation").get("id").asText());
        assertEquals(1800, body.get("parameters").get("mainOn").get("value").asInt());
        assertTrue(body.get("parameters").has("blowOff"));
    }

    @Test
    void rejectsPhysicalYCoilWrites() {
        ObjectNode schemaJson = objectMapper.createObjectNode();
        schemaJson.put("schemaVersion", 2);
        schemaJson.put("protocolVersion", "2.0");
        ArrayNode equipment = schemaJson.putArray("equipment");
        ObjectNode y0 = equipment.addObject();
        y0.put("id", "y0");
        y0.put("type", "OUTPUT_MONITOR");
        ArrayNode commands = y0.putArray("commands");
        ObjectNode on = commands.addObject();
        on.put("id", "on");
        on.put("kind", "coil");

        DevicePayloadConfig config = DevicePayloadConfig.builder()
                .id(9L)
                .deviceId(11L)
                .version(3)
                .active(true)
                .schemaJson(schemaJson)
                .build();
        when(plantRepository.findById(7L)).thenReturn(Optional.of(plant));
        when(deviceRepository.findById(11L)).thenReturn(Optional.of(device));
        when(payloadConfigRepository.findFirstByDeviceIdAndActiveTrueOrderByVersionDesc(11L))
                .thenReturn(Optional.of(config));

        PlcCommandRequest request = new PlcCommandRequest();
        request.setPlantId(7L);
        request.setDeviceId(11L);
        request.setEquipment("y0");
        request.setCommandId("on");
        assertThrows(com.biopower.exception.BadRequestException.class,
                () -> commandService.sendCommand(request, admin));
        verify(mqttCommandPublisher, never()).publish(any(), any());
    }

    @Test
    void recordsArmTechHoldCommandResult() {
        PlcCommand command = PlcCommand.builder()
                .id(44L)
                .tenantId(tenantId)
                .plantId(7L)
                .deviceId(11L)
                .equipment("authority")
                .requestedStatus("RELEASE")
                .commandState(PlcCommandState.PUBLISHED)
                .messageId("plc-release-1")
                .build();
        PlcEquipment authRow = PlcEquipment.builder()
                .id(3L)
                .tenantId(tenantId)
                .plantId(7L)
                .deviceId(11L)
                .equipment("authority")
                .pendingStatus("RELEASE")
                .pendingCommandId(44L)
                .build();
        when(plcCommandRepository.findByMessageId("plc-release-1")).thenReturn(Optional.of(command));
        when(plcEquipmentRepository.findByDeviceIdAndEquipment(11L, "authority"))
                .thenReturn(Optional.of(authRow));
        when(plcEquipmentRepository.findByDeviceIdAndEquipment(11L, "plant"))
                .thenReturn(Optional.empty());
        when(plcCommandRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(plcEquipmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(deviceRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ObjectNode root = objectMapper.createObjectNode();
        root.put("schemaVersion", "2.0");
        root.put("messageType", "COMMAND_RESULT");
        root.put("inReplyTo", "plc-release-1");
        root.put("equipmentId", "authority");
        root.put("result", "REJECTED");
        ObjectNode error = root.putObject("error");
        error.put("code", "ARM_TECH_HOLD");
        error.put("message", "Release blocked while enclosure tech switch holds REMOTE");

        ingestService.acknowledgeCommandResult(device, root, "swarm/v1/devices/SWARM-HUB-ABCD/response");
        assertEquals(PlcCommandState.REJECTED, command.getCommandState());
        assertTrue(command.getPublishError().contains("ARM_TECH_HOLD"));
        assertEquals("ARM_TECH_HOLD: Release blocked while enclosure tech switch holds REMOTE",
                authRow.getLastCommandError());
    }

    private void putParam(ObjectNode parent, String key, int min, int max) {
        ObjectNode p = parent.putObject(key);
        p.put("dataType", "number");
        p.put("min", min);
        p.put("max", max);
        p.put("required", true);
    }
}
