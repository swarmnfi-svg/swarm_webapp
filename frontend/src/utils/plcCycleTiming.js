// PURPOSE: Convert OWC500 cycle timings between engineering units and PLC raw register values.

export const CYCLE_FIELDS = [
  {
    key: 'mainOn',
    label: 'Main motor ON',
    displayUnit: 's',
    rawUnit: '100ms ticks',
    rawScale: 10,
    engMin: 15,
    engMax: 1800,
    rawMin: 150,
    rawMax: 18000,
  },
  {
    key: 'mainOff',
    label: 'Main motor OFF',
    displayUnit: 'min',
    rawUnit: 'minutes',
    rawScale: 1,
    engMin: 5,
    engMax: 240,
    rawMin: 5,
    rawMax: 240,
  },
  {
    key: 'blowOn',
    label: 'Blower ON',
    displayUnit: 's',
    rawUnit: '100ms ticks',
    rawScale: 10,
    engMin: 10,
    engMax: 1800,
    rawMin: 100,
    rawMax: 18000,
  },
  {
    key: 'blowOff',
    label: 'Blower OFF',
    displayUnit: 's',
    rawUnit: '100ms ticks',
    rawScale: 10,
    engMin: 60,
    engMax: 3000,
    rawMin: 600,
    rawMax: 30000,
  },
];

export function rawFromParam(node) {
  if (node == null) return null;
  if (typeof node === 'number') return node;
  if (typeof node === 'object' && node.value != null) return Number(node.value);
  const n = Number(node);
  return Number.isFinite(n) ? n : null;
}

export function toEngineering(key, raw) {
  const field = CYCLE_FIELDS.find((f) => f.key === key);
  if (field == null || raw == null || !Number.isFinite(Number(raw))) return null;
  return Number(raw) / field.rawScale;
}

export function toRaw(key, engineering) {
  const field = CYCLE_FIELDS.find((f) => f.key === key);
  if (field == null || engineering == null || !Number.isFinite(Number(engineering))) return null;
  return Math.round(Number(engineering) * field.rawScale);
}

export function liveTimingsFromSummary(summary) {
  const live = summary?.timing?.live || {};
  const out = {};
  CYCLE_FIELDS.forEach((field) => {
    const raw = rawFromParam(live[field.key]);
    out[field.key] = raw;
  });
  return out;
}

export function validateEngineering(key, engineering) {
  const field = CYCLE_FIELDS.find((f) => f.key === key);
  if (!field) return 'Unknown field';
  const n = Number(engineering);
  if (!Number.isFinite(n)) return `${field.label} must be a number`;
  if (n < field.engMin || n > field.engMax) {
    return `${field.label} must be ${field.engMin}–${field.engMax} ${field.displayUnit}`;
  }
  return null;
}

export function buildApplyPayload(engineeringValues) {
  const parameters = {};
  CYCLE_FIELDS.forEach((field) => {
    const raw = toRaw(field.key, engineeringValues[field.key]);
    parameters[field.key] = { value: raw, dataType: 'number' };
  });
  return { parameters };
}
