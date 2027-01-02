import { forwardRef, useId, type InputHTMLAttributes } from 'react';

interface TextFieldProps extends InputHTMLAttributes<HTMLInputElement> {
  label: string;
  error?: string;
  help?: string;
}

export const TextField = forwardRef<HTMLInputElement, TextFieldProps>(function TextField(
  { label, error, help, id, className = '', ...props },
  ref,
) {
  const generated = useId();
  const inputId = id || generated;
  const describedBy = [error ? `${inputId}-error` : null, help ? `${inputId}-help` : null]
    .filter(Boolean)
    .join(' ');

  return (
    <div className="space-y-1">
      <label htmlFor={inputId} className="block text-sm font-bold text-ink">
        {label}
      </label>
      <input
        ref={ref}
        id={inputId}
        aria-invalid={error ? true : undefined}
        aria-describedby={describedBy || undefined}
        className={`min-h-12 w-full rounded-lg border-2 bg-white px-3 py-2 text-base text-ink placeholder:text-ink-muted ${
          error ? 'border-danger' : 'border-line-strong'
        } ${className}`}
        {...props}
      />
      {help ? (
        <p id={`${inputId}-help`} className="text-sm text-ink-muted">
          {help}
        </p>
      ) : null}
      {error ? (
        <p id={`${inputId}-error`} className="text-sm font-bold text-danger">
          {error}
        </p>
      ) : null}
    </div>
  );
});
