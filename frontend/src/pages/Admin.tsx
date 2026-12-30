import {
  useCallback, useEffect, useRef, useState, type ReactElement, type ReactNode,
} from "react";
import { Link } from "react-router-dom";
import {
  api, downloadFile, ellipsis, fmtDate, fmtPrice, type ApiError,
} from "../api";
import { useAuth } from "../auth";
import { ConfirmDialog } from "../components/Dialogs";
import type {
  AdminUser, AuditEntry, Dac7Summary, Dispute, ModerationChatTarget, ModerationListingTarget,
  ModerationReport, ModerationReportDetail, ModerationReviewTarget, PendingVerification,
} from "../types";

type Section = "moderation" | "disputes" | "verifications" | "users" | "audit" | "dac7";

// Slugy musí odpovídat routám v App.tsx.
const SECTIONS: ReadonlyArray<readonly [Section, string, string]> = [
  ["moderation", "Moderační fronta", "moderation"],
  ["disputes", "Námitky na hodnocení", "disputes"],
  ["verifications", "Ověření obchodníků", "verifikace"],
  ["users", "Uživatelé", "uzivatele"],
  ["audit", "Audit log", "audit"],
  ["dac7", "Daňové výkazy (DAC7)", "dac7"],
];

function Panel({
  title,
  children,
  innerRef,
}: {
  title: string;
  children: ReactNode;
  innerRef?: React.RefObject<HTMLDivElement | null>;
}): ReactElement {
  return (
    <div
      ref={innerRef}
      className="bg-white border border-gray-200 rounded-xl p-5 scroll-mt-4"
    >
      <h2 className="text-lg font-bold text-navydeep mb-3">{title}</h2>
      {children}
    </div>
  );
}

function Empty({ children }: { children: ReactNode }): ReactElement {
  return <p className="text-sm text-gray-500">{children}</p>;
}

function ChatTargetDetail({ target }: { target: ModerationChatTarget }): ReactElement {
  return (
    <div className="flex flex-col gap-2">
      <p className="text-sm">
        <strong>Chat #{target.id}</strong> k inzerátu{" "}
        <em>{target.listingTitle || `#${target.listingId}`}</em> · kupující{" "}
        <strong>{target.buyerName || `#${target.buyerId}`}</strong> · prodejce{" "}
        <strong>{target.sellerName || `#${target.sellerId}`}</strong>
        {target.hiddenAt && (
          <span className="ml-2 text-xs font-semibold text-brand">· skryto {fmtDate(target.hiddenAt)}</span>
        )}
      </p>
      <div className="max-h-80 overflow-y-auto rounded border border-gray-200 bg-white p-3 flex flex-col gap-2">
        {!target.messages.length && <p className="text-sm text-gray-500">Konverzace nemá žádné zprávy.</p>}
        {target.messages.map((m) => (
          m.kind === "system" ? (
            <p key={m.id} className="self-center text-xs text-gray-500 bg-gray-50 border border-gray-200 rounded-full px-3 py-1 text-center">
              {m.bodyText}
            </p>
          ) : (
            <div key={m.id} className="text-sm">
              <p className="text-xs text-gray-500">
                <strong>{m.senderName || `#${m.senderId}`}</strong> · {fmtDate(m.sentAt)}
                {m.kind === "offer" && (
                  <span className="ml-1 text-amber-700">
                    · nabídka {m.offerPriceCzk != null ? fmtPrice(m.offerPriceCzk) : ""}
                    {m.offerStatus ? ` (${{ pending: "čeká", accepted: "přijato", rejected: "zamítnuto" }[m.offerStatus] ?? m.offerStatus})` : ""}
                  </span>
                )}
              </p>
              <p className="[overflow-wrap:anywhere] text-gray-800">{m.bodyText}</p>
            </div>
          )
        ))}
      </div>
    </div>
  );
}

function ListingTargetDetail({ target }: { target: ModerationListingTarget }): ReactElement {
  return (
    <div className="text-sm flex flex-col gap-1">
      <p>
        <strong>{target.title}</strong> · {fmtPrice(target.priceCzk)} · {target.status} ·{" "}
        {target.sellerName || `#${target.sellerId}`} · {fmtDate(target.createdAt)}
      </p>
      <p className="text-xs text-gray-500">
        {target.category} · {target.condition} · {target.city}
      </p>
      <p className="whitespace-pre-wrap [overflow-wrap:anywhere] text-gray-800">{target.description}</p>
    </div>
  );
}

function ReviewTargetDetail({ target }: { target: ModerationReviewTarget }): ReactElement {
  return (
    <div className="text-sm flex flex-col gap-1">
      <p>
        <strong>Recenze #{target.id}</strong> · {target.rating} ★ ·{" "}
        {target.reviewerName || `#${target.reviewerId}`} → {target.revieweeName || `#${target.revieweeId}`}{" "}
        (jako {target.revieweeRole === "buyer" ? "kupující" : "prodejce"}) · {target.moderationStatus}
      </p>
      <p className="text-xs text-gray-500">
        Inzerát: {target.listingTitle || `#${target.listingId}`} · {fmtDate(target.createdAt)}
      </p>
      <p className="whitespace-pre-wrap [overflow-wrap:anywhere] text-gray-800">{target.text}</p>
      {target.responseText && (
        <p className="text-xs text-gray-600">Odpověď: {target.responseText}</p>
      )}
    </div>
  );
}

/** Administrace: moderace, námitky, ověření obchodníků, uživatelé, audit a daňové výkazy. */
export default function Admin({ section }: { section?: Section }): ReactElement {
  const { user, isAdmin, roles } = useAuth();
  const canSupport = roles.includes("SUPPORT");
  const canCompliance = roles.includes("COMPLIANCE");
  const canFinance = roles.includes("FINANCE");
  const canAdmin = roles.includes("ADMIN");
  const canUsers = canSupport || canAdmin;
  const visibleSections = SECTIONS.filter(([key]) =>
    key === "moderation" || key === "disputes" ? canSupport
      : key === "verifications" || key === "audit" ? canCompliance
      : key === "users" ? canUsers
      : key === "dac7" ? canFinance
      : false);
  const [queue, setQueue] = useState<ModerationReport[]>([]);
  const [disputes, setDisputes] = useState<Dispute[]>([]);
  const [disputeNotes, setDisputeNotes] = useState<Record<number, string>>({});
  const [verifications, setVerifications] = useState<PendingVerification[]>([]);
  const [verifyNotes, setVerifyNotes] = useState<Record<number, string>>({});
  const [users, setUsers] = useState<AdminUser[]>([]);
  const [userQuery, setUserQuery] = useState("");
  const [audit, setAudit] = useState<AuditEntry[]>([]);
  const [auditAction, setAuditAction] = useState("");
  const [year, setYear] = useState(String(new Date().getFullYear()));
  const [format, setFormat] = useState("csv");
  const [summary, setSummary] = useState<Dac7Summary | null>(null);
  const [error, setError] = useState("");
  const [blockTarget, setBlockTarget] = useState<AdminUser | null>(null);
  const [blockReason, setBlockReason] = useState("");
  const [detailId, setDetailId] = useState<number | null>(null);
  const [detail, setDetail] = useState<ModerationReportDetail | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState("");

  const moderationRef = useRef<HTMLDivElement>(null);
  const disputesRef = useRef<HTMLDivElement>(null);
  const verificationsRef = useRef<HTMLDivElement>(null);
  const usersRef = useRef<HTMLDivElement>(null);
  const auditRef = useRef<HTMLDivElement>(null);
  const dac7Ref = useRef<HTMLDivElement>(null);
  // Filtry držíme v ref, aby loadAll neměnil identitu při každém stisku klávesy
  // (jinak by se efekt přemountoval a posílal admin requesty na každý znak).
  const filtersRef = useRef({ userQuery, auditAction, year });
  filtersRef.current = { userQuery, auditAction, year };

  const loadAll = useCallback(async (overrides?: { q?: string; action?: string; year?: string }) => {
    setError("");
    const qText = overrides?.q ?? filtersRef.current.userQuery;
    const actionText = overrides?.action ?? filtersRef.current.auditAction;
    const yearText = overrides?.year ?? filtersRef.current.year;
    try {
      const [q, d, v, u, a, s] = await Promise.all([
        canSupport ? api.adminQueue(50).catch(() => ({ data: [] as ModerationReport[] }))
          : Promise.resolve({ data: [] as ModerationReport[] }),
        canSupport ? api.adminDisputes(50).catch(() => ({ data: [] as Dispute[], openCount: 0 }))
          : Promise.resolve({ data: [] as Dispute[], openCount: 0 }),
        canCompliance ? api.adminVerifications().catch(() => ({ data: [] as PendingVerification[] }))
          : Promise.resolve({ data: [] as PendingVerification[] }),
        canUsers ? api.adminUsers(new URLSearchParams({ q: qText, limit: "50" })).catch(() => ({
          data: [] as AdminUser[],
          nextCursor: null,
        })) : Promise.resolve({ data: [] as AdminUser[], nextCursor: null }),
        canCompliance
          ? api.adminAudit(new URLSearchParams({ limit: "50", ...(actionText ? { action: actionText } : {}) }))
            .catch(() => ({ data: [] as AuditEntry[], nextCursor: null }))
          : Promise.resolve({ data: [] as AuditEntry[], nextCursor: null }),
        canFinance ? api.adminDac7Summary(Number(yearText) || new Date().getFullYear()).catch(() => null)
          : Promise.resolve(null),
      ]);
      setQueue(q.data ?? []);
      setDisputes(d.data ?? []);
      setVerifications(v.data ?? []);
      setUsers(u.data ?? []);
      setAudit(a.data ?? []);
      setSummary(s);
    } catch (e) {
      setError((e as ApiError).message);
    }
  }, [canSupport, canCompliance, canFinance, canUsers]);

  useEffect(() => {
    if (user && isAdmin) void loadAll();
  }, [user, isAdmin, loadAll]);

  // Podrouty /admin/… přejíždějí na příslušnou sekci.
  useEffect(() => {
    const refs: Partial<Record<Section, React.RefObject<HTMLDivElement | null>>> = {
      dac7: dac7Ref,
      moderation: moderationRef,
      disputes: disputesRef,
      verifications: verificationsRef,
      users: usersRef,
      audit: auditRef,
    };
    if (!section) return;
    refs[section]?.current?.scrollIntoView({ block: "start" });
  }, [section, queue, disputes, verifications]);

  const guard = async (fn: () => Promise<unknown>) => {
    setError("");
    try {
      await fn();
      await loadAll();
      setDetailId(null);
      setDetail(null);
    } catch (e) {
      setError((e as ApiError).message);
    }
  };

  const toggleDetail = async (id: number) => {
    if (detailId === id) {
      setDetailId(null);
      setDetail(null);
      return;
    }
    setDetailId(id);
    setDetail(null);
    setDetailError("");
    setDetailLoading(true);
    try {
      setDetail(await api.adminReportDetail(id));
    } catch (e) {
      setDetailError((e as ApiError).message);
    } finally {
      setDetailLoading(false);
    }
  };

  const decide = (id: number, how: "approve" | "remove") =>
    guard(() => api.adminDecideReport(id, how));

  const resolveDispute = (id: number, decision: "uphold" | "reject") =>
    guard(() => api.adminResolveDispute(id, decision, disputeNotes[id] || undefined));

  const decideVerification = (userId: number, approve: boolean) =>
    guard(() => api.adminDecideVerification(userId, approve, verifyNotes[userId] || undefined));

  const download = async (detail: boolean) => {
    const suffix = detail ? "-sales" : "";
    const ext = format === "xml" ? "xml" : "csv";
    try {
      await downloadFile(
        `/admin/dac7/export?year=${year}&format=${format}${detail ? "&detail=true" : ""}`,
        `dac7-${year}${suffix}.${ext}`,
      );
    } catch (e) {
      setError((e as Error).message);
    }
  };

  const openDocument = async (userId: number) => {
    setError("");
    try {
      const res = await api.adminVerificationDocumentUrl(userId);
      window.open(res.url, "_blank", "noopener,noreferrer");
    } catch (e) {
      setError((e as ApiError).message);
    }
  };

  if (!user) {
    return (
      <div className="container mx-auto px-4 py-10">
        <p>
          Přihlaste se jako administrátor.{" "}
          <Link to="/prihlaseni" className="text-brand font-semibold">
            Přihlásit
          </Link>
        </p>
      </div>
    );
  }

  if (!isAdmin) {
    return (
      <div className="container mx-auto px-4 py-10">
        <p className="text-gray-700">
          Administrace je dostupná jen uživatelům s administrační rolí.{" "}
          <Link to="/" className="text-brand font-semibold">
            Zpět na úvod
          </Link>
        </p>
      </div>
    );
  }

  return (
    <div className="container mx-auto px-4 py-10 max-w-5xl flex flex-col gap-6">
      <h1 className="text-3xl font-bold text-navydeep">Administrace</h1>

      <nav className="flex flex-wrap gap-2 text-sm">
        {visibleSections.map(([key, label, slug]) => (
          <Link
            key={key}
            to={`/admin/${slug}`}
            className="border border-gray-300 rounded px-3 py-1 hover:border-navy hover:text-navy"
          >
            {label}
          </Link>
        ))}
      </nav>

      {error && <p className="text-brand text-sm">{error}</p>}

      {canSupport && (<><Panel title="Moderační fronta" innerRef={moderationRef}>
        {!queue.length && <Empty>Fronta je prázdná.</Empty>}
        {queue.map((r) => (
          <div key={r.id} className="py-2 border-b border-gray-100 text-sm">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="min-w-0 [overflow-wrap:anywhere]">
                #{r.id} · {r.targetType}:{r.targetId} · {ellipsis(r.reason, 70)}{" "}
                {r.trustedFlagger && <strong className="text-brand">(důvěryhodný hlásič)</strong>}
                <span className="text-gray-400"> · {fmtDate(r.createdAt)}</span>
              </span>
              <span className="flex flex-wrap gap-2 shrink-0">
                <button
                  onClick={() => void toggleDetail(r.id)}
                  className="border border-gray-300 text-gray-700 rounded px-3 py-1 text-sm hover:border-navy hover:text-navy"
                >
                  {detailId === r.id ? "Skrýt obsah" : "Zobrazit obsah"}
                </button>
                <button
                  onClick={() => void decide(r.id, "approve")}
                  className="border border-navy text-navy rounded px-3 py-1 text-sm"
                >
                  Ponechat
                </button>
                <button
                  onClick={() => void decide(r.id, "remove")}
                  className="bg-brand text-white rounded px-3 py-1 text-sm"
                >
                  Odstranit
                </button>
              </span>
            </div>
            {detailId === r.id && (
              <div className="mt-3 rounded-lg border border-gray-200 bg-gray-50 p-3">
                {detailLoading && <p className="text-sm text-gray-500">Načítám obsah hlášení…</p>}
                {detailError && <p className="text-sm text-brand">{detailError}</p>}
                {detail && !detailLoading && (
                  <div className="flex flex-col gap-2">
                    <p className="text-xs text-gray-600">
                      Hlásil: <strong>{detail.reporterName || `#${detail.report.reporterId}`}</strong>
                      {" · "}Důvod: <span className="[overflow-wrap:anywhere]">{detail.report.reason}</span>
                    </p>
                    {!detail.target && (
                      <p className="text-sm text-gray-500">Cílový obsah už neexistuje.</p>
                    )}
                    {detail.report.targetType === "chat" && detail.target && (
                      <ChatTargetDetail target={detail.target as ModerationChatTarget} />
                    )}
                    {detail.report.targetType === "listing" && detail.target && (
                      <ListingTargetDetail target={detail.target as ModerationListingTarget} />
                    )}
                    {detail.report.targetType === "review" && detail.target && (
                      <ReviewTargetDetail target={detail.target as ModerationReviewTarget} />
                    )}
                  </div>
                )}
              </div>
            )}
          </div>
        ))}
      </Panel>

      <Panel title={`Námitky na hodnocení${disputes.length ? ` (${disputes.length} otevřených)` : ""}`} innerRef={disputesRef}>
        {!disputes.length && <Empty>Žádné otevřené námitky.</Empty>}
        {disputes.map((d) => (
          <div key={d.id} className="py-3 border-b border-gray-100 text-sm flex flex-col gap-2">
            <div className="flex flex-wrap justify-between gap-2">
              <span className="min-w-0 [overflow-wrap:anywhere]">
                <strong>#{d.id}</strong> · recenze #{d.reviewId} · prodejce #{d.disputerId} ·{" "}
                {fmtDate(d.createdAt)}
              </span>
              <span className="flex flex-wrap gap-2 shrink-0">
                <button
                  onClick={() => void resolveDispute(d.id, "uphold")}
                  className="bg-brand text-white rounded px-3 py-1 text-sm"
                >
                  Potvrdit námitku
                </button>
                <button
                  onClick={() => void resolveDispute(d.id, "reject")}
                  className="border border-navy text-navy rounded px-3 py-1 text-sm"
                >
                  Zamítnout
                </button>
              </span>
            </div>
            <p className="text-gray-700">{d.reason}</p>
            <input
              value={disputeNotes[d.id] ?? ""}
              onChange={(e) => setDisputeNotes((s) => ({ ...s, [d.id]: e.target.value }))}
              placeholder="Poznámka k rozhodnutí (volitelné, uloží se do auditu)…"
              className="border border-gray-300 rounded px-3 py-1.5 text-sm"
            />
            <p className="text-xs text-gray-500">
              Potvrzení námitky recenzi odstraní a nepočítá se do hodnocení prodejce; zamítnutí ji
              ponechá v platnosti.
            </p>
          </div>
        ))}
      </Panel></>)}

      {canCompliance && (<Panel title="Ověření obchodníků" innerRef={verificationsRef}>
        {!verifications.length && (
          <Empty>Žádný obchodník nečeká na posouzení dokladu.</Empty>
        )}
        {verifications.map((v) => (
          <div key={v.userId} className="py-3 border-b border-gray-100 text-sm flex flex-col gap-2">
            <div className="flex flex-wrap justify-between gap-2">
              <span className="min-w-0 [overflow-wrap:anywhere]">
                <strong>{v.displayName || `#${v.userId}`}</strong> · #{v.userId} ·{" "}
                {v.hasIco ? "IČo má" : "IČo chybí"} ·{" "}
                {v.selfCert ? "čestné prohlášení ano" : "čestné prohlášení ne"} ·{" "}
                {fmtDate(v.submittedAt)}
              </span>
              <span className="flex flex-wrap gap-2 shrink-0">
                <button
                  onClick={() => void openDocument(v.userId)}
                  className="border border-navy text-navy rounded px-3 py-1 text-sm"
                >
                  Zobrazit doklad
                </button>
                <button
                  onClick={() => void decideVerification(v.userId, true)}
                  className="bg-navy text-white rounded px-3 py-1 text-sm"
                >
                  Potvrdit
                </button>
                <button
                  onClick={() => void decideVerification(v.userId, false)}
                  className="bg-brand text-white rounded px-3 py-1 text-sm"
                >
                  Odmítnout
                </button>
              </span>
            </div>
            <input
              value={verifyNotes[v.userId] ?? ""}
              onChange={(e) => setVerifyNotes((s) => ({ ...s, [v.userId]: e.target.value }))}
              placeholder="Poznámka pro prodejce (zobrazí se v jeho účtu)…"
              className="border border-gray-300 rounded px-3 py-1.5 text-sm"
            />
          </div>
        ))}
        <p className="text-xs text-gray-500 mt-2">
          Po potvrzení se u prodejce objeví odznak „Ověřený obchodník“. Obsah dokladu se
          zobrazuje jen přes krátkodobě podepsaný odkaz a každé zobrazení se audituje.
        </p>
      </Panel>)}

      {canUsers && (<Panel title="Uživatelé" innerRef={usersRef}>
        <div className="flex gap-2 mb-3">
          <input
            value={userQuery}
            onChange={(e) => setUserQuery(e.target.value)}
            onKeyDown={(e) => e.key === "Enter" && void loadAll()}
            placeholder="Hledat podle přesného e-mailu nebo jména…"
            className="flex-1 border border-gray-300 rounded px-3 py-1.5 text-sm"
          />
          <button
            onClick={() => void loadAll()}
            className="border border-navy text-navy rounded px-3 py-1.5 text-sm font-semibold"
          >
            Hledat
          </button>
        </div>
        {!users.length && <Empty>Žádní uživatelé.</Empty>}
        {users.map((u) => (
          <div
            key={u.id}
            className="flex flex-wrap items-center justify-between gap-2 py-2 border-b border-gray-100 text-sm"
          >
            <span className="min-w-0 [overflow-wrap:anywhere]">
              <strong>{u.displayName}</strong> · {u.email ?? "—"} · {u.sellerType}
              {u.roles?.length ? ` · ${u.roles.join(", ")}` : ""}
              {u.deleted && " · smazaný účet"}
              {u.blocked && (
                <span className="text-brand font-semibold">
                  {" "}
                  · zablokován{u.blockReason ? `: ${u.blockReason}` : ""}
                </span>
              )}
            </span>
            {canAdmin && (
              <span className="flex flex-wrap gap-1">
                {["SUPPORT", "COMPLIANCE", "FINANCE", "ADMIN"].map((role) => {
                  const active = u.roles?.includes(role) ?? false;
                  return (
                    <button
                      key={role}
                      onClick={() => {
                        const next = new Set(u.roles ?? []);
                        if (active) next.delete(role); else next.add(role);
                        void guard(() => api.adminSetRoles(u.id, [...next]));
                      }}
                      className={`rounded px-2 py-0.5 text-xs border ${
                        active ? "bg-navy text-white border-navy" : "border-gray-300 text-gray-600"
                      }`}
                    >
                      {role}
                    </button>
                  );
                })}
              </span>
            )}
            {!u.isAdmin &&
              (u.blocked ? (
                <button
                  onClick={() => void guard(() => api.adminUnblockUser(u.id))}
                  className="border border-navy text-navy rounded px-3 py-1 text-sm"
                >
                  Odblokovat
                </button>
              ) : (
                <button
                  onClick={() => { setBlockReason(""); setBlockTarget(u); }}
                  className="border border-brand text-brand rounded px-3 py-1 text-sm"
                >
                  Blokovat
                </button>
              ))}
          </div>
        ))}
      </Panel>)}

      {canCompliance && (<Panel title="Audit log" innerRef={auditRef}>
        <div className="flex flex-wrap gap-2 mb-3">
          <input
            value={auditAction}
            onChange={(e) => setAuditAction(e.target.value)}
            onKeyDown={(e) => e.key === "Enter" && void loadAll()}
            placeholder="Filtrovat podle akce (např. TRADER_VERIFICATION_APPROVED)…"
            className="flex-1 border border-gray-300 rounded px-3 py-1.5 text-sm font-mono"
          />
          <button
            onClick={() => void loadAll()}
            className="border border-navy text-navy rounded px-3 py-1.5 text-sm font-semibold"
          >
            Filtrovat
          </button>
        </div>
        {!audit.length && <Empty>Záznamy nejsou.</Empty>}
        {audit.map((a) => (
          <div
            key={a.id}
            className="flex flex-wrap justify-between gap-2 py-1.5 border-b border-gray-50 text-xs font-mono"
          >
            <span className="min-w-0 [overflow-wrap:anywhere]">
              {fmtDate(a.createdAt)} · {a.action}
              {a.targetType ? ` · ${a.targetType}${a.targetId != null ? `:${a.targetId}` : ""}` : ""}
            </span>
            <span className="text-gray-400">aktor #{a.actorId ?? "—"}</span>
          </div>
        ))}
      </Panel>)}

      {canFinance && (<Panel title="Daňové výkazy (DAC7)" innerRef={dac7Ref}>
        {summary && (
          <div className="grid grid-cols-2 md:grid-cols-4 gap-2 mb-4 text-sm">
            <div>
              <p className="text-xs text-gray-500">Rok</p>
              <p className="font-bold text-navydeep">{summary.year}</p>
            </div>
            <div>
              <p className="text-xs text-gray-500">Prodejců</p>
              <p className="font-bold text-navydeep">{summary.sellerCount}</p>
            </div>
            <div>
              <p className="text-xs text-gray-500">Nad prahem</p>
              <p className={`font-bold ${summary.reportableSellerCount > 0 ? "text-brand" : "text-navydeep"}`}>
                {summary.reportableSellerCount}
              </p>
            </div>
            <div>
              <p className="text-xs text-gray-500">Prodejů / obrat</p>
              <p className="font-bold text-navydeep">
                {summary.totalSales} · {fmtPrice(summary.totalAmountCzk)}
              </p>
            </div>
          </div>
        )}

        <div className="flex flex-wrap gap-2 items-center">
          <input
            type="number"
            value={year}
            onChange={(e) => setYear(e.target.value)}
            onBlur={() => void loadAll({ year })}
            onKeyDown={(e) => e.key === "Enter" && void loadAll({ year })}
            aria-label="Rok"
            className="w-24 border border-gray-300 rounded px-2 py-1.5 text-sm"
          />
          <select
            value={format}
            onChange={(e) => setFormat(e.target.value)}
            aria-label="Formát"
            className="border border-gray-300 rounded px-2 py-1.5 text-sm"
          >
            <option value="csv">CSV</option>
            <option value="xml">XML</option>
          </select>
          <button
            onClick={() => void download(false)}
            className="bg-navy text-white rounded px-4 py-1.5 text-sm font-semibold"
          >
            Souhrn prodejců
          </button>
          <button
            onClick={() => void download(true)}
            className="border border-navy text-navy rounded px-4 py-1.5 text-sm font-semibold"
          >
            Detail prodejů
          </button>
        </div>
        <p className="text-xs text-gray-500 mt-2">
          Výkaz obsahuje prodejce nad práh {summary?.countThreshold ?? 30} prodejů nebo{" "}
          {fmtPrice(summary?.amountThresholdCzk ?? 50_000)} obratu ročně. Výkaz se generuje
          automaticky každý 5. ledna a jeho vyhotovení je v auditu.
        </p>
      </Panel>)}

      <ConfirmDialog
        open={blockTarget !== null}
        title={`Blokovat účet ${blockTarget?.email ?? ""}?`}
        message="Důvod se zapíše do audit logu. Uživatel se nebude moci přihlásit ani obnovit token."
        confirmLabel="Blokovat"
        confirmDisabled={!blockReason.trim()}
        danger
        onConfirm={() => {
          const target = blockTarget;
          setBlockTarget(null);
          if (target) {
            void guard(() => api.adminBlockUser(target.id, blockReason.trim()));
          }
        }}
        onCancel={() => setBlockTarget(null)}
      >
        <label className="text-sm font-semibold" htmlFor="block-reason">
          Důvod blokace
        </label>
        <input
          data-autofocus
          id="block-reason"
          value={blockReason}
          onChange={(e) => setBlockReason(e.target.value)}
          maxLength={500}
          placeholder="např. opakované podvádění"
          className="w-full border border-gray-300 rounded px-3 py-2 text-sm"
        />
      </ConfirmDialog>
    </div>
  );
}
