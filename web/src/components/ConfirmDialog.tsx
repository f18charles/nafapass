import { useEffect, useRef, type ReactNode } from 'react';
import { Button } from './Button';

interface ConfirmDialogProps {
  open: boolean;
  title: string;
  effect: string;
  confirmLabel: string;
  cancelLabel?: string;
  danger?: boolean;
  loading?: boolean;
  confirmDisabled?: boolean;
  children?: ReactNode;
  onConfirm: () => void;
  onCancel: () => void;
}

export function ConfirmDialog({
  open,
  title,
  effect,
  confirmLabel,
  cancelLabel = 'Cancel',
  danger = false,
  loading = false,
  confirmDisabled = false,
  children,
  onConfirm,
  onCancel,
}: ConfirmDialogProps) {
  const confirmRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (!open) return;
    confirmRef.current?.focus();
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onCancel();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, onCancel]);

  if (!open) return null;
  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-ink/70 p-4">
      <div
        role="dialog"
        aria-modal="true"
        aria-labelledby="confirm-title"
        aria-describedby="confirm-effect"
        className="w-full max-w-md rounded-xl border-2 border-ink bg-white p-5"
      >
        <h2 id="confirm-title" className="font-display text-xl font-bold text-ink">
          {title}
        </h2>
        <p id="confirm-effect" className="mt-2 text-base text-ink">
          {effect}
        </p>
        {children ? <div className="mt-4">{children}</div> : null}
        <div className="mt-5 flex flex-col gap-2 sm:flex-row-reverse">
          <Button
            ref={confirmRef}
            variant={danger ? 'danger' : 'primary'}
            loading={loading}
            disabled={confirmDisabled}
            onClick={onConfirm}
            className="sm:flex-1"
          >
            {confirmLabel}
          </Button>
          <Button variant="secondary" onClick={onCancel} className="sm:flex-1">
            {cancelLabel}
          </Button>
        </div>
      </div>
    </div>
  );
}
