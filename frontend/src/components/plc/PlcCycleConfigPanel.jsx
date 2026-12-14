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

const DEFAULT_OP = {
  equipment: 'd500_main_on',
  id: 'set_cycle',
  label: 'Commit cycle timings',
  kind: 'timing_commit',
  parameters: {
    mainOn: { min: 150, max: 18000 },
    mainOff: { min: 5, max: 240 },
    blowOn: { min: 100, max: 18000 },
    blowOff: { min: 600, max: 30000 },
  },
};

function hasTimingParams(op) {
  const params = op?.parameters || {};
  return Boolean(params.mainOn || params.main_on || params.blowOn || params.blow_on);
}

export default function PlcCycleConfigPanel({ summary, plantId, onApplied }) {
  const operation = useMemo(() => {
    const ops = summary?.cycleOperations || [];
    const preferred = ops.find((op) => op.kind === 'timing_commit' && hasTimingParams(op))
      || ops.find((op) => op.kind === 'timing_commit')
      || ops.find((op) => hasTimingParams(op))
      || ops[0];
    if (!preferred) return { ...DEFAULT_OP, deviceId: summary?.deviceId };
    const parameters = hasTimingParams(preferred)
      ? preferred.parameters
      : DEFAULT_OP.parameters;
    return {
      ...preferred,
      id: String(preferred.id || 'set_cycle').toLowerCase(),
      equipment: preferred.equipment || DEFAULT_OP.equipment,
      parameters,
    };
  }, [summary]);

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
  const deviceId = summary?.deviceId || operation?.deviceId;
  const disabled = !deviceId || saving;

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
    if (!operation?.id || !deviceId) {
      setError('No hub device for timing commit.');
      return;
    }
    setSaving(true);
    try {
      const payload = buildApplyPayload(draft);
      if (!payload?.parameters || !Object.keys(payload.parameters).length) {
        setError('Commit requires mainOn/mainOff/blowOn/blowOff parameters.');
        setSaving(false);
        return;
      }
      const { data } = await plcAPI.sendCommand({
        plantId,
        deviceId,
        equipment: operation.equipment || DEFAULT_OP.equipment,
        commandId: operation.id || DEFAULT_OP.id,
        status: 'APPLY',
        payload,
      });
      setInfo(data.message || `Stage+commit submitted (${data.data?.commandState || 'PENDING'}).`);
      onApplied?.(data.data);
    } catch (e) {
      setError(e.response?.data?.message || 'Failed to apply cycle timings');
    } finally {
      setSaving(false);
    }
  };

  return (
    <Box>
      <Stack direction="row" justifyContent="space-between" alignItems="center" sx={{ mb: 1 }} flexWrap="wrap" gap={1}>
        <Box>
          <Typography variant="h6">Cycle configuration</Typography>
          <Typography variant="body2" color="text.secondary">
            Edit retained Main/Blower ON/OFF presets, then Save/Apply. Publishes timing_commit with
            parameters.value (stage D100–D103 → txn D109 → pulse M111). Live D500–D503 are read-only
            monitors; do not write Y coils.
          </Typography>
        </Box>
        <Button variant="contained" disabled={disabled} onClick={apply}>
          {saving ? 'Applying…' : 'Save / Apply'}
        </Button>
      </Stack>
      {!summary?.cycleOperations?.length && (
        <Alert severity="info" sx={{ mb: 1 }}>
          Using hub default timing target
          {' '}
          <code>{operation.equipment}/{operation.id}</code>
          {' '}
          with OWC500 parameter ranges. Load hub
          {' '}
          <code>/timing</code>
          {' '}
          profile so DISCOVERY advertises the same op.
        </Alert>
      )}
      {error && <Alert severity="error" sx={{ mb: 1 }} onClose={() => setError('')}>{error}</Alert>}
      {info && <Alert severity="info" sx={{ mb: 1 }} onClose={() => setInfo('')}>{info}</Alert>}
      <Typography variant="body2" sx={{ mb: 1 }}>
        Commit status:
        {' '}
        <strong>{commitState}</strong>
        {summary?.timing?.statusCode != null ? ` (D106=${summary.timing.statusCode})` : ''}
        {' · '}
        op
        {' '}
        <code>{operation.equipment}/{operation.id}</code>
      </Typography>
      <Table size="small">
        <TableHead>
          <TableRow>
            <TableCell>Parameter</TableCell>
            <TableCell>Live (PLC D500–D503)</TableCell>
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
