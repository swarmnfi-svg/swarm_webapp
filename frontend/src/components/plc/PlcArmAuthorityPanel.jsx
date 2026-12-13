// PURPOSE: Super Admin sticky Arm grant/release (hub RC3.4 LOCAL / REMOTE / TECH HOLD).
import { useMemo, useState } from 'react';
import {
  Alert, Box, Button, Chip, FormControlLabel, Stack, Switch, Typography,
} from '@mui/material';
import { plcAPI } from '../../services/api';
import StatusBadge from '../common/StatusBadge';
import { displayAuthority, isRemoteGranted, rejectHint } from '../../utils/plcAuthority';

export default function PlcArmAuthorityPanel({ summary, plantId, rows, onApplied }) {
  const authorityRow = useMemo(() => {
    const fromSummary = (summary?.equipment || []).find(
      (row) => String(row.equipment || '').toLowerCase() === 'authority',
    );
    if (fromSummary) return fromSummary;
    return (rows || []).find((row) => String(row.equipment || '').toLowerCase() === 'authority');
  }, [summary, rows]);

  const deviceId = summary?.deviceId || authorityRow?.deviceId;
  const authority = displayAuthority(summary?.authority || authorityRow?.reportedStatus) || 'UNKNOWN';
  const granted = isRemoteGranted(authority);
  const techHold = authority === 'TECH HOLD' || summary?.techHold === true;
  const lastError = authorityRow?.lastCommandError || '';
  const [error, setError] = useState('');
  const [info, setInfo] = useState('');
  const [pending, setPending] = useState('');

  const send = async (commandId) => {
    if (!deviceId || !plantId) {
      setError('Select a PLC-enabled plant with a hub device.');
      return;
    }
    setError('');
    setInfo('');
    setPending(commandId);
    try {
      const { data } = await plcAPI.sendCommand({
        plantId,
        deviceId,
        equipment: 'authority',
        commandId,
        status: commandId,
        payload: {},
      });
      const result = data.data;
      const reject = rejectHint(result?.publishError);
      if (result?.commandState === 'REJECTED' || reject.includes('ARM_')) {
        setError(reject || data.message || 'Hub rejected the Arm command.');
      } else {
        setInfo(data.message || (result?.published
          ? `Published ${commandId}. Authority updates from TELEMETRY / COMMAND_RESULT — not a 120 s lease.`
          : 'Command stored. It was not published to MQTT.'));
      }
      onApplied?.(result);
    } catch (e) {
      setError(rejectHint(e.response?.data?.message) || 'Failed to send Arm command');
    } finally {
      setPending('');
    }
  };

  const busy = Boolean(pending) || Boolean(authorityRow?.pendingStatus);
  const toggle = (_event, checked) => {
    if (checked === granted) return;
    send(checked ? 'grant' : 'release');
  };

  if (!deviceId) {
    return (
      <Alert severity="info">
        Arm authority appears when a PLC / ESP hub is assigned to this plant. Grant publishes
        V2 COMMAND equipmentId=authority operation grant; release uses operation release.
      </Alert>
    );
  }

  return (
    <Box>
      <Stack direction="row" justifyContent="space-between" alignItems="flex-start" sx={{ mb: 1 }} flexWrap="wrap" gap={1}>
        <Box>
          <Typography variant="h6">Arm authority</Typography>
          <Typography variant="body2" color="text.secondary">
            Sticky LOCAL / REMOTE / TECH HOLD grant for cloud writes. This is not a 120 s rush lease.
            Coil pulses (m100/m101) do not grant or reclaim Arm.
          </Typography>
        </Box>
        <StatusBadge status={authority === 'TECH HOLD' ? 'TECH_HOLD' : authority} label={authority} />
      </Stack>
      {error && <Alert severity="error" sx={{ mb: 1 }} onClose={() => setError('')}>{error}</Alert>}
      {info && <Alert severity="info" sx={{ mb: 1 }} onClose={() => setInfo('')}>{info}</Alert>}
      {techHold && (
        <Alert severity="warning" sx={{ mb: 1 }}>
          TECH HOLD: enclosure tech switch is latched. MQTT release is rejected with ARM_TECH_HOLD.
          Turn the switch off to return to REMOTE, or Disarm on the hub.
        </Alert>
      )}
      {lastError && !error && (
        <Alert severity="warning" sx={{ mb: 1 }}>{rejectHint(lastError)}</Alert>
      )}
      <Stack direction="row" spacing={1} alignItems="center" flexWrap="wrap" useFlexGap>
        <FormControlLabel
          control={(
            <Switch
              checked={granted}
              disabled={busy || techHold}
              onChange={toggle}
            />
          )}
          label={granted ? 'REMOTE granted' : 'LOCAL (cloud writes rejected)'}
        />
        <Button
          size="small"
          variant="contained"
          disabled={busy || granted}
          onClick={() => send('grant')}
        >
          {pending === 'grant' ? 'Pending…' : 'Arm REMOTE'}
        </Button>
        <Button
          size="small"
          variant="outlined"
          disabled={busy || !granted || techHold}
          onClick={() => send('release')}
        >
          {pending === 'release' ? 'Pending…' : 'Release LOCAL'}
        </Button>
        {summary?.armGranted === true && <Chip size="small" color="success" label="armGranted" />}
        {summary?.armGranted === false && <Chip size="small" label="armGranted=false" />}
        {summary?.remoteControlEnabled === true && <Chip size="small" color="info" label="remoteControlEnabled" />}
      </Stack>
    </Box>
  );
}
