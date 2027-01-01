export function isPhone(value: string): boolean {
  const compact = value.replace(/[\s-]/g, '');
  return /^(?:\+?254|0)?7\d{8}$/.test(compact);
}

export function isEmail(value: string): boolean {
  return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value.trim());
}

export function isUuid(value: string): boolean {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(
    value.trim(),
  );
}

export function normalizeCode(value: string): string {
  return value.replace(/\s+/g, '').toUpperCase();
}
