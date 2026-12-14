// PURPOSE: Allowlisted remote ops — m100–m107, authority, timing commit (not physical Y coils).

const REMOTE_COIL = /^m10[0-7]$/i;

export function isRemoteCoil(equipment) {
  return REMOTE_COIL.test(String(equipment || ''));
}

export function isAuthorityEquipment(equipment) {
  return String(equipment || '').toLowerCase() === 'authority';
}

export function isPhysicalOutputMonitor(equipment, type) {
  const id = String(equipment || '').toLowerCase();
  if (/^y\d+$/.test(id) || id.startsWith('y')) return true;
  return String(type || '').toUpperCase() === 'OUTPUT_MONITOR';
}

export function isAllowlistedCommand(equipment, command) {
  const id = String(command?.id || '').toLowerCase();
  const kind = String(command?.kind || '').toLowerCase();
  if (isAuthorityEquipment(equipment) || kind === 'authority') {
    return id === 'grant' || id === 'release' || id === 'arm' || id === 'disarm';
  }
  if (kind === 'timing_commit') return true;
  if (!isRemoteCoil(equipment)) return false;
  return id === 'pulse' || id === 'set' || id === 'reset';
}

export function writableCommands(row) {
  if (!row) return [];
  if (isPhysicalOutputMonitor(row.equipment, row.type)) return [];
  const commands = Array.isArray(row.commands) ? row.commands : [];
  return commands
    .filter((c) => isAllowlistedCommand(row.equipment, c))
    .map((c) => ({
      ...c,
      id: String(c.id || '').toLowerCase(),
    }));
}

export function monitorOnlyReason(row) {
  if (isPhysicalOutputMonitor(row?.equipment, row?.type)) {
    return 'Monitor only — physical Y coils are never written from Modbus/cloud.';
  }
  if (isRemoteCoil(row?.equipment) && writableCommands(row).length === 0) {
    return 'No allowlisted ops discovered yet (expect pulse/set/reset). Load hub operations JSON with lowercase ids.';
  }
  if (writableCommands(row).length === 0) {
    return 'No remote operations advertised for this point.';
  }
  return '';
}
