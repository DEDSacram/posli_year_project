import { useEffect, useId, useRef, useState, type ReactElement } from "react";
import { fromIsoDate, parseCzechDate, type Validator } from "./validation";

const MONTHS = [
  "Leden", "Únor", "Březen", "Duben", "Květen", "Červen",
  "Červenec", "Srpen", "Září", "Říjen", "Listopad", "Prosinec",
];
const WEEKDAYS = ["Po", "Út", "St", "Čt", "Pá", "So", "Ne"];

const pad2 = (n: number): string => String(n).padStart(2, "0");
const isoOf = (y: number, m: number, d: number): string => `${y}-${pad2(m + 1)}-${pad2(d)}`;

/** Minimální věk, který odpovídá validaci vDob — pozdější dny v kalendáři nejdou vybrat. */
function maxBirthIso(): string {
  const now = new Date();
  const max = new Date(now.getFullYear() - 15, now.getMonth(), now.getDate());
  return isoOf(max.getFullYear(), max.getMonth(), max.getDate());
}

/** Při psaní doplní tečky do českého formátu data (05051990 → 05.05.1990). */
function formatTyping(raw: string, prev: string): string {
  const cleaned = raw.replace(/[^\d.]/g, "").slice(0, 10);
  if (/^\d+$/.test(cleaned)) {
    const d = cleaned.slice(0, 8);
    return [d.slice(0, 2), d.slice(2, 4), d.slice(4, 8)].filter(Boolean).join(".");
  }
  // Pokračování psaní roku za naformátovaným DD.MM: 05.051 → 05.05.1
  const m = /^(\d{2})\.(\d{2})(\d{1,4})$/.exec(cleaned);
  if (m && prev.endsWith(`.${m[2]}`)) return `${m[1]}.${m[2]}.${m[3]}`;
  return cleaned;
}

interface DateFieldProps {
  label: string;
  /** Hodnota v českém formátu DD.MM.RRRR (prázdný řetězec = nevyplněno). */
  value: string;
  onChange: (value: string) => void;
  validate?: Validator;
  required?: boolean;
  hint?: string;
  placeholder?: string;
  autoComplete?: string;
}

/** Textové pole pro datum v českém formátu s popover kalendářem. */
export default function DateField({
  label, value, onChange, validate, required = false, hint = "",
  placeholder = "např. 05.05.1990", autoComplete,
}: DateFieldProps): ReactElement {
  const [touched, setTouched] = useState(false);
  const [open, setOpen] = useState(false);
  const [view, setView] = useState({ year: 1990, month: 0 });
  const rootRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const uid = useId();
  const errorId = `${uid}-error`;
  const hintId = `${uid}-hint`;

  const error = validate ? validate(value) : "";
  const showError = touched && error;
  const showOk = touched && !error && String(value ?? "").trim() !== "";
  const describedBy = showError ? errorId : hint ? hintId : undefined;

  const maxIso = maxBirthIso();
  const selectedIso = parseCzechDate(value);

  const openCalendar = () => {
    if (selectedIso) {
      const [y, m] = selectedIso.split("-").map(Number);
      setView({ year: y, month: m - 1 });
    } else {
      const [y, m] = maxIso.split("-").map(Number);
      setView({ year: y, month: m - 1 });
    }
    setOpen(true);
  };

  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => {
      if (rootRef.current && !rootRef.current.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        setOpen(false);
        inputRef.current?.focus();
      }
    };
    document.addEventListener("mousedown", onDown);
    document.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("mousedown", onDown);
      document.removeEventListener("keydown", onKey);
    };
  }, [open]);

  const shiftMonth = (delta: number) => {
    setView((v) => {
      const total = v.year * 12 + v.month + delta;
      return { year: Math.floor(total / 12), month: ((total % 12) + 12) % 12 };
    });
  };

  const pickDay = (day: number) => {
    onChange(`${pad2(day)}.${pad2(view.month + 1)}.${view.year}`);
    setTouched(true);
    setOpen(false);
    inputRef.current?.focus();
  };

  const firstDay = new Date(view.year, view.month, 1);
  const offset = (firstDay.getDay() + 6) % 7; // pondělí = 0
  const daysInMonth = new Date(view.year, view.month + 1, 0).getDate();
  const cells: (number | null)[] = [
    ...Array.from({ length: offset }, () => null),
    ...Array.from({ length: daysInMonth }, (_, i) => i + 1),
  ];
  const maxYear = Number(maxIso.slice(0, 4));
  const years = Array.from({ length: maxYear - 1900 + 1 }, (_, i) => maxYear - i);

  const cls = `w-full border rounded px-3 py-2 pr-10 text-sm focus:outline-none focus:ring-1 ${
    showError
      ? "border-red-400 focus:ring-red-400 focus:border-red-400 bg-red-50/40"
      : showOk
        ? "border-green-500 focus:ring-green-500 focus:border-green-500"
        : "border-gray-300 focus:ring-navy focus:border-navy"
  }`;

  return (
    <div className="block text-sm" ref={rootRef}>
      <label className="font-medium text-gray-700" htmlFor={uid}>
        {label} {required && <span className="text-brand" aria-hidden="true">*</span>}
        {showOk && <span className="text-green-600 ml-1" aria-hidden="true">✓</span>}
      </label>
      <div className="relative mt-1">
        <input
          ref={inputRef}
          id={uid}
          type="text"
          inputMode="numeric"
          value={value}
          placeholder={placeholder}
          autoComplete={autoComplete}
          maxLength={10}
          aria-invalid={showError ? true : undefined}
          aria-describedby={describedBy}
          required={required || undefined}
          onChange={(e) => onChange(formatTyping(e.target.value, value))}
          onBlur={() => {
            setTouched(true);
            const iso = parseCzechDate(value);
            if (iso) {
              const normalized = fromIsoDate(iso);
              if (normalized !== value) onChange(normalized);
            }
          }}
          className={cls}
        />
        <button
          type="button"
          onClick={() => (open ? setOpen(false) : openCalendar())}
          aria-label="Vybrat datum z kalendáře"
          aria-haspopup="dialog"
          aria-expanded={open}
          className="absolute right-1.5 top-1/2 -translate-y-1/2 w-7 h-7 flex items-center justify-center rounded text-navy hover:bg-gray-100"
        >
          <svg
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            strokeWidth="1.8"
            strokeLinecap="round"
            strokeLinejoin="round"
            className="w-5 h-5"
            aria-hidden="true"
          >
            <rect x="3" y="5" width="18" height="16" rx="2" />
            <path d="M3 10h18M8 3v4M16 3v4" />
          </svg>
        </button>

        {open && (
          <div
            role="dialog"
            aria-label="Kalendář"
            className="absolute left-0 top-full mt-1 z-30 w-72 max-w-[calc(100vw-2rem)] bg-white border border-gray-200 rounded-lg shadow-lg p-3"
          >
            <div className="flex items-center gap-1 mb-2">
              <button
                type="button"
                onClick={() => shiftMonth(-1)}
                aria-label="Předchozí měsíc"
                className="w-8 h-8 flex items-center justify-center rounded hover:bg-gray-100 text-gray-600"
              >
                ‹
              </button>
              <select
                aria-label="Měsíc"
                value={view.month}
                onChange={(e) => setView((v) => ({ ...v, month: Number(e.target.value) }))}
                className="flex-1 min-w-0 border border-gray-300 rounded px-2 py-1 text-sm bg-white"
              >
                {MONTHS.map((name, i) => (
                  <option key={name} value={i}>{name}</option>
                ))}
              </select>
              <select
                aria-label="Rok"
                value={view.year}
                onChange={(e) => setView((v) => ({ ...v, year: Number(e.target.value) }))}
                className="w-20 border border-gray-300 rounded px-2 py-1 text-sm bg-white"
              >
                {years.map((y) => (
                  <option key={y} value={y}>{y}</option>
                ))}
              </select>
              <button
                type="button"
                onClick={() => shiftMonth(1)}
                aria-label="Následující měsíc"
                className="w-8 h-8 flex items-center justify-center rounded hover:bg-gray-100 text-gray-600"
              >
                ›
              </button>
            </div>

            <div className="grid grid-cols-7 gap-0.5 text-center text-xs text-gray-500 mb-1">
              {WEEKDAYS.map((w) => (
                <div key={w} className="py-1">{w}</div>
              ))}
            </div>
            <div className="grid grid-cols-7 gap-0.5">
              {cells.map((day, i) => {
                if (day === null) return <div key={`empty-${i}`} />;
                const iso = isoOf(view.year, view.month, day);
                const disabled = iso > maxIso;
                const selected = iso === selectedIso;
                const today = iso === isoOf(new Date().getFullYear(), new Date().getMonth(), new Date().getDate());
                return (
                  <button
                    key={iso}
                    type="button"
                    disabled={disabled}
                    aria-label={`${day}. ${view.month + 1}. ${view.year}`}
                    aria-pressed={selected}
                    onClick={() => pickDay(day)}
                    className={`h-8 rounded text-sm ${
                      selected
                        ? "bg-navy text-white font-semibold"
                        : disabled
                          ? "text-gray-300 cursor-not-allowed"
                          : `hover:bg-gray-100 text-gray-800 ${today ? "ring-1 ring-navy" : ""}`
                    }`}
                  >
                    {day}
                  </button>
                );
              })}
            </div>
          </div>
        )}
      </div>
      {/* Rezervované místo pro hlášku — chyba/hint nesmí posouvat okolní pole. */}
      <span
        id={showError ? errorId : hint ? hintId : undefined}
        role={showError ? "alert" : undefined}
        className={`block text-xs mt-1 min-h-[16px] ${showError ? "text-red-600" : "text-gray-400"}`}
      >
        {showError ? error : hint || " "}
      </span>
    </div>
  );
}
