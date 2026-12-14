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

export function expectedAuthorityAfter(commandId) {
  const id = String(commandId || '').toLowerCase();
  if (id === 'grant' || id === 'arm') return 'REMOTE';
  if (id === 'release' || id === 'disarm') return 'LOCAL';
  return '';
}

export function authorityMatchesCommand(commandId, authority) {
  const expected = expectedAuthorityAfter(commandId);
  const live = displayAuthority(authority);
  if (!expected || !live) return false;
  if (expected === 'REMOTE') return live === 'REMOTE' || live === 'TECH HOLD';
  return live === 'LOCAL';
}

export function rejectHint(error) {
  const text = String(error || '');
  if (/BUSY/i.test(text)) {
    return 'Hub rejected Busy (queue/replay window). Wait ~1 s and retry grant/release.';
  }
  if (text.includes('ARM_TECH_HOLD')) {
    return 'MQTT release rejected (ARM_TECH_HOLD). Turn the enclosure tech switch OFF, or Disarm on the hub /control page.';
  }
  if (text.includes('ARM_NOT_GRANTED')) {
    return 'Cloud coil writes are rejected until Arm grant (ARM_NOT_GRANTED).';
  }
  if (/timed out/i.test(text)) {
    return text;
  }
  return text || '';
}

export function displayCommandState(command) {
  const state = String(command?.commandState || '').toUpperCase();
  if (state === 'ACKNOWLEDGED') return { status: 'ACKNOWLEDGED', label: 'Executed' };
  if (state === 'REJECTED') return { status: 'REJECTED', label: 'Rejected' };
  if (state === 'FAILED' || state === 'PUBLISH_FAILED') return { status: state, label: state.replace(/_/g, ' ') };
  if (state === 'TIMED_OUT') return { status: 'TIMED_OUT', label: 'Timed out' };
  if (state === 'PUBLISHED' || state === 'SUBMITTED') return { status: 'PENDING', label: 'Pending' };
  return { status: state || 'UNKNOWN', label: state || 'Unknown' };
}
