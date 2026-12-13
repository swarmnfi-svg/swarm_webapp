// PURPOSE: Display sticky LOCAL / REMOTE / TECH HOLD Arm grant (not a 120 s lease).

export function displayAuthority(raw) {
  if (raw == null || String(raw).trim() === '') return '';
  const compact = String(raw).trim().toUpperCase().replace(/[_-]+/g, ' ').replace(/\s+/g, ' ');
  if (compact === 'TECH HOLD' || compact.replace(/\s+/g, '') === 'TECHHOLD') return 'TECH HOLD';
  if (compact === 'REMOTE' || compact === 'LOCAL') return compact;
  return compact;
}

export function isRemoteGranted(authority) {
  const state = displayAuthority(authority);
  return state === 'REMOTE' || state === 'TECH HOLD';
}

export function rejectHint(error) {
  const text = String(error || '');
  if (text.includes('ARM_TECH_HOLD')) {
    return 'MQTT release rejected (ARM_TECH_HOLD). Turn the enclosure tech switch OFF, or Disarm on the hub /control page.';
  }
  if (text.includes('ARM_NOT_GRANTED')) {
    return 'Cloud coil writes are rejected until Arm grant (ARM_NOT_GRANTED).';
  }
  return text || '';
}
