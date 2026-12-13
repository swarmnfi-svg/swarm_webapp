// PURPOSE: Semantic plant summary derived from PLC V2 TELEMETRY (handover §17).
package com.biopower.dto.response;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Data
@Builder
public class PlcPlantSummaryResponse {
    private Long plantId;
    private String plantName;
    private Long deviceId;
    private String deviceUid;
    private String deviceName;
    private boolean plcEnabled;

    /** UP / DOWN */
    private String plcCommunication;
    /** RUN / STOP / UNKNOWN */
    private String cpuStatus;
    private boolean automaticCycleActive;
    /** AUTO / MANUAL / UNKNOWN */
    private String operatingMode;
    private String machineStatus;
    private String faultStatus;
    private String mpcbStatus;
    private String eStopStatus;
    private String dataQuality;
    private LocalDateTime lastUpdate;
    private String localControlAvailability;
    private String cloudControlAvailability;
    private String remoteAvailability;
    /** Hub plc.authority: LOCAL / REMOTE / TECH HOLD (sticky; not a 120 s lease). */
    private String authority;
    private Boolean armGranted;
    private Boolean techHold;
    private Boolean armed;
    private Boolean remoteControlEnabled;

    private JsonNode timing;
    private List<PlcEquipmentResponse> equipment;
    private List<Map<String, Object>> cycleOperations;
}
