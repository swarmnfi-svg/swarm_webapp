// PURPOSE: Super Admin sticky Arm grant/release (hub RC3.4 LOCAL / REMOTE / TECH HOLD).
import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert, Box, Button, Chip, FormControlLabel, Stack, Switch, Typography,
} from '@mui/material';
import { plcAPI } from '../../services/api';
import StatusBadge from '../common/StatusBadge';
import {
  authorityMatchesCommand, displayAuthority, expectedAuthorityAfter, isRemoteGranted, rejectHint,
} from '../../utils/plcAuthority';

const WAIT_MS = 20000;
const POLL_MS = 1500;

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
  const [waitingFor, setWaitingFor] = useState(null);
  const waitRef = useRef(null);

  useEffect(() => () => {
    if (waitRef.current) clearInterval(waitRef.current);
  }, []);

  useEffect(() => {
    if (!waitingFor) return;
    if (authorityMatchesCommand(waitingFor.commandId, authority)) {
      if (waitRef.current) clearInterval(waitRef.current);
      setWaitingFor(null);
      setPending('');
      setError('');
      setInfo(`Authority is ${displayAuthority(authority)} (confirmed by TELEMETRY — not a timeout).`);
      onApplied?.(waitingFor.result);
    }
  }, [authority, waitingFor, onApplied]);

  const clearWait = () => {
    if (waitRef.current) clearInterval(waitRef.current);
    waitRef.current = null;
    setWaitingFor(null);
    setPending('');
  };

  const watchOutcome = (commandId, messageId, publishedResult) => {
    const started = Date.now();
    setWaitingFor({ commandId, messageId, result: publishedResult });
    if (waitRef.current) clearInterval(waitRef.current);
    waitRef.current = setInterval(async () => {
      try {
        const [summaryRes, cmdRes] = await Promise.all([
          plcAPI.plantSummary(plantId),
          messageId
            ? plcAPI.listCommands({ plantId, deviceId, limit: 20 })
            : Promise.resolve({ data: { data: [] } }),
        ]);
        const live = displayAuthority(summaryRes.data?.data?.authority);
        const commands = cmdRes.data?.data || [];
        const mine = commands.find((c) => c.messageId === messageId);
        if (mine?.commandState === 'ACKNOWLEDGED'
          || authorityMatchesCommand(commandId, live)) {
          clearWait();
          setError('');
          setInfo(`Authority is ${live || expectedAuthorityAfter(commandId)} (COMMAND_RESULT / TELEMETRY).`);
          onApplied?.(mine || publishedResult);
          return;
        }
        if (mine?.commandState === 'REJECTED' || mine?.commandState === 'FAILED') {
          clearWait();
          setError(rejectHint(mine.publishError) || 'Hub rejected the Arm command.');
          onApplied?.(mine);
          return;
        }
        if (Date.now() - started >= WAIT_MS) {
          clearWait();
          if (authorityMatchesCommand(commandId, live)) {
            setInfo(`Authority already ${live}. Treating grant/release as applied (no Timed out).`);
          } else {
            setError(rejectHint(
              mine?.publishError
              || `No COMMAND_RESULT within ${WAIT_MS / 1000}s (live authority=${live || 'UNKNOWN'}). If hub said Busy, wait and retry.`,
            ));
          }
          onApplied?.(mine || publishedResult);
        }
      } catch {
        // Keep polling until wait window ends.
      }
    }, POLL_MS);
  };

  const send = async (commandId) => {
    if (!deviceId || !plantId) {
      setError('Select a PLC-enabled plant with a hub device.');
      return;
    }
    if (authorityMatchesCommand(commandId, authority)) {
      setError('');
      setInfo(`Already ${displayAuthority(authority)} — no command sent.`);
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
      if (result?.commandState === 'REJECTED' || /ARM_|BUSY/i.test(reject)) {
        setPending('');
        setError(reject || data.message || 'Hub rejected the Arm command.');
        onApplied?.(result);
        return;
      }
      if (!result?.published) {
        setPending('');
        setInfo(data.message || 'Command stored. It was not published to MQTT.');
        onApplied?.(result);
        return;
      }
      setInfo(`Published ${commandId}. Waiting for COMMAND_RESULT or TELEMETRY authority…`);
      watchOutcome(commandId, result.messageId, result);
    } catch (e) {
      setPending('');
      setError(rejectHint(e.response?.data?.message) || 'Failed to send Arm command');
    }
  };

  const busy = Boolean(pending) || Boolean(waitingFor) || Boolean(authorityRow?.pendingStatus);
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
            Coil pulses (m100/m101) do not grant or reclaim Arm. Tech switch is map role
            {' '}
            <code>techHold</code>
            {' '}
            (for example
            {' '}
            <code>d111_tech_sw</code>
            ), not a fixed ESP GPIO in RC3.4.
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
          {pending === 'grant' || waitingFor?.commandId === 'grant' ? 'Waiting…' : 'Arm REMOTE'}
        </Button>
        <Button
          size="small"
          variant="outlined"
          disabled={busy || !granted || techHold}
          onClick={() => send('release')}
        >
          {pending === 'release' || waitingFor?.commandId === 'release' ? 'Waiting…' : 'Release LOCAL'}
        </Button>
        {/Busy|BUSY|timed out|Timed out/i.test(error) && (
          <Button
            size="small"
            variant="outlined"
            disabled={busy}
            onClick={() => send(granted && !techHold ? 'release' : 'grant')}
          >
            Retry
          </Button>
        )}
        {summary?.armGranted === true && <Chip size="small" color="success" label="armGranted" />}
        {summary?.armGranted === false && <Chip size="small" label="armGranted=false" />}
        {summary?.remoteControlEnabled === true && <Chip size="small" color="info" label="remoteControlEnabled" />}
        {summary?.techHold === true && <Chip size="small" color="warning" label="techHold" />}
      </Stack>
    </Box>
  );
}
