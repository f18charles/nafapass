const NAIROBI = 'Africa/Nairobi';

export function formatDate(value: string | null | undefined): string {
  if (!value) return 'Date to be announced';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return 'Date to be announced';
  return new Intl.DateTimeFormat('en-KE', {
    timeZone: NAIROBI,
    weekday: 'short',
    day: 'numeric',
    month: 'short',
    year: 'numeric',
  }).format(date);
}

export function formatDateTime(value: string | null | undefined): string {
  if (!value) return 'Time to be announced';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return 'Time to be announced';
  return new Intl.DateTimeFormat('en-KE', {
    timeZone: NAIROBI,
    weekday: 'short',
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  }).format(date);
}

export function formatTimeOnly(value: string | null | undefined): string {
  if (!value) return '';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '';
  return new Intl.DateTimeFormat('en-KE', {
    timeZone: NAIROBI,
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  }).format(date);
}

export function secondsUntil(value: string | null | undefined, now = Date.now()): number {
  if (!value) return 0;
  const expiry = new Date(value).getTime();
  if (Number.isNaN(expiry)) return 0;
  return Math.max(0, Math.ceil((expiry - now) / 1000));
}
