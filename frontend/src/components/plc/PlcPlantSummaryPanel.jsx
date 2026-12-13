// PURPOSE: Configuration-driven semantic plant summary (handover §17).
import { Box, Chip, Grid, Stack, Typography } from '@mui/material';
import StatusBadge from '../common/StatusBadge';

function cell(label, value, tone) {
  return (
    <Grid item xs={6} sm={4} md={3} key={label}>
      <Typography variant="caption" color="text.secondary" display="block">{label}</Typography>
      {tone ? (
        <StatusBadge status={value || 'UNKNOWN'} />
      ) : (
        <Typography variant="body2" fontWeight={600}>{value || '—'}</Typography>
      )}
    </Grid>
  );
}

export default function PlcPlantSummaryPanel({ summary }) {
  if (!summary) {
    return (
      <Typography color="text.secondary">
        No plant summary yet. Wait for PLC V2 TELEMETRY (equipment id PLANT + plc block).
      </Typography>
    );
  }

  return (
    <Box>
      <Stack direction="row" spacing={1} alignItems="center" sx={{ mb: 2 }} flexWrap="wrap" useFlexGap>
        <Typography variant="h6">Plant summary</Typography>
        {summary.deviceUid && <Chip size="small" label={summary.deviceUid} />}
        {summary.timing?.commitState && (
          <Chip size="small" color="info" label={`Cycle ${summary.timing.commitState}`} />
        )}
      </Stack>
      <Grid container spacing={2}>
        {cell('PLC communication', summary.plcCommunication, true)}
        {cell('CPU', summary.cpuStatus, true)}
        {cell('Automatic cycle', summary.automaticCycleActive ? 'ACTIVE' : 'INACTIVE', true)}
        {cell('Mode', summary.operatingMode, true)}
        {cell('Machine', summary.machineStatus, true)}
        {cell('Fault', summary.faultStatus, true)}
        {cell('MPCB', summary.mpcbStatus, true)}
        {cell('E-stop', summary.eStopStatus, true)}
        {cell('Data quality', summary.dataQuality, true)}
        {cell('Last update', summary.lastUpdate ? String(summary.lastUpdate).replace('T', ' ') : '—')}
        {cell('Arm authority', summary.authority || 'UNKNOWN', true)}
        {cell('Local control', summary.localControlAvailability, true)}
        {cell('Cloud control', summary.cloudControlAvailability || summary.remoteAvailability, true)}
      </Grid>
    </Box>
  );
}
