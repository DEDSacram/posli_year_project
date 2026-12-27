import { useEffect, useRef, type ReactElement, type ReactNode } from "react";
import { useFocusTrap } from "./useFocusTrap";

interface ConfirmDialogProps {
  open: boolean;
  title: string;
  message?: string;
  confirmLabel?: string;
  cancelLabel?: string;
  danger?: boolean;
  onConfirm: () => void;
  onCancel: () => void;
  confirmDisabled?: boolean;
  children?: ReactNode;
}

/** Potvrzovací dialog místo window.confirm()/prompt() — fokus uvnitř, Esc = zrušit. */
export function ConfirmDialog({
  open, title, message, confirmLabel = "Potvrdit", cancelLabel = "Zrušit",
  danger = false, onConfirm, onCancel, confirmDisabled = false, children,
}: ConfirmDialogProps): ReactElement | null {
  const ref = useRef<HTMLDivElement>(null);
  useFocusTrap(open, ref);

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onCancel();
    };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [open, onCancel]);

  if (!open) return null;
  return (
    <div className="fixed inset-0 z-[65] flex items-center justify-center bg-black/50 p-4" onClick={onCancel}>
      <div
        ref={ref}
        role="alertdialog"
        aria-modal="true"
        aria-label={title}
        className="bg-white rounded-lg max-w-md w-full p-5 flex flex-col gap-3 shadow-xl"
        onClick={(e) => e.stopPropagation()}
      >
        <h2 className="text-lg font-bold text-navydeep">{title}</h2>
        {message && <p className="text-sm text-gray-600">{message}</p>}
        {children}
        <div className="flex flex-wrap gap-2 justify-end">
          <button
            onClick={onCancel}
            className="border border-gray-300 rounded px-4 py-1.5 text-sm font-semibold"
          >
            {cancelLabel}
          </button>
          <button
            data-autofocus={!children}
            disabled={confirmDisabled}
            onClick={onConfirm}
            className={`rounded px-4 py-1.5 text-sm font-semibold text-white disabled:opacity-50 ${
              danger ? "bg-brand hover:bg-red-800" : "bg-navy hover:bg-navydeep"
            }`}
          >
            {confirmLabel}
          </button>
        </div>
      </div>
    </div>
  );
}
