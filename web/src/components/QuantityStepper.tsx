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
          className="min-h-12 min-w-12 rounded-lg border-2 border-ink bg-white text-xl font-bold text-ink disabled:opacity-40"
        >
          −
        </button>
        <span aria-live="polite" className="min-w-8 text-center text-xl font-bold">
          {value}
        </span>
        <button
          type="button"
          onClick={() => canIncrease && onChange(value + 1)}
          disabled={!canIncrease}
          aria-label={`Increase ${label}`}
          className="min-h-12 min-w-12 rounded-lg border-2 border-ink bg-white text-xl font-bold text-ink disabled:opacity-40"
        >
          +
        </button>
      </div>
      {reason ? <p className="text-sm font-bold text-muted">{reason}</p> : null}
    </div>
  );
}
