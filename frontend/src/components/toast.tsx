import { useEffect, useState, type ReactElement } from "react";

/** Lehký toast systém místo blokujících alert() — událost lze poslat z libovolného modulu. */
export type ToastKind = "error" | "success" | "info";

const EVT = "bazar-toast";

export function toast(message: string, kind: ToastKind = "info"): void {
  if (typeof window !== "undefined") {
    window.dispatchEvent(new CustomEvent(EVT, { detail: { message, kind } }));
  }
}

export function toastError(e: unknown): void {
  toast(e instanceof Error ? e.message : String(e), "error");
}

interface ToastItem {
  id: number;
  message: string;
  kind: ToastKind;
}

const KIND_CLS: Record<ToastKind, string> = {
  error: "bg-red-600 text-white",
  success: "bg-green-600 text-white",
  info: "bg-navy text-white",
};

/** Namountovat jednou v kořeni aplikace (App Shell). */
export function ToastHost(): ReactElement {
  const [items, setItems] = useState<ToastItem[]>([]);

  useEffect(() => {
    const on = (e: Event) => {
      const detail = (e as CustomEvent<{ message: string; kind?: ToastKind }>).detail;
      const id = Date.now() + Math.random();
      setItems((prev) => [...prev.slice(-3), { id, message: detail.message, kind: detail.kind ?? "info" }]);
      setTimeout(() => setItems((prev) => prev.filter((t) => t.id !== id)), 4500);
    };
    window.addEventListener(EVT, on);
    return () => window.removeEventListener(EVT, on);
  }, []);

  if (!items.length) return <></>;
  return (
    <div className="fixed bottom-4 left-4 right-4 sm:left-auto z-[70] flex flex-col gap-2 max-w-[calc(100vw-2rem)] sm:max-w-sm" aria-live="polite">
      {items.map((t) => (
        <div
          key={t.id}
          role={t.kind === "error" ? "alert" : "status"}
          className={`${KIND_CLS[t.kind]} rounded-lg px-4 py-2.5 text-sm shadow-lg whitespace-pre-wrap [overflow-wrap:anywhere]`}
        >
          {t.message}
        </div>
      ))}
    </div>
  );
}
