import { Icon, type IconName } from './icons';

export type ScanVariant = 'admitted' | 'already_used' | 'not_valid' | 'could_not_check';

const configs: Record<
  ScanVariant,
  { words: string; detail: string; icon: IconName; className: string; text: string }
> = {
  admitted: {
    words: 'Admitted',
    detail: 'This ticket entered once.',
    icon: 'check',
    className: 'bg-success',
    text: 'text-white',
  },
  already_used: {
    words: 'Already used',
    detail: 'This ticket was scanned before.',
    icon: 'warning',
    className: 'bg-marigold',
    text: 'text-ink',
  },
  not_valid: {
    words: 'Not valid',
    detail: 'This ticket is unknown, void, or for another event.',
    icon: 'x',
    className: 'bg-danger',
    text: 'text-white',
  },
  could_not_check: {
    words: 'Could not check',
    detail: 'No connection or service error. Do not admit from this screen.',
    icon: 'refresh',
    className: 'bg-ink',
    text: 'text-white',
  },
};

export function ScanResult({
  variant,
  detail,
  onDismiss,
}: {
  variant: ScanVariant;
  detail?: string;
  onDismiss?: () => void;
}) {
  const config = configs[variant];
  return (
    <div
      role={variant === 'could_not_check' || variant === 'not_valid' ? 'alert' : 'status'}
      className={`flex min-h-screen flex-col items-center justify-center gap-4 p-6 text-center ${config.className} ${config.text}`}
    >
      <Icon name={config.icon} className="h-24 w-24" />
      <h2 className="font-display text-4xl font-extrabold">{config.words}</h2>
      <p className="text-lg">{detail || config.detail}</p>
      {onDismiss ? (
        <button
          type="button"
          onClick={onDismiss}
          className="min-h-12 rounded-lg border-2 border-current px-6 py-2 text-lg font-bold"
        >
          Scan next ticket
        </button>
      ) : null}
    </div>
  );
}
