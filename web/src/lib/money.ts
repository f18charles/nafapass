export function formatMoney(cents: number, currency = 'KES'): string {
  const whole = cents % 100 === 0;
  const value = cents / 100;
  const formatted = new Intl.NumberFormat('en-KE', {
    minimumFractionDigits: whole ? 0 : 2,
    maximumFractionDigits: whole ? 0 : 2,
  }).format(value);
  return `${currency} ${formatted}`;
}
