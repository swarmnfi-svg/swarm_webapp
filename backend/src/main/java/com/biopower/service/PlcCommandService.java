// PURPOSE: Super Admin PLC writes reuse the existing MQTT broker and envelope fields.
package com.biopower.service;

import com.biopower.dto.request.PlcCommandRequest;
import com.biopower.dto.response.PlcCommandResponse;
import com.biopower.dto.response.PlcEquipmentResponse;
import com.biopower.dto.response.PlcPlantSummaryResponse;
import com.biopower.exception.BadRequestException;
import com.biopower.exception.ResourceNotFoundException;
import com.biopower.model.entity.Device;
import com.biopower.model.entity.DevicePayloadConfig;
import com.biopower.model.entity.Plant;
import com.biopower.model.entity.PlcCommand;
import com.biopower.model.entity.PlcEquipment;
import com.biopower.model.enums.DeviceCapability;
import com.biopower.model.enums.DeviceKind;
import com.biopower.model.enums.PlcCommandState;
import com.biopower.mqtt.MqttBrokerProperties;
import com.biopower.mqtt.MqttCommandPublisher;
import com.biopower.plc.PlcAuthority;
import com.biopower.plc.PlcRemoteControl;
import com.biopower.plc.PlcSchema;
import com.biopower.plc.PlcSchemaService;
import com.biopower.repository.DevicePayloadConfigRepository;
import com.biopower.repository.DeviceRepository;
import com.biopower.repository.PlantRepository;
import com.biopower.repository.PlcCommandRepository;
import com.biopower.repository.PlcEquipmentRepository;
import com.biopower.security.UserPrincipal;
import com.biopower.util.PlcPayloadFields;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class PlcCommandService {

    private final PlantAccessService plantAccessService;
    private final PlantRepository plantRepository;
    private final DeviceRepository deviceRepository;
    private final PlcEquipmentRepository plcEquipmentRepository;
    private final PlcCommandRepository plcCommandRepository;
    private final MqttCommandPublisher mqttCommandPublisher;
    private final MqttBrokerProperties mqttBrokerProperties;
    private final DevicePayloadConfigRepository payloadConfigRepository;
    private final PlcSchemaService plcSchemaService;
    private final DevicePayloadConfigService devicePayloadConfigService;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public List<PlcEquipmentResponse> listEquipment(UserPrincipal principal, Long plantId) {
        assertSuperAdmin(principal);
        List<Long> accessible = plantAccessService.resolveAccessiblePlantIds(principal);
        List<Long> plantIds = plantId == null ? accessible
                : (accessible.contains(plantId) ? List.of(plantId) : List.of());
        if (plantIds.isEmpty()) {
            return List.of();
        }
        java.util.LinkedHashMap<String, PlcEquipmentResponse> byKey = new java.util.LinkedHashMap<>();
        plcEquipmentRepository.findByPlantIdInOrderByPlantIdAscEquipmentAsc(plantIds).stream()
                .filter(row -> plantIsPlcEnabled(row.getPlantId()))
                .map(this::toEquipmentResponse)
                .forEach(row -> byKey.put(row.getDeviceId() + ":" + row.getEquipment(), row));
        for (Long id : plantIds) {
            if (!plantIsPlcEnabled(id)) {
                continue;
            }
            for (Device device : deviceRepository.findByPlantId(id)) {
                if (DeviceCapability.of(device.getDeviceKind()) != DeviceCapability.PLC
                        && device.getDeviceKind() != DeviceKind.ESP_HUB) {
                    continue;
                }
                DevicePayloadConfig config = payloadConfigRepository
                        .findFirstByDeviceIdAndActiveTrueOrderByVersionDesc(device.getId())
                        .orElse(null);
                if (config != null) {
                    PlcSchema schema = plcSchemaService.parse(config.getSchemaJson());
                    if (schema.getEquipment() != null) {
                        for (PlcSchema.Equipment eq : schema.getEquipment()) {
                            String key = device.getId() + ":" + eq.getId();
                            if (!byKey.containsKey(key)) {
                                byKey.put(key, toEquipmentResponse(PlcEquipment.builder()
                                        .tenantId(device.getTenantId())
                                        .plantId(device.getPlantId())
                                        .deviceId(device.getId())
                                        .equipment(eq.getId())
                                        .configVersion(config.getVersion())
                                        .build()));
                            }
                        }
                    }
                }
                String authKey = device.getId() + ":" + PlcAuthority.EQUIPMENT_ID;
                if (!byKey.containsKey(authKey)) {
                    byKey.put(authKey, toEquipmentResponse(PlcEquipment.builder()
                            .tenantId(device.getTenantId())
                            .plantId(device.getPlantId())
                            .deviceId(device.getId())
                            .equipment(PlcAuthority.EQUIPMENT_ID)
                            .configVersion(config == null ? null : config.getVersion())
                            .build()));
                }
            }
        }
        return List.copyOf(byKey.values());
    }

    @Transactional(readOnly = true)
    public PlcPlantSummaryResponse plantSummary(UserPrincipal principal, Long plantId) {
        assertSuperAdmin(principal);
        plantAccessService.assertCanAccessPlant(principal, plantId);
        Plant plant = plantRepository.findById(plantId)
                .orElseThrow(() -> new ResourceNotFoundException("Plant not found: " + plantId));
        if (!plant.isPlcEnabled()) {
            throw new AccessDeniedException("PLC is disabled for this plant");
        }
        List<PlcEquipmentResponse> equipment = listEquipment(principal, plantId);
        PlcEquipmentResponse plantRow = equipment.stream()
                .filter(row -> PlcIngestService.PLANT_EQUIPMENT_ID.equalsIgnoreCase(row.getEquipment()))
                .findFirst()
                .orElse(null);
        Device hub = deviceRepository.findByPlantId(plantId).stream()
                .filter(d -> DeviceCapability.of(d.getDeviceKind()) == DeviceCapability.PLC
                        || d.getDeviceKind() == DeviceKind.ESP_HUB)
                .findFirst()
                .orElse(null);
        if (plantRow == null && hub != null) {
            plantRow = equipment.stream()
                    .filter(row -> hub.getId().equals(row.getDeviceId()))
                    .findFirst()
                    .orElse(null);
        }
        JsonNode params = plantRow == null ? null : plantRow.getParameters();
        JsonNode plc = params != null && params.has("plc") ? params.get("plc") : params;
        JsonNode timing = params != null && params.has("timing") ? params.get("timing") : null;

        String machine = firstText(plc, "machineStatus", plantRow == null ? null : plantRow.getReportedStatus());
        String mode = firstText(plc, "operatingMode", text(params, "controlMode"));
        String cpu = firstText(plc, "cpuStatus");
        String quality = firstText(plc, "quality", text(params, "quality"));
        String eStop = firstText(plc, "emergencyStop", text(params, "emergencyStop"));
        String remote = firstText(plc, "remoteAvailability", text(params, "remoteAvailability"));
        PlcEquipmentResponse authorityRow = equipment.stream()
                .filter(row -> PlcAuthority.isAuthorityEquipment(row.getEquipment()))
                .findFirst()
                .orElse(null);
        String authority = PlcAuthority.displayState(firstText(plc, "authority"));
        if (authority == null) {
            authority = PlcAuthority.displayState(text(params, "authority"));
        }
        if (authority == null && authorityRow != null) {
            authority = PlcAuthority.displayState(authorityRow.getReportedStatus());
        }
        Boolean armGranted = firstBoolean(plc, "armGranted");
        Boolean techHold = firstBoolean(plc, "techHold");
        Boolean armed = firstBoolean(plc, "armed");
        Boolean remoteControlEnabled = firstBoolean(plc, "remoteControlEnabled");
        boolean connected = plc != null && plc.has("connected")
                ? plc.get("connected").asBoolean(false)
                : (plantRow != null && plantRow.getReportedAt() != null);

        List<Map<String, Object>> cycleOps = collectCycleOperations(hub, equipment);
        reconcileStaleAuthorityCommands(hub, authority);

        String fault = equipment.stream()
                .filter(row -> row.getEquipment() != null && (
                        row.getEquipment().contains("fault")
                                || "m0".equalsIgnoreCase(row.getEquipment())
                                || "y22".equalsIgnoreCase(row.getEquipment())))
                .map(PlcEquipmentResponse::getReportedStatus)
                .findFirst()
                .orElse("UNKNOWN");
        String mpcb = equipment.stream()
                .filter(row -> row.getEquipment() != null && (
                        "x20".equalsIgnoreCase(row.getEquipment())
                                || row.getEquipment().contains("mpcb")))
                .map(PlcEquipmentResponse::getReportedStatus)
                .findFirst()
                .orElse("UNKNOWN");

        return PlcPlantSummaryResponse.builder()
                .plantId(plantId)
                .plantName(plant.getPlantName())
                .deviceId(hub == null ? (plantRow == null ? null : plantRow.getDeviceId()) : hub.getId())
                .deviceUid(hub == null ? (plantRow == null ? null : plantRow.getDeviceUid()) : hub.getDeviceUid())
                .deviceName(hub == null ? (plantRow == null ? null : plantRow.getDeviceName()) : hub.getDeviceName())
                .plcEnabled(true)
                .plcCommunication(connected ? "UP" : "DOWN")
                .cpuStatus(cpu == null ? "UNKNOWN" : cpu.toUpperCase(Locale.ROOT))
                .automaticCycleActive("RUNNING".equalsIgnoreCase(machine)
                        || equipment.stream().anyMatch(row ->
                        "y5".equalsIgnoreCase(row.getEquipment()) && "ON".equalsIgnoreCase(row.getReportedStatus()))
                        || equipment.stream().anyMatch(row ->
                        "m1".equalsIgnoreCase(row.getEquipment()) && "ON".equalsIgnoreCase(row.getReportedStatus())))
                .operatingMode(mode == null ? "UNKNOWN" : mode.toUpperCase(Locale.ROOT))
                .machineStatus(machine == null ? "UNKNOWN" : machine.toUpperCase(Locale.ROOT))
                .faultStatus(fault)
                .mpcbStatus(mpcb)
                .eStopStatus(eStop == null ? "UNKNOWN" : eStop.toUpperCase(Locale.ROOT))
                .dataQuality(quality == null ? "UNKNOWN" : quality.toUpperCase(Locale.ROOT))
                .lastUpdate(plantRow == null ? null : plantRow.getReportedAt())
                .localControlAvailability("AVAILABLE")
                .cloudControlAvailability(remote == null ? "UNKNOWN" : remote.toUpperCase(Locale.ROOT))
                .remoteAvailability(remote == null ? "UNKNOWN" : remote.toUpperCase(Locale.ROOT))
                .authority(authority == null ? "UNKNOWN" : authority)
                .armGranted(armGranted)
                .techHold(techHold)
                .armed(armed)
                .remoteControlEnabled(remoteControlEnabled)
                .timing(timing)
                .equipment(equipment)
                .cycleOperations(cycleOps)
                .build();
    }

    @Transactional(readOnly = true)
    public List<PlcCommandResponse> listCommands(UserPrincipal principal, Long plantId, Long deviceId, int limit) {
        assertSuperAdmin(principal);
        if (plantId == null && deviceId == null) {
            throw new BadRequestException("plantId or deviceId is required");
        }
        int capped = Math.min(Math.max(limit, 1), 200);
        List<PlcCommand> rows;
        if (deviceId != null) {
            Device device = deviceRepository.findById(deviceId)
                    .orElseThrow(() -> new ResourceNotFoundException("Device not found: " + deviceId));
            plantAccessService.assertCanAccessDevice(principal, device);
            if (plantId != null && !plantId.equals(device.getPlantId())) {
                throw new AccessDeniedException("Device does not belong to this plant");
            }
            rows = plcCommandRepository.findByDeviceIdOrderByCreatedAtDesc(deviceId).stream()
                    .limit(capped)
                    .toList();
        } else {
            plantAccessService.assertCanAccessPlant(principal, plantId);
            rows = plcCommandRepository.findByPlantIdOrderByCreatedAtDesc(plantId).stream()
                    .limit(capped)
                    .toList();
        }
        return rows.stream().map(this::toCommandResponse).toList();
    }

    @Transactional
    public PlcCommandResponse sendCommand(PlcCommandRequest request, UserPrincipal principal) {
        assertSuperAdmin(principal);
        plantAccessService.assertCanAccessPlant(principal, request.getPlantId());
        Plant plant = plantRepository.findById(request.getPlantId())
                .orElseThrow(() -> new ResourceNotFoundException("Plant not found: " + request.getPlantId()));
        if (!plant.isPlcEnabled()) {
            throw new AccessDeniedException("PLC is disabled for this plant");
        }
        Device device = deviceRepository.findById(request.getDeviceId())
                .orElseThrow(() -> new ResourceNotFoundException("Device not found: " + request.getDeviceId()));
        plantAccessService.assertCanAccessDevice(principal, device);
        if (!device.getPlantId().equals(plant.getPlantId())) {
            throw new AccessDeniedException("Device does not belong to this plant");
        }
        if (principal.getCompanyId() != null && device.getTenantId() != null
                && !principal.getCompanyId().equals(device.getTenantId())) {
            throw new AccessDeniedException("You do not have access to this device");
        }
        assertPlcControlAllowed(device);
        String equipment = PlcPayloadFields.normalizeEquipment(request.getEquipment());
        DevicePayloadConfig config = payloadConfigRepository
                .findFirstByDeviceIdAndActiveTrueOrderByVersionDesc(device.getId())
                .orElse(null);
        PlcSchema schema = config == null ? null : plcSchemaService.parse(config.getSchemaJson());
        String status;
        String commandId = request.getCommandId();
        PlcSchema.Command defined = null;
        Map<String, Object> commandParams = extractCommandParameters(request.getPayload());
        boolean authorityOp = PlcAuthority.isAuthorityEquipment(equipment);
        if (authorityOp) {
            if (commandId == null || commandId.isBlank()) {
                commandId = request.getStatus();
            }
            commandId = PlcAuthority.canonicalizeOperation(commandId);
            if (!PlcAuthority.isGrantOrRelease(commandId)) {
                throw new BadRequestException("Authority operation must be grant or release (aliases arm / disarm)");
            }
            if (schema != null && plcSchemaService.findEquipment(schema, equipment) != null) {
                defined = plcSchemaService.requireCommand(schema, equipment, commandId);
            } else {
                defined = PlcAuthority.syntheticCommand(commandId);
            }
            status = PlcPayloadFields.normalizeStatus(commandId);
        } else {
            if (commandId == null || commandId.isBlank()) {
                commandId = request.getStatus();
            }
            if (commandId == null || commandId.isBlank()) {
                throw new BadRequestException("commandId is required for PLC commands");
            }
            commandId = commandId.trim().toLowerCase(Locale.ROOT);
            PlcSchema.Equipment eqDef = schema == null ? null : plcSchemaService.findEquipment(schema, equipment);
            String type = eqDef == null ? null : eqDef.getType();
            if (eqDef != null) {
                try {
                    defined = plcSchemaService.requireCommand(schema, equipment, commandId);
                } catch (BadRequestException ex) {
                    defined = null;
                }
            }
            boolean timingRequest = (defined != null && "timing_commit".equalsIgnoreCase(defined.getKind()))
                    || !commandParams.isEmpty()
                    || "set_cycle".equals(commandId)
                    || "timing_commit".equalsIgnoreCase(commandId);
            if (defined == null && timingRequest) {
                defined = new PlcSchema.Command();
                defined.setId(commandId);
                defined.setKind("timing_commit");
                defined.setLabel("Commit cycle timings");
                defined.setPayload(Map.of());
                defined.setParameters(PlcRemoteControl.defaultTimingParameters());
            }
            if (defined != null && "timing_commit".equalsIgnoreCase(defined.getKind())
                    && (defined.getParameters() == null || defined.getParameters().isEmpty())) {
                defined.setParameters(PlcRemoteControl.defaultTimingParameters());
            }
            String kind = defined == null ? null : defined.getKind();
            if (PlcRemoteControl.isPhysicalOutputMonitor(equipment, type)) {
                throw new BadRequestException(
                        "Physical Y coils / OUTPUT_MONITOR points are monitor-only. "
                                + "Use m100–m107 (pulse/set/reset), authority grant/release, or timing commit.");
            }
            if (PlcRemoteControl.isRemoteCoil(equipment)
                    && !PlcRemoteControl.isAllowlistedCommand(equipment, commandId, kind)
                    && !timingRequest) {
                throw new BadRequestException(
                        "Unknown or unmapped remote operation '" + commandId + "' for " + equipment
                                + ". Hub ops must advertise pulse/set/reset (lowercase on MQTT).");
            }
            if (defined != null && defined.getParameters() != null && !defined.getParameters().isEmpty()) {
                if (commandParams.isEmpty()) {
                    throw new BadRequestException(
                            "Timing commit requires parameters mainOn/mainOff/blowOn/blowOff (raw PLC values).");
                }
                plcSchemaService.validateCommandParameters(defined, commandParams);
            }
            status = PlcPayloadFields.normalizeStatus(
                    request.getStatus() != null && !request.getStatus().isBlank()
                            ? request.getStatus()
                            : (defined != null && defined.getParameters() != null && !defined.getParameters().isEmpty()
                            ? "APPLY"
                            : commandId));
            if (defined != null && defined.getPayload() != null && defined.getPayload().containsKey("status")
                    && defined.getPayload().get("status") != null
                    && (defined.getParameters() == null || defined.getParameters().isEmpty())) {
                status = PlcPayloadFields.normalizeStatus(String.valueOf(defined.getPayload().get("status")));
            }
        }

        boolean timingOp = defined != null && "timing_commit".equalsIgnoreCase(defined.getKind());
        PlcEquipment row = plcEquipmentRepository.findByDeviceIdAndEquipment(device.getId(), equipment)
                .orElseGet(() -> {
                    boolean known = authorityOp || timingOp || PlcRemoteControl.isRemoteCoil(equipment)
                            || (schema != null && plcSchemaService.findEquipment(schema, equipment) != null);
                    if (!known) {
                        throw new BadRequestException(
                                "Unknown equipment '" + equipment + "'. Configure it in the PLC schema or wait for DISCOVERY.");
                    }
                    return PlcEquipment.builder()
                            .tenantId(device.getTenantId())
                            .plantId(device.getPlantId())
                            .deviceId(device.getId())
                            .equipment(equipment)
                            .build();
                });

        String messageId = "plc-" + UUID.randomUUID();
        String topic = PlcIngestService.writeTopic(
                mqttBrokerProperties.getPlcWriteTopicTemplate(),
                device.getTenantId(),
                device.getPlantId(),
                device.getDeviceUid());
        boolean useV2 = shouldUseProtocolV2(schema, defined, commandParams, request.getPayload(), equipment);
        String payload = useV2
                ? buildV2Payload(device, equipment, status, messageId, commandId, defined, commandParams, request.getPayload(), config)
                : buildPayload(device, equipment, status, messageId, commandId, request.getPayload(), schema, config);
        String excerpt = payload.length() > 512 ? payload.substring(0, 512) : payload;

        PlcCommand command = plcCommandRepository.save(PlcCommand.builder()
                .tenantId(device.getTenantId())
                .plantId(device.getPlantId())
                .deviceId(device.getId())
                .equipment(equipment)
                .requestedStatus(status)
                .commandState(PlcCommandState.SUBMITTED)
                .messageId(messageId)
                .writeTopic(topic)
                .payloadExcerpt(excerpt)
                .requestedBy(principal.getId())
                .build());

        row.setPendingStatus(status);
        row.setPendingCommandId(command.getId());
        row.setPendingSince(LocalDateTime.now());
        row.setLastCommandError(null);
        plcEquipmentRepository.save(row);

        MqttCommandPublisher.Result publish = mqttCommandPublisher.publish(topic, payload);
        if (publish.published()) {
            command.setCommandState(PlcCommandState.PUBLISHED);
            command.setPublishedAt(LocalDateTime.now());
            command.setPublishError(null);
        } else {
            command.setCommandState(PlcCommandState.PUBLISH_FAILED);
            command.setPublishError(trimError(publish.error()));
            row.setLastCommandError(trimError(publish.error()));
            plcEquipmentRepository.save(row);
        }
        plcCommandRepository.save(command);
        try {
            devicePayloadConfigService.log(device, "OUT", topic, objectMapper.readTree(payload),
                    publish.published(), publish.error(), config == null ? null : config.getVersion());
        } catch (Exception ignored) {
            // Diagnostic log must not fail the command.
        }

        return PlcCommandResponse.builder()
                .commandId(command.getId())
                .equipmentId(row.getId())
                .plantId(device.getPlantId())
                .deviceId(device.getId())
                .deviceUid(device.getDeviceUid())
                .equipment(equipment)
                .requestedStatus(status)
                .reportedStatus(row.getReportedStatus())
                .commandState(command.getCommandState())
                .messageId(messageId)
                .writeTopic(topic)
                .published(publish.published())
                .publishError(command.getPublishError())
                .createdAt(command.getCreatedAt())
                .build();
    }

    private boolean shouldUseProtocolV2(PlcSchema schema, PlcSchema.Command defined,
                                        Map<String, Object> commandParams, Map<String, Object> extra,
                                        String equipment) {
        if (PlcAuthority.isAuthorityEquipment(equipment)
                || (defined != null && PlcAuthority.KIND.equalsIgnoreCase(defined.getKind()))) {
            return true;
        }
        if (plcSchemaService.isProtocolV2(schema)) {
            return true;
        }
        if (defined != null && defined.getParameters() != null && !defined.getParameters().isEmpty()) {
            return true;
        }
        if (defined != null && "timing_commit".equalsIgnoreCase(defined.getKind())) {
            return true;
        }
        if (!commandParams.isEmpty()) {
            return true;
        }
        if (extra != null && ("2.0".equals(String.valueOf(extra.get("schemaVersion")))
                || "COMMAND".equalsIgnoreCase(String.valueOf(extra.get("messageType"))))) {
            return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> extractCommandParameters(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return Map.of();
        }
        Object nested = payload.get("parameters");
        if (nested instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : payload.entrySet()) {
            String key = entry.getKey();
            if (List.of("status", "schemaVersion", "messageType", "equipmentId", "operation",
                    "commandId", "deviceId", "plantId", "tenantId", "messageId", "timestamp").contains(key)) {
                continue;
            }
            out.put(key, entry.getValue());
        }
        return out;
    }

    private String buildV2Payload(Device device, String equipment, String status, String messageId,
                                  String commandId, PlcSchema.Command defined,
                                  Map<String, Object> commandParams, Map<String, Object> extra,
                                  DevicePayloadConfig config) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("schemaVersion", "2.0");
        root.put("messageType", "COMMAND");
        root.put("deviceId", device.getDeviceUid());
        root.put("plantId", device.getPlantId());
        if (device.getTenantId() != null) {
            root.put("tenantId", device.getTenantId().toString());
        }
        root.put("messageId", messageId);
        root.put("timestamp", DateTimeFormatter.ISO_INSTANT.format(java.time.Instant.now().atOffset(ZoneOffset.UTC)));
        root.put("equipmentId", equipment);
        // Legacy fields retained for older backends/hubs that still key on equipment/status.
        root.put("equipment", equipment);
        root.put("status", status);
        if (commandId != null && !commandId.isBlank()) {
            String operationId = PlcAuthority.isAuthorityEquipment(equipment)
                    ? PlcAuthority.canonicalizeOperation(commandId)
                    : commandId.trim().toLowerCase(Locale.ROOT);
            root.put("commandId", operationId);
            ObjectNode operation = root.putObject("operation");
            operation.put("id", operationId);
            if (defined != null && defined.getLabel() != null) {
                operation.put("label", defined.getLabel());
            }
            String kind = defined != null ? defined.getKind() : null;
            if (kind == null && PlcAuthority.isAuthorityEquipment(equipment)) {
                kind = PlcAuthority.KIND;
            }
            if (kind != null) {
                operation.put("kind", kind);
            }
        }
        ObjectNode parametersNode = root.putObject("parameters");
        boolean timingCommit = defined != null && "timing_commit".equalsIgnoreCase(defined.getKind());
        Map<String, PlcSchema.Parameter> defs;
        if (defined != null && defined.getParameters() != null && !defined.getParameters().isEmpty()) {
            defs = defined.getParameters();
        } else if (timingCommit) {
            defs = PlcRemoteControl.defaultTimingParameters();
        } else {
            defs = Map.of();
        }
        if (!defs.isEmpty()) {
            for (Map.Entry<String, PlcSchema.Parameter> entry : defs.entrySet()) {
                Object raw = commandParams.get(entry.getKey());
                Double number = PlcSchemaService.toNumber(raw);
                if (number == null) {
                    continue;
                }
                ObjectNode param = parametersNode.putObject(entry.getKey());
                if (number == Math.rint(number) && !Double.isInfinite(number)) {
                    param.put("value", number.longValue());
                } else {
                    param.put("value", number);
                }
                if (entry.getValue().getDataType() != null) {
                    param.put("dataType", entry.getValue().getDataType());
                }
                if (entry.getValue().getUnit() != null) {
                    param.put("unit", entry.getValue().getUnit());
                }
            }
        } else {
            commandParams.forEach((key, value) -> {
                Double number = PlcSchemaService.toNumber(value);
                if (number != null) {
                    ObjectNode param = parametersNode.putObject(key);
                    if (number == Math.rint(number) && !Double.isInfinite(number)) {
                        param.put("value", number.longValue());
                    } else {
                        param.put("value", number);
                    }
                    param.put("dataType", "number");
                } else {
                    parametersNode.set(key, objectMapper.valueToTree(value));
                }
            });
        }
        if (defined != null && defined.getPayload() != null) {
            defined.getPayload().forEach((key, value) -> {
                if (!"status".equals(key) || parametersNode.isEmpty()) {
                    root.set(key, objectMapper.valueToTree(value));
                }
            });
        }
        if (extra != null) {
            extra.forEach((key, value) -> {
                if ("parameters".equals(key) || "operation".equals(key) || "schemaVersion".equals(key)
                        || "messageType".equals(key)) {
                    return;
                }
                root.set(key, objectMapper.valueToTree(value));
            });
        }
        return root.toString();
    }

    private String buildPayload(Device device, String equipment, String status, String messageId,
                                String commandId, java.util.Map<String, Object> extra, PlcSchema schema,
                                DevicePayloadConfig config) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("schemaVersion", config == null ? "1.0" : String.valueOf(config.getVersion()));
        root.put("deviceId", device.getDeviceUid());
        root.put("plantId", device.getPlantId());
        if (device.getTenantId() != null) {
            root.put("tenantId", device.getTenantId().toString());
        }
        root.put("messageId", messageId);
        root.put("timestamp", DateTimeFormatter.ISO_INSTANT.format(java.time.Instant.now().atOffset(ZoneOffset.UTC)));
        root.put("equipment", equipment);
        root.put("status", status);
        if (commandId != null && !commandId.isBlank()) {
            root.put("commandId", commandId);
        }
        if (schema != null) {
            PlcSchema.Command defined = plcSchemaService.findEquipment(schema, equipment) == null
                    ? null
                    : plcSchemaService.findEquipment(schema, equipment).getCommands().stream()
                    .filter(c -> commandId != null && commandId.equalsIgnoreCase(c.getId()))
                    .findFirst()
                    .orElse(null);
            if (defined != null && defined.getPayload() != null) {
                defined.getPayload().forEach((key, value) -> root.set(key, objectMapper.valueToTree(value)));
            }
        }
        if (extra != null) {
            extra.forEach((key, value) -> root.set(key, objectMapper.valueToTree(value)));
        }
        return root.toString();
    }

    private void assertPlcControlAllowed(Device device) {
        DeviceKind kind = device.getDeviceKind();
        if (kind == DeviceKind.IOT || kind == DeviceKind.MQTT_GATEWAY || kind == DeviceKind.REST_GATEWAY
                || kind == DeviceKind.MANUAL) {
            throw new AccessDeniedException("IoT devices do not support PLC control commands");
        }
        if (DeviceCapability.of(kind) != DeviceCapability.PLC && kind != DeviceKind.ESP_HUB) {
            throw new AccessDeniedException("Device is not registered for PLC control");
        }
    }

    private boolean plantIsPlcEnabled(Long plantId) {
        return plantRepository.findById(plantId).map(Plant::isPlcEnabled).orElse(false);
    }

    private PlcEquipmentResponse toEquipmentResponse(PlcEquipment row) {
        Plant plant = plantRepository.findById(row.getPlantId()).orElse(null);
        Device device = deviceRepository.findById(row.getDeviceId()).orElse(null);
        DevicePayloadConfig config = device == null ? null
                : payloadConfigRepository.findFirstByDeviceIdAndActiveTrueOrderByVersionDesc(device.getId()).orElse(null);
        PlcSchema schema = config == null ? null : plcSchemaService.parse(config.getSchemaJson());
        PlcSchema.Equipment def = schema == null ? null : plcSchemaService.findEquipment(schema, row.getEquipment());
        java.util.List<java.util.Map<String, Object>> commands = java.util.List.of();
        if (def != null && def.getCommands() != null) {
            commands = def.getCommands().stream().map(cmd -> {
                java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
                map.put("id", cmd.getId());
                map.put("label", cmd.getLabel() == null ? cmd.getId() : cmd.getLabel());
                map.put("kind", cmd.getKind());
                map.put("payload", cmd.getPayload());
                map.put("parameters", cmd.getParameters());
                return map;
            }).toList();
        } else if (row.getParameters() != null && row.getParameters().has("supportedOperations")
                && row.getParameters().get("supportedOperations").isArray()) {
            commands = new ArrayList<>();
            for (JsonNode op : row.getParameters().get("supportedOperations")) {
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("id", text(op, "id"));
                map.put("label", firstText(op, "label", "name", "id"));
                map.put("kind", text(op, "kind"));
                if (op.has("parameters")) {
                    map.put("parameters", objectMapper.convertValue(op.get("parameters"), Map.class));
                }
                map.put("payload", Map.of());
                commands.add(map);
            }
        }
        if (PlcAuthority.isAuthorityEquipment(row.getEquipment()) && !hasGrantAndRelease(commands)) {
            commands = PlcAuthority.builtinCommands();
        }
        String quality = text(row.getParameters(), "quality");
        String controlMode = text(row.getParameters(), "controlMode");
        String name = def == null ? null : def.getName();
        String type = def == null ? null : def.getType();
        if (name == null) {
            name = text(row.getParameters(), "name");
        }
        if (type == null) {
            type = text(row.getParameters(), "type");
        }
        if (PlcAuthority.isAuthorityEquipment(row.getEquipment())) {
            if (name == null) {
                name = "Arm authority";
            }
            if (type == null) {
                type = PlcAuthority.TYPE;
            }
        }
        String finalType = type;
        commands = commands.stream()
                .filter(cmd -> PlcRemoteControl.isAllowlistedCommand(
                        row.getEquipment(),
                        String.valueOf(cmd.get("id")),
                        cmd.get("kind") == null ? null : String.valueOf(cmd.get("kind"))))
                .map(cmd -> {
                    if ("timing_commit".equalsIgnoreCase(String.valueOf(cmd.get("kind")))
                            && (!(cmd.get("parameters") instanceof Map<?, ?> params) || params.isEmpty())) {
                        Map<String, Object> copy = new LinkedHashMap<>(cmd);
                        copy.put("parameters", PlcRemoteControl.defaultTimingParametersAsMaps());
                        return copy;
                    }
                    if (cmd.get("id") != null) {
                        Map<String, Object> copy = new LinkedHashMap<>(cmd);
                        copy.put("id", String.valueOf(cmd.get("id")).toLowerCase(Locale.ROOT));
                        return copy;
                    }
                    return cmd;
                })
                .toList();
        if (PlcRemoteControl.isPhysicalOutputMonitor(row.getEquipment(), finalType)) {
            commands = List.of();
        }
        return PlcEquipmentResponse.builder()
                .id(row.getId())
                .tenantId(row.getTenantId())
                .plantId(row.getPlantId())
                .plantName(plant != null ? plant.getPlantName() : null)
                .deviceId(row.getDeviceId())
                .deviceUid(device != null ? device.getDeviceUid() : null)
                .deviceName(device != null ? device.getDeviceName() : null)
                .deviceKind(device != null && device.getDeviceKind() != null ? device.getDeviceKind().name() : null)
                .capability(device == null ? null : DeviceCapability.of(device.getDeviceKind()).name())
                .equipment(row.getEquipment())
                .name(name)
                .type(type)
                .role(def == null ? null : def.getRole())
                .quality(quality)
                .controlMode(controlMode)
                .parameters(row.getParameters())
                .commands(commands)
                .configVersion(row.getConfigVersion())
                .reportedStatus(row.getReportedStatus())
                .reportedAt(row.getReportedAt())
                .pendingStatus(row.getPendingStatus())
                .pendingCommandId(row.getPendingCommandId())
                .pendingSince(row.getPendingSince())
                .lastCommandError(row.getLastCommandError())
                .lastTopic(row.getLastTopic())
                .plcEnabled(plant != null && plant.isPlcEnabled())
                .updatedAt(row.getUpdatedAt())
                .build();
    }

    private PlcCommandResponse toCommandResponse(PlcCommand command) {
        Device device = deviceRepository.findById(command.getDeviceId()).orElse(null);
        return PlcCommandResponse.builder()
                .commandId(command.getId())
                .plantId(command.getPlantId())
                .deviceId(command.getDeviceId())
                .deviceUid(device == null ? null : device.getDeviceUid())
                .equipment(command.getEquipment())
                .requestedStatus(command.getRequestedStatus())
                .commandState(command.getCommandState())
                .messageId(command.getMessageId())
                .writeTopic(command.getWriteTopic())
                .published(command.getCommandState() == PlcCommandState.PUBLISHED
                        || command.getCommandState() == PlcCommandState.ACKNOWLEDGED
                        || command.getCommandState() == PlcCommandState.REJECTED
                        || command.getCommandState() == PlcCommandState.FAILED)
                .publishError(command.getPublishError())
                .createdAt(command.getCreatedAt())
                .build();
    }

    private void assertSuperAdmin(UserPrincipal principal) {
        if (!plantAccessService.isSuperAdmin(principal)) {
            throw new AccessDeniedException("Only Super Admin can access PLC management");
        }
        plantAccessService.assertPlantAppUser(principal);
    }

    private static String trimError(String error) {
        if (error == null) {
            return null;
        }
        return error.length() > 512 ? error.substring(0, 512) : error;
    }

    private static String text(JsonNode root, String field) {
        return root != null && root.has(field) && !root.get(field).isNull() ? root.get(field).asText() : null;
    }

    private static String firstText(JsonNode root, String... fields) {
        if (root == null) {
            return null;
        }
        for (String field : fields) {
            if (field == null) {
                continue;
            }
            String value = text(root, field);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static Boolean firstBoolean(JsonNode root, String field) {
        if (root == null || field == null || !root.has(field) || root.get(field).isNull()) {
            return null;
        }
        JsonNode value = root.get(field);
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        String text = value.asText();
        if (text == null || text.isBlank()) {
            return null;
        }
        if ("true".equalsIgnoreCase(text) || "1".equals(text) || "yes".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text) || "no".equalsIgnoreCase(text)) {
            return false;
        }
        return null;
    }

    private static boolean hasGrantAndRelease(List<Map<String, Object>> commands) {
        if (commands == null || commands.isEmpty()) {
            return false;
        }
        boolean grant = false;
        boolean release = false;
        for (Map<String, Object> command : commands) {
            String id = PlcAuthority.canonicalizeOperation(String.valueOf(command.get("id")));
            if (PlcAuthority.GRANT.equals(id)) {
                grant = true;
            }
            if (PlcAuthority.RELEASE.equals(id)) {
                release = true;
            }
        }
        return grant && release;
    }

    private List<Map<String, Object>> collectCycleOperations(Device hub, List<PlcEquipmentResponse> equipment) {
        List<Map<String, Object>> cycleOps = new ArrayList<>();
        if (hub == null) {
            return cycleOps;
        }
        DevicePayloadConfig config = payloadConfigRepository
                .findFirstByDeviceIdAndActiveTrueOrderByVersionDesc(hub.getId())
                .orElse(null);
        if (config != null) {
            PlcSchema schema = plcSchemaService.parse(config.getSchemaJson());
            if (schema.getEquipment() != null) {
                for (PlcSchema.Equipment eq : schema.getEquipment()) {
                    if (eq.getCommands() == null) {
                        continue;
                    }
                    for (PlcSchema.Command cmd : eq.getCommands()) {
                        if ((cmd.getParameters() != null && !cmd.getParameters().isEmpty())
                                || "timing_commit".equalsIgnoreCase(cmd.getKind())) {
                            cycleOps.add(cycleOp(hub.getId(), eq.getId(),
                                    eq.getName() == null ? eq.getId() : eq.getName(),
                                    cmd.getId(),
                                    cmd.getLabel() == null ? cmd.getId() : cmd.getLabel(),
                                    cmd.getKind(),
                                    cmd.getParameters() == null || cmd.getParameters().isEmpty()
                                            ? PlcRemoteControl.defaultTimingParametersAsMaps()
                                            : objectMapper.convertValue(cmd.getParameters(), Map.class)));
                        }
                    }
                }
            }
        }
        for (PlcEquipmentResponse row : equipment) {
            if (row.getCommands() == null) {
                continue;
            }
            for (Map<String, Object> cmd : row.getCommands()) {
                if (!"timing_commit".equalsIgnoreCase(String.valueOf(cmd.get("kind")))
                        && !(cmd.get("parameters") instanceof Map<?, ?> params && !params.isEmpty()
                        && (params.containsKey("mainOn") || params.containsKey("main_on")))) {
                    continue;
                }
                String id = String.valueOf(cmd.get("id")).toLowerCase(Locale.ROOT);
                boolean exists = cycleOps.stream().anyMatch(op ->
                        String.valueOf(op.get("equipment")).equalsIgnoreCase(row.getEquipment())
                                && String.valueOf(op.get("id")).equalsIgnoreCase(id));
                if (exists) {
                    continue;
                }
                Object parameters = cmd.get("parameters");
                if (!(parameters instanceof Map<?, ?> map) || map.isEmpty()) {
                    parameters = PlcRemoteControl.defaultTimingParametersAsMaps();
                }
                cycleOps.add(cycleOp(hub.getId(), row.getEquipment(),
                        row.getName() == null ? row.getEquipment() : row.getName(),
                        id,
                        cmd.get("label") == null ? id : String.valueOf(cmd.get("label")),
                        "timing_commit",
                        parameters));
            }
        }
        if (cycleOps.isEmpty()) {
            // Hub RC3.4 bench timing profile defaults to d500_main_on / set_cycle.
            cycleOps.add(cycleOp(hub.getId(), "d500_main_on", "Cycle timings",
                    "set_cycle", "Commit cycle timings", "timing_commit",
                    PlcRemoteControl.defaultTimingParametersAsMaps()));
        }
        return cycleOps;
    }

    private static Map<String, Object> cycleOp(Long deviceId, String equipment, String equipmentName,
                                               String id, String label, String kind, Object parameters) {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("equipment", equipment);
        op.put("equipmentName", equipmentName);
        op.put("deviceId", deviceId);
        op.put("id", id == null ? null : id.toLowerCase(Locale.ROOT));
        op.put("label", label);
        op.put("kind", kind == null ? "timing_commit" : kind);
        op.put("parameters", parameters);
        return op;
    }

    private void reconcileStaleAuthorityCommands(Device hub, String authority) {
        if (hub == null || authority == null || "UNKNOWN".equalsIgnoreCase(authority)) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        List<PlcCommand> recent = plcCommandRepository
                .findTop20ByDeviceIdAndEquipmentOrderByCreatedAtDesc(hub.getId(), PlcAuthority.EQUIPMENT_ID);
        for (PlcCommand cmd : recent) {
            if (cmd.getCommandState() != PlcCommandState.SUBMITTED
                    && cmd.getCommandState() != PlcCommandState.PUBLISHED) {
                continue;
            }
            if (PlcRemoteControl.authorityMatchesPending(cmd.getRequestedStatus(), authority)) {
                cmd.setCommandState(PlcCommandState.ACKNOWLEDGED);
                cmd.setAcknowledgedAt(now);
                cmd.setPublishError(null);
                plcCommandRepository.save(cmd);
                continue;
            }
            if (cmd.getCreatedAt() != null && cmd.getCreatedAt().isBefore(now.minusSeconds(20))) {
                cmd.setCommandState(PlcCommandState.TIMED_OUT);
                cmd.setPublishError(trimError(
                        "No COMMAND_RESULT within 20s and TELEMETRY authority did not match requested "
                                + cmd.getRequestedStatus() + " (live=" + authority + ")."));
                plcCommandRepository.save(cmd);
            }
        }
        plcEquipmentRepository.findByDeviceIdAndEquipment(hub.getId(), PlcAuthority.EQUIPMENT_ID)
                .ifPresent(row -> {
                    if (PlcRemoteControl.authorityMatchesPending(row.getPendingStatus(), authority)) {
                        row.setPendingStatus(null);
                        row.setPendingCommandId(null);
                        row.setPendingSince(null);
                        row.setLastCommandError(null);
                        plcEquipmentRepository.save(row);
                    } else if (row.getPendingSince() != null
                            && row.getPendingSince().isBefore(now.minusSeconds(20))) {
                        row.setLastCommandError(trimError(
                                "Arm command pending cleared after timeout; live authority is " + authority
                                        + ". Retry grant/release if needed."));
                        row.setPendingStatus(null);
                        row.setPendingCommandId(null);
                        row.setPendingSince(null);
                        plcEquipmentRepository.save(row);
                    }
                });
    }
}
