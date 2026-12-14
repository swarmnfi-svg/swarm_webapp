// PURPOSE: Super Admin semantic plant UI + schema-driven PLC V2 control (OWC500 §17).
import { useEffect, useMemo, useState } from 'react';
import {
  Alert, Box, Button, Card, CardContent, Chip, MenuItem, Stack, Table, TableBody, TableCell,
  TableHead, TableRow, TextField, Typography,
} from '@mui/material';
import { plantAPI, plcAPI } from '../services/api';
import PageHeader from '../components/common/PageHeader';
import LoadingSkeleton from '../components/common/LoadingSkeleton';
import ErrorState from '../components/common/ErrorState';
import EmptyState from '../components/common/EmptyState';
import StatusBadge from '../components/common/StatusBadge';
import PlcPlantSummaryPanel from '../components/plc/PlcPlantSummaryPanel';
import PlcCycleConfigPanel from '../components/plc/PlcCycleConfigPanel';
import PlcArmAuthorityPanel from '../components/plc/PlcArmAuthorityPanel';
import { displayCommandState } from '../utils/plcAuthority';
import { monitorOnlyReason, writableCommands } from '../utils/plcRemoteControl';

const SEMANTIC_ORDER = [
  'plant', 'authority', 'y0', 'y4', 'y1', 'y2', 'y3', 'x21', 'x22', 'x24', 'x25', 'x26', 'x27',
  'x0', 'x1', 'x2', 'x3', 'x4', 'x5', 'x6', 'x7', 'x20', 'x23',
  'm100', 'm101', 'm102', 'm103', 'm104', 'm105', 'm106', 'm107', 'm1', 'm0', 'm30',
  'd500_main_on', 'd501_main_off', 'd502_blow_on', 'd503_blow_off',
];

function equipmentLabel(row) {
  return row.name || row.equipment;
}

function sortEquipment(rows) {
  return [...(rows || [])].sort((a, b) => {
    const ai = SEMANTIC_ORDER.indexOf(String(a.equipment || '').toLowerCase());
    const bi = SEMANTIC_ORDER.indexOf(String(b.equipment || '').toLowerCase());
    if (ai === -1 && bi === -1) return String(a.equipment).localeCompare(String(b.equipment));
    if (ai === -1) return 1;
    if (bi === -1) return -1;
    return ai - bi;
  });
}

export default function PlcManagement() {
  const [plants, setPlants] = useState([]);
  const [rows, setRows] = useState([]);
  const [summary, setSummary] = useState(null);
  const [audit, setAudit] = useState([]);
  const [plantId, setPlantId] = useState('');
  const [error, setError] = useState('');
  const [info, setInfo] = useState('');
  const [loading, setLoading] = useState(true);
  const [pendingKey, setPendingKey] = useState('');

  const enabledPlants = useMemo(() => (plants || []).filter((p) => p.plcEnabled), [plants]);

  const load = () => {
    setLoading(true);
    Promise.all([
      plantAPI.getAll(),
      plantId ? plcAPI.listEquipment(plantId) : plcAPI.listEquipment(),
      plantId ? plcAPI.plantSummary(plantId).catch(() => ({ data: { data: null } })) : Promise.resolve({ data: { data: null } }),
      plantId ? plcAPI.listCommands({ plantId, limit: 40 }).catch(() => ({ data: { data: [] } })) : Promise.resolve({ data: { data: [] } }),
    ])
      .then(([plantsRes, eqRes, summaryRes, auditRes]) => {
        setPlants(plantsRes.data.data || []);
        setRows(eqRes.data.data || []);
        setSummary(summaryRes.data.data || null);
        setAudit(auditRes.data.data || []);
        setError('');
      })
      .catch((e) => setError(e.response?.data?.message || 'Failed to load PLC equipment'))
      .finally(() => setLoading(false));
  };

  useEffect(() => { load(); }, [plantId]);

  useEffect(() => {
    const timer = setInterval(() => {
      if (!plantId) {
        plcAPI.listEquipment()
          .then(({ data }) => setRows(data.data || []))
          .catch(() => {});
        return;
      }
      Promise.all([
        plcAPI.listEquipment(plantId),
        plcAPI.plantSummary(plantId).catch(() => ({ data: { data: null } })),
        plcAPI.listCommands({ plantId, limit: 40 }).catch(() => ({ data: { data: [] } })),
      ]).then(([eqRes, summaryRes, auditRes]) => {
        setRows(eqRes.data.data || []);
        setSummary(summaryRes.data.data || null);
        setAudit(auditRes.data.data || []);
      }).catch(() => {});
    }, 8000);
    return () => clearInterval(timer);
  }, [plantId]);

  const send = async (row, command, extraPayload = {}) => {
    const key = `${row.deviceId}:${row.equipment}:${command.id}`;
    setPendingKey(key);
    setError('');
    setInfo('');
    try {
      const commandId = String(command.id || '').toLowerCase();
      const { data } = await plcAPI.sendCommand({
        plantId: row.plantId,
        deviceId: row.deviceId,
        equipment: row.equipment,
        commandId,
        status: command.payload?.status || commandId,
        payload: { ...(command.payload || {}), ...extraPayload },
      });
      const result = data.data;
      setInfo(data.message || (result.published
        ? 'Command published. Reported status waits for device telemetry / COMMAND_RESULT.'
        : 'Command stored. It was not published to MQTT.'));
      load();
    } catch (e) {
      setError(e.response?.data?.message || 'Failed to send PLC command');
    } finally {
      setPendingKey('');
    }
  };

  if (loading && rows.length === 0 && plants.length === 0) return <LoadingSkeleton />;
  if (error && rows.length === 0 && !loading) {
    return (
      <Box>
        <PageHeader title="PLC" subtitle="Monitor and control MQTT PLC equipment." />
        <ErrorState description={error} onRetry={load} />
      </Box>
    );
  }
  if (!loading && enabledPlants.length === 0) {
    return (
      <Box>
        <PageHeader title="PLC" subtitle="Enable PLC per plant in Main Control before managing equipment." />
        <EmptyState title="PLC is disabled" description="Super Admin can enable PLC on Main Control. Disabling PLC does not stop field equipment." />
      </Box>
    );
  }

  const displayRows = sortEquipment(rows).filter((row) => {
    const id = String(row.equipment || '').toLowerCase();
    return id !== 'plant' && id !== 'authority';
  });

  return (
    <Box>
      <PageHeader
        eyebrow="Control"
        title="PLC plant"
        subtitle="Semantic plant summary, sticky Arm grant, equipment states, and authorized cycle timing via existing PLC V2 commands. Displayed status is last reported telemetry."
      />
      {error && <Alert severity="error" sx={{ mb: 2 }} onClose={() => setError('')}>{error}</Alert>}
      {info && <Alert severity="info" sx={{ mb: 2 }} onClose={() => setInfo('')}>{info}</Alert>}

      <TextField
        select
        size="small"
        label="Plant"
        value={plantId}
        onChange={(e) => setPlantId(e.target.value)}
        sx={{ mb: 2, minWidth: 240 }}
      >
        <MenuItem value="">All enabled plants</MenuItem>
        {enabledPlants.map((p) => (
          <MenuItem key={p.plantId} value={p.plantId}>{p.plantName}</MenuItem>
        ))}
      </TextField>

      {plantId && (
        <Card sx={{ mb: 2 }}>
          <CardContent>
            <PlcPlantSummaryPanel summary={summary} />
          </CardContent>
        </Card>
      )}

      {plantId && (
        <Card sx={{ mb: 2 }}>
          <CardContent>
            <PlcArmAuthorityPanel
              summary={summary}
              plantId={Number(plantId)}
              rows={rows}
              onApplied={() => load()}
            />
          </CardContent>
        </Card>
      )}

      {plantId && (
        <Card sx={{ mb: 2 }}>
          <CardContent>
            <PlcCycleConfigPanel
              summary={summary}
              plantId={Number(plantId)}
              onApplied={() => load()}
            />
          </CardContent>
        </Card>
      )}

      <Card sx={{ mb: 2 }}>
        <CardContent>
          <Typography variant="h6" sx={{ mb: 1 }}>Equipment</Typography>
          <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
            Main motor, blower, shredder, conveyor, star/delta and contactor feedback, physical inputs and remote requests.
          </Typography>
          {displayRows.length === 0 ? (
            <Typography color="text.secondary">
              No PLC equipment yet. Register a PLC hub, save a telemetry schema (protocolVersion 2.0), then wait for DISCOVERY/TELEMETRY.
            </Typography>
          ) : (
            <Table size="small">
              <TableHead>
                <TableRow>
                  <TableCell>Equipment</TableCell>
                  <TableCell>Reported</TableCell>
                  <TableCell>Quality / mode</TableCell>
                  <TableCell>Device</TableCell>
                  <TableCell>Pending</TableCell>
                  <TableCell>Last updated</TableCell>
                  <TableCell>Control</TableCell>
                </TableRow>
              </TableHead>
              <TableBody>
                {displayRows.map((row) => {
                  const mapped = writableCommands(row).filter((c) => c.kind !== 'timing_commit'
                    && !(c.parameters && Object.keys(c.parameters).length));
                  const reason = monitorOnlyReason(row);
                  const busy = pendingKey.startsWith(`${row.deviceId}:${row.equipment}`) || Boolean(row.pendingStatus);
                  return (
                    <TableRow key={row.id || `${row.deviceId}-${row.equipment}`} hover>
                      <TableCell>
                        <Typography variant="body2" fontWeight={600}>{equipmentLabel(row)}</Typography>
                        <Typography variant="caption" color="text.secondary">
                          {row.equipment}{row.type ? ` · ${row.type}` : ''}{row.role ? ` · ${row.role}` : ''}
                        </Typography>
                      </TableCell>
                      <TableCell>
                        {row.reportedStatus
                          ? <StatusBadge status={row.reportedStatus} />
                          : <Typography variant="body2" color="text.secondary">Not reported</Typography>}
                      </TableCell>
                      <TableCell>
                        <Stack direction="row" spacing={0.5} flexWrap="wrap" useFlexGap>
                          {row.quality && <Chip size="small" label={row.quality} />}
                          {row.controlMode && <Chip size="small" variant="outlined" label={row.controlMode} />}
                        </Stack>
                      </TableCell>
                      <TableCell>
                        <Typography variant="body2">{row.deviceName || row.deviceUid}</Typography>
                        <Typography variant="caption" color="text.secondary">{row.deviceUid}</Typography>
                      </TableCell>
                      <TableCell>
                        {row.pendingStatus ? (
                          <Box>
                            <StatusBadge status="PENDING" label={`Command ${row.pendingStatus}`} />
                            {row.lastCommandError && (
                              <Typography variant="caption" color="error" display="block">
                                {row.lastCommandError}
                              </Typography>
                            )}
                          </Box>
                        ) : '—'}
                      </TableCell>
                      <TableCell>{row.reportedAt || row.updatedAt || '—'}</TableCell>
                      <TableCell>
                        {row.capability === 'IOT' ? (
                          <Typography variant="caption" color="text.secondary">Monitoring only</Typography>
                        ) : mapped.length ? (
                          <Stack direction="row" spacing={0.5} flexWrap="wrap" useFlexGap>
                            {mapped.map((command) => (
                              <Button
                                key={command.id}
                                size="small"
                                variant="outlined"
                                disabled={busy}
                                onClick={() => send(row, command)}
                              >
                                {busy ? 'Pending…' : (command.label || command.id)}
                              </Button>
                            ))}
                          </Stack>
                        ) : (
                          <Typography variant="caption" color="text.secondary">{reason || 'Monitor only'}</Typography>
                        )}
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          )}
        </CardContent>
      </Card>

      {plantId && (
        <Card>
          <CardContent>
            <Typography variant="h6" sx={{ mb: 1 }}>Command audit trail</Typography>
            <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
              Persisted plc_commands rows (submit / publish / ACK / REJECT). Reconnect does not rewrite PLC presets.
            </Typography>
            {audit.length === 0 ? (
              <Typography color="text.secondary">No commands yet for this plant.</Typography>
            ) : (
              <Table size="small">
                <TableHead>
                  <TableRow>
                    <TableCell>When</TableCell>
                    <TableCell>Equipment</TableCell>
                    <TableCell>Requested</TableCell>
                    <TableCell>State</TableCell>
                    <TableCell>Message id</TableCell>
                    <TableCell>Error</TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {audit.map((cmd) => (
                    <TableRow key={cmd.commandId}>
                      <TableCell>{cmd.createdAt || '—'}</TableCell>
                      <TableCell>{cmd.equipment}</TableCell>
                      <TableCell>{cmd.requestedStatus}</TableCell>
                      <TableCell>
                        {(() => {
                          const shown = displayCommandState(cmd);
                          return <StatusBadge status={shown.status} label={shown.label} />;
                        })()}
                      </TableCell>
                      <TableCell>
                        <Typography variant="caption">{cmd.messageId}</Typography>
                      </TableCell>
                      <TableCell>
                        <Typography variant="caption" color="error">{cmd.publishError || '—'}</Typography>
                      </TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            )}
          </CardContent>
        </Card>
      )}
    </Box>
  );
}
