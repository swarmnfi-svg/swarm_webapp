// PURPOSE: Persist ESP32-reported PLC equipment/status without treating a command click as truth.
package com.biopower.service;

import com.biopower.exception.BadRequestException;
import com.biopower.exception.UnauthorizedException;
import com.biopower.model.entity.Device;
import com.biopower.model.entity.DevicePayloadConfig;
import com.biopower.model.entity.PlcCommand;
import com.biopower.model.entity.PlcEquipment;
import com.biopower.model.enums.DeviceCapability;
import com.biopower.model.enums.DeviceKind;
import com.biopower.model.enums.DeviceLifecycle;
import com.biopower.model.enums.IngestTransport;
import com.biopower.model.enums.PlcCommandState;
import com.biopower.plc.PlcAuthority;
import com.biopower.plc.PlcRemoteControl;
import com.biopower.plc.PlcSchema;
import com.biopower.plc.PlcSchemaService;
import com.biopower.repository.DevicePayloadConfigRepository;
import com.biopower.repository.DeviceRepository;
import com.biopower.repository.PlcCommandRepository;
import com.biopower.repository.PlcEquipmentRepository;
import com.biopower.security.DevicePrincipal;
import com.biopower.util.DeviceStatuses;
import com.biopower.util.PlcPayloadFields;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class PlcIngestService {

    public static final String PLANT_EQUIPMENT_ID = "plant";

    private final DeviceRepository deviceRepository;
    private final PlcEquipmentRepository plcEquipmentRepository;
    private final PlcCommandRepository plcCommandRepository;
    private final DevicePayloadConfigRepository payloadConfigRepository;
    private final PlcSchemaService plcSchemaService;
    private final ObjectMapper objectMapper;

    @Transactional
    public PlcEquipment ingest(Report report) {
        Device device = resolveDevice(report);
        assertPlcCapable(device);
        String equipment = PlcPayloadFields.normalizeEquipment(report.getEquipment());
        String status = report.getStatus() == null || report.getStatus().isBlank()
                ? "MONITOR"
                : PlcPayloadFields.normalizeStatus(report.getStatus());
        return persist(device, report, equipment, status, report.getParameters());
    }

    @Transactional
    public void ingestPayload(Device device, JsonNode root, String topic) {
        assertPlcCapable(device);
        String messageType = text(root, "messageType");
        if (messageType != null && "COMMAND_RESULT".equalsIgnoreCase(messageType.trim())) {
            acknowledgeCommandResult(device, root, topic);
            return;
        }
        DevicePayloadConfig config = payloadConfigRepository
                .findFirstByDeviceIdAndActiveTrueOrderByVersionDesc(device.getId())
                .orElse(null);
        PlcSchema schema = config == null ? null : plcSchemaService.parse(config.getSchemaJson());
        List<JsonNode> items = plcSchemaService.extractEquipmentNodes(root);
        if (schema != null && schema.getEquipment() != null && !schema.getEquipment().isEmpty()
                && !items.isEmpty()
                && messageType != null
                && !"DISCOVERY".equalsIgnoreCase(messageType)) {
            List<String> errors = plcSchemaService.validateTelemetry(schema, root);
            if (!errors.isEmpty()) {
                throw new BadRequestException(String.join("; ", errors));
            }
        }
        if (items.isEmpty()) {
            String equipment = text(root, "equipment");
            if (equipment == null || equipment.isBlank()) {
                equipment = text(root, "equipmentId");
            }
            if (equipment == null || equipment.isBlank()) {
                if (root.has("plc") || root.has("timing")) {
                    equipment = PLANT_EQUIPMENT_ID;
                } else {
                    throw new BadRequestException("PLC telemetry requires equipment");
                }
            }
            ingest(Report.builder()
                    .transport(IngestTransport.MQTT)
                    .plantId(device.getPlantId())
                    .deviceUid(device.getDeviceUid())
                    .equipment(equipment)
                    .status(defaultStatus(root, text(root, "status"), messageType))
                    .messageId(text(root, "messageId"))
                    .topic(topic)
                    .schemaVersion(text(root, "schemaVersion"))
                    .parameters(enrichPlantParameters(parametersFrom(root), root))
                    .configVersion(config == null ? null : config.getVersion())
                    .build());
            return;
        }
        for (JsonNode item : items) {
            String equipmentId = item.hasNonNull("id")
                    ? item.get("id").asText()
                    : text(item, "equipment");
            JsonNode parameters = item;
            if (PLANT_EQUIPMENT_ID.equalsIgnoreCase(equipmentId)) {
                parameters = enrichPlantParameters(item.deepCopy(), root);
            }
            ingest(Report.builder()
                    .transport(IngestTransport.MQTT)
                    .plantId(device.getPlantId())
                    .deviceUid(device.getDeviceUid())
                    .equipment(equipmentId)
                    .status(defaultStatus(item, text(item, "status") != null ? text(item, "status") : text(root, "status"),
                            messageType))
                    .messageId(text(root, "messageId"))
                    .topic(topic)
                    .schemaVersion(text(root, "schemaVersion"))
                    .parameters(parameters)
                    .configVersion(config == null ? null : config.getVersion())
                    .build());
        }
        if (!items.stream().anyMatch(item ->
                PLANT_EQUIPMENT_ID.equalsIgnoreCase(equipmentIdOf(item)))
                && (root.has("plc") || root.has("timing"))) {
            ingest(Report.builder()
                    .transport(IngestTransport.MQTT)
                    .plantId(device.getPlantId())
                    .deviceUid(device.getDeviceUid())
                    .equipment(PLANT_EQUIPMENT_ID)
                    .status(defaultStatus(root, text(root.path("plc"), "machineStatus"), messageType))
                    .messageId(text(root, "messageId"))
                    .topic(topic)
                    .schemaVersion(text(root, "schemaVersion"))
                    .parameters(enrichPlantParameters(objectMapper.createObjectNode(), root))
                    .configVersion(config == null ? null : config.getVersion())
                    .build());
        }
    }

    @Transactional
    public void acknowledgeCommandResult(Device device, JsonNode root, String topic) {
        assertPlcCapable(device);
        String inReplyTo = text(root, "inReplyTo");
        if (inReplyTo == null || inReplyTo.isBlank()) {
            throw new BadRequestException("COMMAND_RESULT requires inReplyTo");
        }
        PlcCommand command = plcCommandRepository.findByMessageId(inReplyTo.trim())
                .orElse(null);
        if (command == null || !command.getDeviceId().equals(device.getId())) {
            log.info("Ignoring COMMAND_RESULT for unknown messageId={} device={}",
                    inReplyTo, device.getDeviceUid());
            return;
        }
        String result = text(root, "result");
        String normalized = result == null ? "" : result.trim().toUpperCase(Locale.ROOT);
        LocalDateTime now = LocalDateTime.now();
        PlcCommandState state = switch (normalized) {
            case "EXECUTED", "ACCEPTED", "ACKNOWLEDGED" -> PlcCommandState.ACKNOWLEDGED;
            case "REJECTED" -> PlcCommandState.REJECTED;
            case "FAILED" -> PlcCommandState.FAILED;
            case "PENDING" -> PlcCommandState.PUBLISHED;
            default -> PlcCommandState.ACKNOWLEDGED;
        };
        command.setCommandState(state);
        if (state == PlcCommandState.ACKNOWLEDGED
                || state == PlcCommandState.REJECTED
                || state == PlcCommandState.FAILED) {
            command.setAcknowledgedAt(now);
        }
        if (state == PlcCommandState.REJECTED || state == PlcCommandState.FAILED) {
            String err = errorMessage(root);
            command.setPublishError(trimError(err));
        }
        plcCommandRepository.save(command);

        plcEquipmentRepository.findByDeviceIdAndEquipment(device.getId(), command.getEquipment())
                .ifPresent(row -> {
                    if (command.getId().equals(row.getPendingCommandId())
                            || (row.getPendingStatus() != null
                            && row.getPendingStatus().equalsIgnoreCase(command.getRequestedStatus()))) {
                        if (state == PlcCommandState.ACKNOWLEDGED) {
                            row.setPendingStatus(null);
                            row.setPendingCommandId(null);
                            row.setPendingSince(null);
                            row.setLastCommandError(null);
                        } else if (state == PlcCommandState.REJECTED || state == PlcCommandState.FAILED) {
                            row.setPendingStatus(null);
                            row.setPendingCommandId(null);
                            row.setPendingSince(null);
                            row.setLastCommandError(trimError(errorMessage(root)));
                        }
                        ObjectNode params = row.getParameters() != null && row.getParameters().isObject()
                                ? (ObjectNode) row.getParameters().deepCopy()
                                : objectMapper.createObjectNode();
                        params.set("lastCommandResult", root);
                        row.setParameters(params);
                        row.setLastTopic(topic);
                        plcEquipmentRepository.save(row);
                    }
                });

        if (PLANT_EQUIPMENT_ID.equalsIgnoreCase(command.getEquipment()) || root.has("timing")) {
            mergeTimingResultOntoPlant(device, root, topic);
        }
        if (PlcAuthority.isAuthorityEquipment(command.getEquipment()) || root.has("authority")) {
            mergeAuthorityResult(device, root, topic, state);
        }
        device.setLastSeenAt(Instant.now());
        deviceRepository.save(device);
        log.info("PLC COMMAND_RESULT device={} messageId={} result={}",
                device.getDeviceUid(), inReplyTo, normalized);
    }

    private void mergeTimingResultOntoPlant(Device device, JsonNode root, String topic) {
        PlcEquipment plant = plcEquipmentRepository
                .findByDeviceIdAndEquipment(device.getId(), PLANT_EQUIPMENT_ID)
                .orElseGet(() -> PlcEquipment.builder()
                        .tenantId(device.getTenantId())
                        .plantId(device.getPlantId())
                        .deviceId(device.getId())
                        .equipment(PLANT_EQUIPMENT_ID)
                        .reportedStatus("MONITOR")
                        .build());
        ObjectNode params = plant.getParameters() != null && plant.getParameters().isObject()
                ? (ObjectNode) plant.getParameters().deepCopy()
                : objectMapper.createObjectNode();
        if (root.has("timing")) {
            params.set("timing", root.get("timing"));
        }
        params.set("lastCommandResult", root);
        plant.setParameters(params);
        plant.setReportedAt(LocalDateTime.now());
        plant.setLastTopic(topic);
        plcEquipmentRepository.save(plant);
    }

    private void mergeAuthorityResult(Device device, JsonNode root, String topic, PlcCommandState state) {
        String authority = text(root, "authority");
        PlcEquipment row = plcEquipmentRepository
                .findByDeviceIdAndEquipment(device.getId(), PlcAuthority.EQUIPMENT_ID)
                .orElseGet(() -> PlcEquipment.builder()
                        .tenantId(device.getTenantId())
                        .plantId(device.getPlantId())
                        .deviceId(device.getId())
                        .equipment(PlcAuthority.EQUIPMENT_ID)
                        .build());
        ObjectNode params = row.getParameters() != null && row.getParameters().isObject()
                ? (ObjectNode) row.getParameters().deepCopy()
                : objectMapper.createObjectNode();
        params.set("lastCommandResult", root);
        if (authority != null) {
            params.put("authority", authority);
            row.setReportedStatus(PlcPayloadFields.normalizeStatus(authority));
        }
        if (root.has("armGranted") && !root.get("armGranted").isNull()) {
            params.put("armGranted", root.get("armGranted").asBoolean());
        }
        if (root.has("techHold") && !root.get("techHold").isNull()) {
            params.put("techHold", root.get("techHold").asBoolean());
        }
        row.setParameters(params);
        row.setReportedAt(LocalDateTime.now());
        row.setLastTopic(topic);
        if (state == PlcCommandState.ACKNOWLEDGED && authority != null) {
            row.setPendingStatus(null);
            row.setPendingCommandId(null);
            row.setPendingSince(null);
            row.setLastCommandError(null);
        }
        plcEquipmentRepository.save(row);

        PlcEquipment plant = plcEquipmentRepository
                .findByDeviceIdAndEquipment(device.getId(), PLANT_EQUIPMENT_ID)
                .orElse(null);
        if (plant != null && authority != null) {
            ObjectNode plantParams = plant.getParameters() != null && plant.getParameters().isObject()
                    ? (ObjectNode) plant.getParameters().deepCopy()
                    : objectMapper.createObjectNode();
            ObjectNode plc = plantParams.has("plc") && plantParams.get("plc").isObject()
                    ? (ObjectNode) plantParams.get("plc")
                    : plantParams.putObject("plc");
            plc.put("authority", authority);
            if (root.has("armGranted") && !root.get("armGranted").isNull()) {
                plc.put("armGranted", root.get("armGranted").asBoolean());
            }
            plantParams.set("plc", plc);
            plant.setParameters(plantParams);
            plant.setReportedAt(LocalDateTime.now());
            plcEquipmentRepository.save(plant);
        }
    }

    private JsonNode enrichPlantParameters(JsonNode base, JsonNode root) {
        ObjectNode copy = base != null && base.isObject()
                ? (ObjectNode) base.deepCopy()
                : objectMapper.createObjectNode();
        if (root != null && root.has("plc")) {
            copy.set("plc", root.get("plc"));
        }
        if (root != null && root.has("timing")) {
            copy.set("timing", root.get("timing"));
        }
        if (root != null && root.has("messageType")) {
            copy.put("messageType", root.get("messageType").asText());
        }
        return copy;
    }

    private String defaultStatus(JsonNode source, String explicit, String messageType) {
        if (explicit != null && !explicit.isBlank()) {
            return explicit;
        }
        if (messageType != null && "DISCOVERY".equalsIgnoreCase(messageType)) {
            return "DISCOVERED";
        }
        if (source != null && source.hasNonNull("actualState")) {
            return source.get("actualState").asText();
        }
        return "MONITOR";
    }

    private String equipmentIdOf(JsonNode item) {
        if (item == null) {
            return null;
        }
        if (item.hasNonNull("id")) {
            return item.get("id").asText();
        }
        return text(item, "equipment");
    }

    private PlcEquipment persist(Device device, Report report, String equipment, String status, JsonNode parameters) {
        if (!DeviceStatuses.canPublish(device)) {
            throw new UnauthorizedException("Device is " + device.getLifecycle());
        }
        if (device.getTenantId() == null) {
            throw new BadRequestException("Device is not assigned to a tenant");
        }
        if (report.getPlantId() != null && !report.getPlantId().equals(device.getPlantId())) {
            throw new UnauthorizedException("Plant does not match authenticated device");
        }
        if (report.getDeviceUid() != null && !report.getDeviceUid().isBlank()
                && !report.getDeviceUid().equalsIgnoreCase(device.getDeviceUid())) {
            throw new UnauthorizedException("deviceId does not match authenticated device");
        }
        if (status == null) {
            throw new BadRequestException("status is required");
        }

        LocalDateTime now = LocalDateTime.now();
        PlcEquipment row = plcEquipmentRepository.findByDeviceIdAndEquipment(device.getId(), equipment)
                .orElseGet(() -> PlcEquipment.builder()
                        .tenantId(device.getTenantId())
                        .plantId(device.getPlantId())
                        .deviceId(device.getId())
                        .equipment(equipment)
                        .build());
        row.setTenantId(device.getTenantId());
        row.setPlantId(device.getPlantId());
        row.setReportedStatus(status);
        row.setReportedAt(now);
        row.setLastTopic(report.getTopic());
        if (parameters != null && !parameters.isNull()) {
            row.setParameters(parameters);
        }
        if (report.getConfigVersion() != null) {
            row.setConfigVersion(report.getConfigVersion());
        }
        if (row.getPendingStatus() != null && row.getPendingStatus().equals(status)) {
            acknowledgePending(row, now, null);
        } else if (PlcAuthority.isAuthorityEquipment(equipment)
                && PlcRemoteControl.authorityMatchesPending(row.getPendingStatus(), status)) {
            // Grant/release pendingStatus is GRANT/RELEASE; telemetry reports LOCAL/REMOTE/TECH_HOLD.
            acknowledgePending(row, now, "Confirmed by TELEMETRY authority=" + status);
        }
        if (report.getMessageId() != null && !report.getMessageId().isBlank()) {
            plcCommandRepository.findByMessageId(report.getMessageId().trim()).ifPresent(cmd -> {
                if (cmd.getDeviceId().equals(device.getId())
                        && cmd.getEquipment().equals(equipment)
                        && (cmd.getRequestedStatus().equals(status)
                        || (PlcAuthority.isAuthorityEquipment(equipment)
                        && PlcRemoteControl.authorityMatchesPending(cmd.getRequestedStatus(), status)))) {
                    cmd.setCommandState(PlcCommandState.ACKNOWLEDGED);
                    cmd.setAcknowledgedAt(now);
                    cmd.setPublishError(null);
                    plcCommandRepository.save(cmd);
                }
            });
        }
        if (PlcAuthority.isAuthorityEquipment(equipment)) {
            reconcileOpenAuthorityCommands(device, status, now);
        } else if (PLANT_EQUIPMENT_ID.equalsIgnoreCase(equipment) && rootHasAuthority(parameters)) {
            String fromPlc = null;
            if (parameters.has("plc") && parameters.get("plc").hasNonNull("authority")) {
                fromPlc = parameters.get("plc").get("authority").asText();
            } else if (parameters.hasNonNull("authority")) {
                fromPlc = parameters.get("authority").asText();
            }
            if (fromPlc != null) {
                reconcileOpenAuthorityCommands(device, fromPlc, now);
            }
        }
        PlcEquipment saved = plcEquipmentRepository.save(row);

        device.setLastSeenAt(Instant.now());
        if (device.getLifecycle() == DeviceLifecycle.COMMISSIONING) {
            device.setLifecycle(DeviceLifecycle.ACTIVE);
        }
        deviceRepository.save(device);
        log.info("PLC status stored device={} equipment={} status={} transport={}",
                device.getDeviceUid(), equipment, status,
                report.getTransport() == null ? IngestTransport.MQTT : report.getTransport());
        return saved;
    }

    private Device resolveDevice(Report report) {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof DevicePrincipal principal) {
            return deviceRepository.findById(principal.getDeviceId())
                    .orElseThrow(() -> new UnauthorizedException("Authenticated device no longer exists"));
        }
        if (report.getDeviceUid() == null || report.getDeviceUid().isBlank()) {
            throw new UnauthorizedException("deviceId is required for PLC ingest");
        }
        Device device = deviceRepository.findFirstByDeviceUid(report.getDeviceUid().trim())
                .orElseThrow(() -> new UnauthorizedException("Unknown device"));
        if (report.getPlantId() != null && !report.getPlantId().equals(device.getPlantId())) {
            throw new UnauthorizedException("Cross-plant PLC ingest rejected");
        }
        return device;
    }

    private void assertPlcCapable(Device device) {
        DeviceKind kind = device.getDeviceKind();
        if (kind == DeviceKind.IOT || kind == DeviceKind.MQTT_GATEWAY || kind == DeviceKind.REST_GATEWAY
                || kind == DeviceKind.MANUAL) {
            throw new BadRequestException("IoT devices do not accept PLC telemetry");
        }
        if (DeviceCapability.of(kind) != DeviceCapability.PLC && kind != DeviceKind.ESP_HUB) {
            throw new BadRequestException("Device is not registered for PLC telemetry");
        }
    }

    private JsonNode parametersFrom(JsonNode root) {
        if (root == null || !root.isObject()) {
            return null;
        }
        ObjectNode copy = objectMapper.createObjectNode();
        root.fields().forEachRemaining(entry -> {
            String key = entry.getKey();
            if (!List.of("schemaVersion", "deviceId", "plantId", "tenantId", "messageId", "timestamp",
                    "readings", "commandId", "messageType").contains(key)) {
                copy.set(key, entry.getValue());
            }
        });
        return copy;
    }

    private String text(JsonNode root, String field) {
        return root != null && root.has(field) && !root.get(field).isNull() ? root.get(field).asText() : null;
    }

    private String errorMessage(JsonNode root) {
        JsonNode error = root == null ? null : root.get("error");
        if (error != null && error.isObject()) {
            String code = text(error, "code");
            String message = text(error, "message");
            if (code != null && message != null) {
                return code + ": " + message;
            }
            if (message != null) {
                return message;
            }
            if (code != null) {
                return code;
            }
        }
        String reject = text(root, "rejectCode");
        if (reject != null) {
            String message = text(root, "message");
            return message == null ? reject : reject + ": " + message;
        }
        return text(root, "result");
    }

    private void acknowledgePending(PlcEquipment row, LocalDateTime now, String note) {
        Long pendingId = row.getPendingCommandId();
        row.setPendingStatus(null);
        row.setPendingSince(null);
        row.setPendingCommandId(null);
        row.setLastCommandError(null);
        if (pendingId != null) {
            plcCommandRepository.findById(pendingId).ifPresent(cmd -> {
                if (cmd.getCommandState() == PlcCommandState.SUBMITTED
                        || cmd.getCommandState() == PlcCommandState.PUBLISHED
                        || cmd.getCommandState() == PlcCommandState.TIMED_OUT) {
                    cmd.setCommandState(PlcCommandState.ACKNOWLEDGED);
                    cmd.setAcknowledgedAt(now);
                    if (note != null) {
                        cmd.setPublishError(null);
                    }
                    plcCommandRepository.save(cmd);
                }
            });
        }
    }

    private boolean rootHasAuthority(JsonNode parameters) {
        if (parameters == null || parameters.isNull()) {
            return false;
        }
        if (parameters.hasNonNull("authority")) {
            return true;
        }
        JsonNode plc = parameters.get("plc");
        return plc != null && plc.hasNonNull("authority");
    }

    private void reconcileOpenAuthorityCommands(Device device, String reportedAuthority, LocalDateTime now) {
        String authority = PlcAuthority.displayState(reportedAuthority);
        if (authority == null) {
            return;
        }
        List<PlcCommand> recent = plcCommandRepository
                .findTop20ByDeviceIdAndEquipmentOrderByCreatedAtDesc(device.getId(), PlcAuthority.EQUIPMENT_ID);
        for (PlcCommand cmd : recent) {
            if (cmd.getCommandState() != PlcCommandState.SUBMITTED
                    && cmd.getCommandState() != PlcCommandState.PUBLISHED
                    && cmd.getCommandState() != PlcCommandState.TIMED_OUT) {
                continue;
            }
            if (PlcRemoteControl.authorityMatchesPending(cmd.getRequestedStatus(), authority)) {
                cmd.setCommandState(PlcCommandState.ACKNOWLEDGED);
                cmd.setAcknowledgedAt(now);
                cmd.setPublishError(null);
                plcCommandRepository.save(cmd);
            }
        }
        plcEquipmentRepository.findByDeviceIdAndEquipment(device.getId(), PlcAuthority.EQUIPMENT_ID)
                .ifPresent(row -> {
                    if (PlcRemoteControl.authorityMatchesPending(row.getPendingStatus(), authority)) {
                        acknowledgePending(row, now, "Confirmed by TELEMETRY authority=" + authority);
                        plcEquipmentRepository.save(row);
                    }
                });
    }

    private static String trimError(String error) {
        if (error == null) {
            return null;
        }
        return error.length() > 512 ? error.substring(0, 512) : error;
    }

    public static String writeTopic(String template, UUID tenantId, Long plantId, String deviceUid) {
        String resolved = template == null || template.isBlank()
                ? "swarm/v1/{tenantId}/{plantId}/{deviceUid}/plc/command"
                : template;
        String tenant = tenantId == null ? "_" : tenantId.toString();
        return resolved
                .replace("{tenantId}", tenant)
                .replace("{plantId}", String.valueOf(plantId))
                .replace("{deviceUid}", deviceUid == null ? "" : deviceUid);
    }

    @Data
    @Builder
    public static class Report {
        private IngestTransport transport;
        private Long plantId;
        private String deviceUid;
        private String equipment;
        private String status;
        private String messageId;
        private String topic;
        private String schemaVersion;
        private JsonNode parameters;
        private Integer configVersion;
    }
}
