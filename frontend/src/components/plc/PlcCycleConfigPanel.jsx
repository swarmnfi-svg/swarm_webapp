// PURPOSE: Authorized cycle timing edit/apply using PLC V2 numeric operations (no auto-overwrite).
import { useEffect, useMemo, useState } from 'react';
import {
  Alert, Box, Button, Stack, Table, TableBody, TableCell, TableHead, TableRow,
  TextField, Typography,
} from '@mui/material';
import { plcAPI } from '../../services/api';
import {
  CYCLE_FIELDS, buildApplyPayload, liveTimingsFromSummary, toEngineering, validateEngineering,
} from '../../utils/plcCycleTiming';

export default function PlcCycleConfigPanel({ summary, plantId, onApplied }) {
  const operation = useMemo(
    () => (summary?.cycleOperations || []).find((op) => op.kind === 'timing_commit'
      || (op.parameters && (op.parameters.mainOn || op.parameters.main_on)))
      || (summary?.cycleOperations || [])[0],
    [summary],
  );

  const liveRaw = useMemo(() => liveTimingsFromSummary(summary), [summary]);
  const [draft, setDraft] = useState({});
  const [error, setError] = useState('');
  const [info, setInfo] = useState('');
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    const next = {};
    CYCLE_FIELDS.forEach((field) => {
      const eng = toEngineering(field.key, liveRaw[field.key]);
      next[field.key] = eng == null ? '' : String(eng);
    });
    setDraft(next);
  }, [liveRaw.mainOn, liveRaw.mainOff, liveRaw.blowOn, liveRaw.blowOff]);

  const commitState = summary?.timing?.commitState || 'IDLE';
  const disabled = !operation || !summary?.deviceId || saving;

  const apply = async () => {
    setError('');
    setInfo('');
    for (const field of CYCLE_FIELDS) {
      const msg = validateEngineering(field.key, draft[field.key]);
      if (msg) {
        setError(msg);
        return;
      }
    }
    if (!operation?.id || !summary?.deviceId) {
      setError('No timing_commit operation is configured on this device schema.');
      return;
    }
    setSaving(true);
    try {
      const payload = buildApplyPayload(draft);
      const { data } = await plcAPI.sendCommand({
        plantId,
        deviceId: summary.deviceId,
        equipment: operation.equipment,
        commandId: operation.id,
        status: 'APPLY',
        payload,
      });
      setInfo(data.message || `Apply submitted (${data.data?.commandState || 'PENDING'}).`);
      onApplied?.(data.data);
    } catch (e) {
      setError(e.response?.data?.message || 'Failed to apply cycle timings');
    } finally {
      setSaving(false);
    }
  };

  if (!operation) {
    return (
      <Alert severity="info">
        Cycle configuration appears when the device schema includes a timing_commit operation
        (SET_CYCLE) with mainOn / mainOff / blowOn / blowOff parameters. Retained PLC values are
        shown from TELEMETRY timing.live — they are never auto-written on reconnect.
      </Alert>
    );
  }

  return (
    <Box>
      <Stack direction="row" justifyContent="space-between" alignItems="center" sx={{ mb: 1 }} flexWrap="wrap" gap={1}>
        <Box>
          <Typography variant="h6">Cycle configuration</Typography>
          <Typography variant="body2" color="text.secondary">
            Values are read from retained PLC registers. Edit, then explicit Save/Apply.
            Authorized Super Admin only. Handshake: stage D100–D103 → txn D109 → pulse M111.
          </Typography>
        </Box>
        <Button variant="contained" disabled={disabled} onClick={apply}>
          {saving ? 'Applying…' : 'Save / Apply'}
        </Button>
      </Stack>
      {error && <Alert severity="error" sx={{ mb: 1 }} onClose={() => setError('')}>{error}</Alert>}
      {info && <Alert severity="info" sx={{ mb: 1 }} onClose={() => setInfo('')}>{info}</Alert>}
      <Typography variant="body2" sx={{ mb: 1 }}>
        Commit status: <strong>{commitState}</strong>
        {summary?.timing?.statusCode != null ? ` (D106=${summary.timing.statusCode})` : ''}
      </Typography>
      <Table size="small">
        <TableHead>
          <TableRow>
            <TableCell>Parameter</TableCell>
            <TableCell>Live (PLC)</TableCell>
            <TableCell>Min / Max</TableCell>
            <TableCell>Edit (engineering)</TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {CYCLE_FIELDS.map((field) => {
            const schemaParam = operation.parameters?.[field.key] || {};
            const liveEng = toEngineering(field.key, liveRaw[field.key]);
            return (
              <TableRow key={field.key}>
                <TableCell>
                  <Typography variant="body2" fontWeight={600}>{field.label}</Typography>
                  <Typography variant="caption" color="text.secondary">{field.key}</Typography>
                </TableCell>
                <TableCell>
                  {liveEng == null ? '—' : `${liveEng} ${field.displayUnit}`}
                  <Typography variant="caption" color="text.secondary" display="block">
                    raw {liveRaw[field.key] ?? '—'}
                  </Typography>
                </TableCell>
                <TableCell>
                  {field.engMin}–{field.engMax} {field.displayUnit}
                  {(schemaParam.min != null || schemaParam.max != null) && (
                    <Typography variant="caption" color="text.secondary" display="block">
                      schema raw {schemaParam.min}–{schemaParam.max}
                    </Typography>
                  )}
                </TableCell>
                <TableCell>
                  <TextField
                    size="small"
                    type="number"
                    value={draft[field.key] ?? ''}
                    onChange={(e) => setDraft((prev) => ({ ...prev, [field.key]: e.target.value }))}
                    InputProps={{ endAdornment: <Typography variant="caption" sx={{ ml: 1 }}>{field.displayUnit}</Typography> }}
                    sx={{ width: 140 }}
                  />
                </TableCell>
              </TableRow>
            );
          })}
        </TableBody>
      </Table>
    </Box>
  );
}
