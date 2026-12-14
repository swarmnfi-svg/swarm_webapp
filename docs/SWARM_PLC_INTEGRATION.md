# SWARM PLC integration

Implemented in SWARM only. ESP32 firmware behaviour is externally configured and was not modified or verified in this repository.

PLC reuses the existing ESP32 identity, MQTT broker settings, and IoT JSON envelope. The only PLC-specific payload fields are `equipment` and `status`.

Message type is distinguished by **presence of those two fields**, not by a third invented identifier. Sensor `readings` may appear in the same JSON; both pipelines then run (`MqttTelemetryHandler.handle`).

---

## Main Control PLC toggle

- UI: `frontend/src/pages/MainControl.jsx` (Super Admin, `/main-control`).
- API: `GET /api/main-control`, `PATCH /api/main-control/plants/{plantId}/plc` with `{ "enabled": true|false }`.
- Persistence: `plants.plc_enabled` (default `false`).
- Disabling PLC hides `/plc` in the sidebar when no assigned plant remains enabled, and command APIs return 403 `PLC is disabled for this plant`.
- Disabling PLC does **not** publish OFF/stop to equipment (`MainControlService.setPlcEnabled`).

IoT MQTT ENABLED/DISABLED on this page is **read-only** and reflects `mqtt.enabled` / connection health. There was no existing plant-level IoT toggle; none was added, so existing ingest behaviour is unchanged.

---

## Access and permissions

- Super Admin only (`ROLE_SUPER_ADMIN`).
- Operator / Plant Admin: `403` on `/plc/**` and `/main-control/**`.
- Unauthenticated: `401`.
- Device must belong to an assigned plant; `device.tenantId` must match `principal.companyId` when both are set (`PlcCommandService.sendCommand`).
- Commands require a previously reported equipment row (ESP32 must have sent `equipment`/`status` first).

---

## PLC management screen

`frontend/src/pages/PlcManagement.jsx` — table of persisted `plc_equipment` rows, not a hardcoded motor/pump list.

Columns: equipment, reported status, device, plant, pending command, last updated, control button.

Control mapping from **reported** status (not a catalog of asset types):

| Reported | Button sends |
|----------|----------------|
| ON | OFF |
| OFF | ON |
| OPEN | CLOSED |
| CLOSED | OPEN |
| RUNNING | STOPPED |
| STOPPED | RUNNING |

Other status strings show “No mapped action” rather than inventing GPIO or extra fields.

Pending UI: button disabled while a command is in flight or `pendingStatus` is set. Reported ON/OFF does not change because the button was clicked.

Polling: 8 seconds (`plcAPI.listEquipment`).

---

## Incoming PLC payload

Same routing envelope as IoT v1, plus:

```json
{
  "schemaVersion": "1.0",
  "deviceId": "SWARM-HUB-ABCD",
  "plantId": 7,
  "messageId": "plc-1",
  "timestamp": "2026-12-01T10:00:00Z",
  "equipment": "motor",
  "status": "ON"
}
```

- `equipment`: 1–64 chars `[A-Za-z0-9][A-Za-z0-9._-]*`, stored lowercase (`PlcPayloadFields`).
- `status`: 1–32 chars same charset, stored uppercase.

HTTP equivalent: `POST /api/iot/batch` with `plantId`, `deviceId`, `equipment`, `status` (and optional `readings`).

MQTT topics accepted for routing:

- Existing IoT: `swarm/v1/{tenant}/{plantId}/{deviceUid}/telemetry` if `equipment`+`status` present.
- Placeholder PLC read: `swarm/v1/{tenant}/{plantId}/{deviceUid}/plc` (`MqttTelemetryHandler.SWARM_V1_PLC`).

---

## Outgoing PLC command payload

Built in `PlcCommandService.buildPayload`:

```json
{
  "schemaVersion": "1.0",
  "deviceId": "SWARM-HUB-ABCD",
  "plantId": 7,
  "tenantId": "00000000-0000-4000-8000-000000000003",
  "messageId": "plc-<uuid>",
  "timestamp": "2026-12-01T10:00:00Z",
  "equipment": "motor",
  "status": "OFF"
}
```

No GPIO field. Published QoS 1, not retained (`MqttCommandPublisher`).

---

## How payloads are received

`MqttTelemetryHandler` → `PlcIngestService.ingest` → upsert `plc_equipment` for `(device_id, equipment)` with **reported** status and timestamp. Device `last_seen_at` is updated.

If the reported status matches `pending_status`, pending is cleared and the linked `plc_commands` row becomes `ACKNOWLEDGED`.

---

## How commands are sent

1. Super Admin clicks a control button.
2. `POST /api/plc/commands` `{ plantId, deviceId, equipment, status }`.
3. AuthZ + `plc_enabled` + known equipment.
4. Insert `plc_commands` state `SUBMITTED`; set `pending_status` on equipment **without** changing `reported_status`.
5. `MqttCommandPublisher.publish(writeTopic, json)` using the existing broker URL.
6. State `PUBLISHED` or `PUBLISH_FAILED` (e.g. `MQTT_ENABLED=false`). Application does not crash on placeholder/missing broker; the API returns the publish error.
7. Displayed equipment state stays at last ESP32 report until a matching ingest arrives.

---

## MQTT read/write configuration

Same broker as IoT (`mqtt.broker-url`). IoT `mqtt.swarm-topic` is unchanged.

| Setting | Env | Default | Notes |
|---------|-----|---------|--------|
| `mqtt.plc-read-topic` | `MQTT_PLC_READ_TOPIC` | `swarm/v1/+/+/+/plc` | PLACEHOLDER — NOT A LIVE BROKER ADDRESS. Added to the same inbound subscribe list when MQTT is enabled. |
| `mqtt.plc-write-topic-template` | `MQTT_PLC_WRITE_TOPIC_TEMPLATE` | `swarm/v1/{tenantId}/{plantId}/{deviceUid}/plc/command` | PLACEHOLDER. Tokens replaced in `PlcIngestService.writeTopic`. |

The MQTT broker is not hosted as part of this change. `mqtt.enabled` still defaults to `false`. When false, commands are stored as `PUBLISH_FAILED` with message `MQTT is disabled (MQTT_ENABLED=false). Command was not published.`

Settings UI also seeds `mqtt.plc.read.topic` and `mqtt.plc.write.topic.template` in `system_settings`. Runtime subscribe/publish still uses `application.yml` / env (`MqttBrokerProperties`), same limitation as existing IoT Settings keys.

---

## Database structure

See `docs/SWARM_DATABASE_REFERENCE.md` (`plc_equipment`, `plc_commands`, `plants.plc_enabled`).

---

## PLC V2 semantic plant UI (OWC500)

GitHub SWARM now understands hub **schemaVersion 2.0** messages (`DISCOVERY` / `TELEMETRY` / `COMMAND` / `COMMAND_RESULT`) in addition to legacy `equipment`+`status`.

- Plant summary: `GET /api/plc/plants/{plantId}/summary` (PLC UP/DOWN, CPU, AUTO/MANUAL, faults, MPCB, E-stop, quality, **Arm authority LOCAL / REMOTE / TECH HOLD**, remote availability, timing.live).
- Arm toggle (Monitor → PLC): `POST /api/plc/commands` with `equipment=authority` and `commandId=grant|release` (aliases `arm` / `disarm`). Publishes hub RC3.4 V2 COMMAND — **not** an m100 pulse and **not** a 120 s lease. Virtual `authority` equipment is listed even before DISCOVERY. MQTT release during TECH HOLD is rejected `ARM_TECH_HOLD`; coil writes while LOCAL are rejected `ARM_NOT_GRANTED` by the hub.
- **Reliability:** pending grant/release is ACK’d when TELEMETRY authority already matches (LOCAL after release, REMOTE/TECH HOLD after grant), even if COMMAND_RESULT is late/missing. UI waits for COMMAND_RESULT or matching telemetry and does **not** show Timed out when `actualState` already matches. Hub `BUSY` is surfaced with retry. Stale pending without match can become `TIMED_OUT` after ~20 s.
- **Allowlist:** equipment table never invents On/Off for physical Y / OUTPUT_MONITOR points. Writable ops are m100–m107 (`pulse`/`set`/`reset`, lowercase on the wire), authority grant/release, and timing_commit.
- **Cycle timing:** plant summary always exposes a timing_commit op with mainOn/mainOff/blowOn/blowOff parameters (schema, DISCOVERY, or OWC500 defaults for hub `d500_main_on`/`set_cycle`). Commit rejects empty parameters.

Expected MQTT payload (topic `swarm/v1/devices/{deviceUid}/plc/command` on RC3 hubs — set `MQTT_PLC_WRITE_TOPIC_TEMPLATE` accordingly):

```json
{
  "schemaVersion": "2.0",
  "messageType": "COMMAND",
  "deviceId": "SWARM-PLC-C1F2F57C305947D08A0BA12CD006AF93",
  "messageId": "plc-<uuid>",
  "timestamp": "2026-12-13T18:00:00Z",
  "equipmentId": "authority",
  "operation": { "id": "grant" },
  "parameters": {}
}
```

Release uses `"operation": { "id": "release" }`. Do not remanufacture that live UID. Contabo deploy is **out of scope** for this change.
- Numeric cycle apply: `POST /api/plc/commands` with schema `timing_commit` parameters (`mainOn`/`mainOff`/`blowOn`/`blowOff` raw values). Builds V2 `COMMAND` JSON; hub performs D100–D103 staging + M111 commit.
- Audit: `GET /api/plc/commands?plantId=` lists `plc_commands` (submit/publish/ACK/REJECT). Reconnect never auto-writes retained D500–D503.
- Example schema: `docs/owc500-plc-v2-schema.example.json`.
- Subscribe also covers `swarm/v1/devices/+/plc` and `…/response`. Align `MQTT_PLC_WRITE_TOPIC_TEMPLATE` with the hub (`swarm/v1/devices/{deviceUid}/plc/command` for RC3).

## API endpoints

| Method | Path | Role |
|--------|------|------|
| GET | `/api/main-control` | SUPER_ADMIN |
| PATCH | `/api/main-control/plants/{plantId}/plc` | SUPER_ADMIN |
| GET | `/api/plc/equipment?plantId=` | SUPER_ADMIN |
| GET | `/api/plc/plants/{plantId}/summary` | SUPER_ADMIN |
| GET | `/api/plc/commands?plantId=` | SUPER_ADMIN |
| POST | `/api/plc/commands` | SUPER_ADMIN |

Example command response (`ApiResponse`):

```json
{
  "success": true,
  "message": "Command stored but not published.",
  "data": {
    "commandId": 88,
    "equipment": "motor",
    "requestedStatus": "OFF",
    "reportedStatus": "ON",
    "commandState": "PUBLISH_FAILED",
    "published": false,
    "writeTopic": "swarm/v1/{tenant}/7/SWARM-HUB-ABCD/plc/command"
  }
}
```

`reportedStatus` remains `ON` until ESP32 reports `OFF`.

---

## Frontend / backend classes

- Frontend: `MainControl.jsx`, `PlcManagement.jsx`, `api.js` `mainControlAPI` / `plcAPI`, `MainLayout.jsx` nav.
- Backend: `PlcController`, `MainControlController`, `PlcCommandService`, `PlcIngestService`, `MqttCommandPublisher`, `PlcPayloadFields`.

---

## Status vs acknowledgement

| State | Meaning |
|-------|---------|
| Command submitted | `plc_commands` row exists (`SUBMITTED`) |
| Published | MQTT `publish` succeeded (`PUBLISHED`) |
| Publish failed | MQTT off or exception (`PUBLISH_FAILED`); `last_command_error` set |
| ESP32 acknowledgement | Reported `status` matches pending, or inbound `messageId` matches command (`ACKNOWLEDGED`) |
| Displayed ON/OFF | `plc_equipment.reported_status` from ingest only |
