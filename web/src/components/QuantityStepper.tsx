interface QuantityStepperProps {
  value: number;
  min?: number;
  max: number;
  onChange: (value: number) => void;
  reason?: string;
  label?: string;
}

export function QuantityStepper({
  value,
  min = 0,
  max,
  onChange,
  reason,
  label = 'Quantity',
}: QuantityStepperProps) {
  const canDecrease = value > min;
  const canIncrease = value < max;

  return (
    <div className="space-y-1">
      <div className="flex items-center gap-3" role="group" aria-label={label}>
        <button
          type="button"
          onClick={() => canDecrease && onChange(value - 1)}
          disabled={!canDecrease}
          aria-label={`Decrease ${label}`}
          className="min-h-12 min-w-12 rounded-badge border-2 border-line bg-surface text-xl font-bold text-ink disabled:opacity-40"
        >
          −
        </button>
        <span aria-live="polite" className="min-w-8 text-center text-xl font-bold text-ink">
          {value}
        </span>
        <button
          type="button"
          onClick={() => canIncrease && onChange(value + 1)}
          disabled={!canIncrease}
          aria-label={`Increase ${label}`}
          className="min-h-12 min-w-12 rounded-badge border-2 bg-surface text-xl font-bold disabled:opacity-40"
          style={{
            borderColor: canIncrease ? 'var(--color-lead)' : 'var(--color-line)',
            color: canIncrease ? 'var(--color-lead)' : 'var(--color-ink-muted)',
          }}
        >
          +
        </button>
      </div>
      {reason ? <p className="text-sm font-bold text-ink-muted">{reason}</p> : null}
    </div>
  );
}