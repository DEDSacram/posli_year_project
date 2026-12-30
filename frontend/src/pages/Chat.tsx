import {
  useCallback, useEffect, useRef, useState, type FormEvent, type ReactElement,
} from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { api, fmtPrice } from "../api";
import { parseCzkInput, PRICE_MIN } from "../money";
import { useAuth } from "../auth";
import { useAlerts } from "../alerts";
import { useRealtime } from "../realtime";
import type { ChatMessage, ConversationDetail, ConversationSummary } from "../types";
import { toast, toastError } from "../components/toast";
import { ConfirmDialog } from "../components/Dialogs";
import { UserRating } from "../components/widgets";
import { listingStatusLabel } from "../components/options";

const BUYER_QUICK_REPLIES: readonly string[] = [
  "Je to ještě dostupné?",
  "Šla by sleva?",
  "Kdy by bylo možné předání?",
  "Pošlete prosím více fotek.",
];

const SELLER_QUICK_REPLIES: readonly string[] = [
  "Ano, je stále k dispozici.",
  "Děkuji za zájem, domluvme se.",
  "Kdy by se vám hodilo předání?",
  "Mohu poslat více fotek.",
];

/** Rychlé odpovědi podle role v konverzaci — kupující a prodejce mají různé. */
export function quickRepliesFor(isBuyer: boolean): readonly string[] {
  return isBuyer ? BUYER_QUICK_REPLIES : SELLER_QUICK_REPLIES;
}

const OFFER_STATUS_LABEL: Record<string, string> = {
  pending: "Čeká na vyjádření",
  accepted: "Přijato",
  rejected: "Zamítnuto",
};

/** Seznam konverzací a samotný chat 1:1 navázaný na inzerát. */
export default function Chat(): ReactElement | null {
  const { id } = useParams();
  const { user } = useAuth();
  const { markConversationSeen, refresh } = useAlerts();
  const { connected: liveConnected, subscribe } = useRealtime();
  const nav = useNavigate();

  const [summaries, setSummaries] = useState<ConversationSummary[]>([]);
  const [detail, setDetail] = useState<ConversationDetail | null>(null);
  const [msgs, setMsgs] = useState<ChatMessage[]>([]);
  const [hasOlder, setHasOlder] = useState(false);
  const [loadingOlder, setLoadingOlder] = useState(false);
  const [draft, setDraft] = useState("");
  const [offerDraft, setOfferDraft] = useState("");
  const [offerBusy, setOfferBusy] = useState(false);
  const [reportOpen, setReportOpen] = useState(false);
  const [reportReason, setReportReason] = useState("");
  const [reportBusy, setReportBusy] = useState(false);
  const [acceptTarget, setAcceptTarget] = useState<{ messageId: number; price: number } | null>(null);
  const [acceptBusy, setAcceptBusy] = useState(false);
  const [rejectTarget, setRejectTarget] = useState<{ messageId: number; price: number } | null>(null);
  const [rejectBusy, setRejectBusy] = useState(false);
  const [reserveConfirm, setReserveConfirm] = useState(false);
  const [reserveBusy, setReserveBusy] = useState(false);
  const [completeConfirm, setCompleteConfirm] = useState(false);
  const [completeBusy, setCompleteBusy] = useState(false);
  const [cancelConfirm, setCancelConfirm] = useState(false);
  const [cancelBusy, setCancelBusy] = useState(false);

  const listRef = useRef<HTMLDivElement>(null);
  const skipScrollRef = useRef(false);
  const convId = id ? Number(id) : null;

  const appendMessage = useCallback((incoming: ChatMessage) => {
    setMsgs((prev) => {
      if (prev.some((m) => m.id === incoming.id)) {
        return prev.map((m) => (m.id === incoming.id ? incoming : m));
      }
      const next = [...prev, incoming];
      next.sort((a, b) => a.id - b.id);
      return next;
    });
  }, []);

  const loadSummaries = useCallback(async () => {
    try {
      setSummaries(await api.conversationSummary());
    } catch {
      /* seznam se nepodařilo načíst */
    }
  }, []);

  const loadDetail = useCallback(async (cid: number) => {
    try {
      setDetail(await api.conversationDetail(cid));
    } catch {
      setDetail(null);
    }
  }, []);

  const loadMessages = useCallback(async (cid: number, merge = false) => {
    try {
      const p = await api.messages(cid);
      const arr = [...(p.data ?? [])].reverse();
      if (merge) {
        setMsgs((prev) => {
          const map = new Map<number, ChatMessage>();
          for (const m of prev) map.set(m.id, m);
          for (const m of arr) map.set(m.id, m);
          return [...map.values()].sort((a, b) => a.id - b.id);
        });
      } else {
        setMsgs(arr);
        const last = arr[arr.length - 1];
        if (last) {
          markConversationSeen(cid, last.id);
          void refresh();
        }
      }
      setHasOlder((prev) => (merge ? prev || p.nextCursor != null : p.nextCursor != null));
    } catch {
      if (!merge) setMsgs([]);
    }
  }, [markConversationSeen, refresh]);

  useEffect(() => {
    if (!user) {
      nav("/prihlaseni");
      return;
    }
    void loadSummaries();
  }, [user, nav, loadSummaries]);

  useEffect(() => {
    if (!convId || !user) return;
    setMsgs([]);
    setHasOlder(false);
    setDetail(null);
    setReportOpen(false);
    setReportReason("");
    setOfferDraft("");
    setAcceptTarget(null);
    setRejectTarget(null);
    setCompleteConfirm(false);
    setCancelConfirm(false);
    void loadDetail(convId);
    void loadMessages(convId);
  }, [convId, user, loadDetail, loadMessages]);

  // Živé události: zprávy se doplní okamžitě, změny obchodu přenačtou detail.
  useEffect(() => {
    return subscribe((event) => {
      if (event.type === "chat_message") {
        const m = event.message;
        if (convId && m.conversationId === convId) {
          appendMessage(m);
          if (user && m.senderId !== user.id) {
            markConversationSeen(convId, m.id);
          }
        }
        setSummaries((prev) => prev.map((s) => (
          s.conversationId === m.conversationId
            ? { ...s, lastMessage: m }
            : s
        )));
        if (!summaries.some((s) => s.conversationId === m.conversationId)) {
          void loadSummaries();
        }
      } else if (event.type === "conversation_changed") {
        if (convId && event.conversationId === convId) {
          void loadDetail(convId);
          void loadMessages(convId, true);
        }
        void loadSummaries();
      }
    });
  }, [subscribe, convId, user, appendMessage, markConversationSeen, loadDetail, loadMessages, loadSummaries, summaries]);

  // Rolujeme jen uvnitř seznamu zpráv — nikdy neposouváme celou stránku.
  useEffect(() => {
    if (skipScrollRef.current) {
      skipScrollRef.current = false;
      return;
    }
    const el = listRef.current;
    if (el) el.scrollTop = el.scrollHeight;
  }, [msgs]);

  if (!user) return null;

  const activeSummary = convId ? summaries.find((s) => s.conversationId === convId) : undefined;
  const isSeller = detail ? detail.role === "seller" : !!activeSummary?.sellerId && user.id === activeSummary.sellerId;
  const isBuyer = !isSeller;
  const quickReplies = convId ? quickRepliesFor(isBuyer) : [];

  const otherId = detail
    ? (isSeller ? detail.buyerId : detail.sellerId)
    : activeSummary?.otherUserId;
  const otherName = detail?.otherUser?.displayName
    || activeSummary?.otherDisplayName
    || (otherId ? `#${otherId}` : "Protistrana");
  const listingTitle = detail?.listing?.title
    || activeSummary?.listingTitle
    || (detail ? `inzerát #${detail.listingId}` : "Inzerát");
  const listing = detail?.listing;
  const activeReservation = detail?.activeReservation ?? null;
  const reservationConfirmed = !!activeReservation && activeReservation.status === "confirmed";
  const reservedForThisBuyer = !!activeReservation && !!detail
    && activeReservation.buyerId === detail.buyerId && reservationConfirmed;
  const pendingForThisBuyer = !!activeReservation && !!detail
    && activeReservation.buyerId === detail.buyerId && !reservationConfirmed;
  const reservedForOther = !!activeReservation && !!detail && activeReservation.buyerId !== detail.buyerId;
  const canReserveAction = isSeller && listing?.status === "active" && !reservedForThisBuyer;
  const tx = detail?.transaction ?? null;
  const canAcceptOffers = isSeller && listing?.status === "active";
  const reservationActions = detail?.reservationActions;
  const canConfirmSale = !!reservationActions?.canConfirmSale && !!activeReservation;
  const canCancelReservation = !!reservationActions?.canCancelReservation && !!activeReservation;

  const submitMessage = async (text: string): Promise<void> => {
    if (!convId) return;
    const m = await api.sendMessage(convId, text);
    appendMessage(m);
    markConversationSeen(convId, m.id);
  };

  const send = async (e: FormEvent) => {
    e.preventDefault();
    const text = draft.trim();
    if (!text || !convId) return;
    try {
      await submitMessage(text);
      setDraft("");
    } catch (err) {
      toastError(err);
    }
  };

  const sendOffer = async (e: FormEvent) => {
    e.preventDefault();
    if (!convId) return;
    const price = parseCzkInput(offerDraft);
    if (price == null || price < PRICE_MIN) {
      toast("Zadejte nabízenou cenu v Kč (např. 1999,90).", "error");
      return;
    }
    setOfferBusy(true);
    try {
      const text = `💰 Nabízím ${fmtPrice(price)} za „${listingTitle}“. Platí?`;
      const m = await api.sendOffer(convId, price, text);
      appendMessage(m);
      markConversationSeen(convId, m.id);
      setOfferDraft("");
    } catch (err) {
      toastError(err);
    } finally {
      setOfferBusy(false);
    }
  };

  const submitReport = async (e: FormEvent) => {
    e.preventDefault();
    if (!convId) return;
    if (!reportReason.trim()) {
      toast("Napište důvod hlášení.", "error");
      return;
    }
    setReportBusy(true);
    try {
      await api.report("chat", convId, reportReason.trim());
      setReportReason("");
      setReportOpen(false);
      toast("Hlášení chatu odesláno administrátorovi. Děkujeme.", "success");
    } catch (err) {
      toastError(err);
    } finally {
      setReportBusy(false);
    }
  };

  const confirmAcceptOffer = async () => {
    if (!convId || !acceptTarget) return;
    setAcceptBusy(true);
    try {
      await api.acceptOffer(convId, acceptTarget.messageId);
      setAcceptTarget(null);
      toast(`Nabídka přijata. Cena inzerátu změněna na ${fmtPrice(acceptTarget.price)} a inzerát je rezervován.`, "success");
      await Promise.all([loadDetail(convId), loadMessages(convId, true), loadSummaries()]);
    } catch (err) {
      toastError(err);
    } finally {
      setAcceptBusy(false);
    }
  };

  const confirmRejectOffer = async () => {
    if (!convId || !rejectTarget) return;
    setRejectBusy(true);
    try {
      await api.rejectOffer(convId, rejectTarget.messageId);
      setRejectTarget(null);
      toast(`Nabídka ${fmtPrice(rejectTarget.price)} byla zamítnuta. Cena inzerátu zůstala beze změny.`, "success");
      await Promise.all([loadDetail(convId), loadMessages(convId, true), loadSummaries()]);
    } catch (err) {
      toastError(err);
    } finally {
      setRejectBusy(false);
    }
  };

  const confirmReserve = async () => {
    if (!convId) return;
    setReserveBusy(true);
    try {
      if (pendingForThisBuyer && activeReservation && reservationActions?.canConfirmReservation) {
        await api.confirmReservation(activeReservation.id);
      } else {
        await api.reserveForBuyer(convId);
      }
      setReserveConfirm(false);
      toast(
        pendingForThisBuyer
          ? "Rezervace potvrzena. Na hlavní stránce se zobrazí jako rezervovaná."
          : "Rezervace přiřazena kupujícímu. Na hlavní stránce se zobrazí jako rezervovaná.",
        "success",
      );
      await Promise.all([loadDetail(convId), loadMessages(convId, true), loadSummaries()]);
    } catch (err) {
      toastError(err);
    } finally {
      setReserveBusy(false);
    }
  };

  const confirmComplete = async () => {
    if (!convId || !activeReservation) return;
    setCompleteBusy(true);
    try {
      await api.completeReservation(activeReservation.id);
      setCompleteConfirm(false);
      toast("Prodej byl dokončen. Inzerát je označený jako prodaný.", "success");
      await Promise.all([loadDetail(convId), loadMessages(convId, true), loadSummaries()]);
    } catch (err) {
      toastError(err);
      setCompleteConfirm(false);
      await loadDetail(convId);
    } finally {
      setCompleteBusy(false);
    }
  };

  const confirmCancelReservation = async () => {
    if (!convId || !activeReservation) return;
    setCancelBusy(true);
    try {
      await api.cancelReservation(activeReservation.id);
      setCancelConfirm(false);
      toast("Rezervace byla zrušena. Inzerát se uvolnil dalším zájemcům.", "success");
      await Promise.all([loadDetail(convId), loadMessages(convId, true), loadSummaries()]);
    } catch (err) {
      toastError(err);
      setCancelConfirm(false);
      await loadDetail(convId);
    } finally {
      setCancelBusy(false);
    }
  };

  const loadOlder = async () => {
    if (!convId || loadingOlder || !msgs.length) return;
    setLoadingOlder(true);
    skipScrollRef.current = true;
    try {
      const p = await api.messages(convId, msgs[0].id);
      const older = [...(p.data ?? [])].reverse();
      setMsgs((prev) => {
        const seen = new Set(prev.map((m) => m.id));
        return [...older.filter((m) => !seen.has(m.id)), ...prev];
      });
      setHasOlder(p.nextCursor != null);
    } catch {
      /* starší zprávy se nepodařilo načíst */
    } finally {
      setLoadingOlder(false);
    }
  };

  return (
    <div className="container mx-auto px-4 py-8 max-w-6xl grid grid-cols-1 md:grid-cols-3 gap-6">
      <div className="bg-white border border-gray-200 rounded-xl p-3 max-h-80 overflow-y-auto md:max-h-[680px]">
        <div className="flex items-center justify-between px-2 py-1">
          <h2 className="font-bold text-navydeep">Konverzace</h2>
          <span
            className={`inline-flex items-center gap-1 text-[10px] font-semibold ${liveConnected ? "text-green-700" : "text-gray-400"}`}
            title={liveConnected ? "Živé aktualizace připojeny" : "Připojování živých aktualizací…"}
          >
            <span className={`w-2 h-2 rounded-full ${liveConnected ? "bg-green-500" : "bg-gray-300"}`} />
            {liveConnected ? "Živě" : "Offline"}
          </span>
        </div>
        {!summaries.length && <p className="text-sm text-gray-500 px-2">Zatím žádné.</p>}
        {summaries.map((s) => {
          const last = s.lastMessage;
          const preview = !last ? null
            : last.kind === "offer"
              ? `Nabídka ${last.offerPriceCzk != null ? fmtPrice(last.offerPriceCzk) : ""}`
              : last.bodyText;
          return (
            <Link
              key={s.conversationId}
              to={`/chat/${s.conversationId}`}
              title={`${s.otherDisplayName || `#${s.otherUserId}`} · ${s.listingTitle || `inzerát #${s.listingId}`}`}
              className={`block rounded px-2 py-2 text-sm hover:bg-cream ${
                convId === s.conversationId ? "bg-cream" : ""
              }`}
            >
              <div className="flex items-center justify-between gap-2">
                <span className={`truncate ${convId === s.conversationId ? "font-semibold" : ""}`}>
                  {s.otherDisplayName || `#${s.otherUserId}`}
                </span>
                <span className="shrink-0 text-[11px] text-gray-400">
                  {last?.sentAt ? new Date(last.sentAt).toLocaleTimeString("cs-CZ", { hour: "2-digit", minute: "2-digit" }) : ""}
                </span>
              </div>
              <p className="text-xs text-gray-600 truncate">{s.listingTitle || `inzerát #${s.listingId}`}</p>
              {preview && <p className="text-xs text-gray-500 truncate mt-0.5">{preview}</p>}
            </Link>
          );
        })}
      </div>

      <div className="md:col-span-2 bg-white border border-gray-200 rounded-xl p-4 flex flex-col h-[620px] md:h-[680px]">
        {!convId && <p className="text-sm text-gray-500">Vyberte konverzaci.</p>}
        {convId && (
          <>
            <div className="flex flex-col sm:flex-row sm:items-start sm:justify-between gap-2 border-b border-gray-100 pb-2 mb-2 text-sm">
              <div className="min-w-0 flex flex-col gap-0.5">
                <p className="min-w-0 text-gray-700 [overflow-wrap:anywhere]">
                  {isSeller ? "Kupující" : "Prodejce"}:{" "}
                  {otherId ? (
                    <Link to={`/profil/${otherId}`} className="font-semibold text-navy hover:underline">
                      {otherName}
                    </Link>
                  ) : (
                    <strong>{otherName}</strong>
                  )}
                  {otherId && (
                    <UserRating
                      userId={otherId}
                      role={isSeller ? "buyer" : "seller"}
                      showCount
                      showEmpty
                      label={isSeller ? "· hodnocení kupujícího:" : "· hodnocení prodejce:"}
                    />
                  )}
                </p>
                <p className="text-xs text-gray-500 truncate">
                  {listingTitle}
                  {listing && <> · <strong className="text-navydeep">{fmtPrice(listing.priceCzk)}</strong></>}
                  {listing && listing.status !== "active" && (
                    <span className="ml-1 text-[11px] font-semibold text-gray-600">
                      ({listingStatusLabel(listing.status)})
                    </span>
                  )}
                </p>
              </div>
              <div className="flex w-full sm:w-auto shrink-0 flex-wrap gap-1.5 sm:justify-end">
                {otherId && (
                  <Link
                    to={`/profil/${otherId}`}
                    className="border border-gray-300 text-gray-700 rounded px-2.5 py-1 text-xs font-semibold hover:border-navy hover:text-navy"
                  >
                    Profil
                  </Link>
                )}
                <Link
                  to={`/inzerat/${detail?.listingId ?? activeSummary?.listingId ?? ""}`}
                  className="border border-navy text-navy rounded px-2.5 py-1 text-xs font-semibold hover:bg-navy hover:text-white"
                >
                  Otevřít inzerát →
                </Link>
                <button
                  type="button"
                  onClick={() => setReportOpen((o) => !o)}
                  className="border border-gray-300 text-gray-600 rounded px-2.5 py-1 text-xs font-semibold hover:border-brand hover:text-brand"
                  title="Nahlásit konverzaci administrátorovi"
                >
                  🚩 Nahlásit
                </button>
              </div>
            </div>

            {reportOpen && (
              <form onSubmit={submitReport} className="mb-2 rounded-lg border border-red-200 bg-red-50 p-2.5 flex flex-col gap-2">
                <label htmlFor="chat-report-reason" className="text-xs font-semibold text-red-800">
                  Důvod nahlášení konverzace
                </label>
                <textarea
                  id="chat-report-reason"
                  value={reportReason}
                  onChange={(e) => setReportReason(e.target.value)}
                  rows={2}
                  maxLength={1000}
                  placeholder="Popište, co je v konverzaci nevhodné (spam, podvod, obtěžování…)…"
                  className="w-full border border-red-200 rounded px-2.5 py-1.5 text-sm bg-white"
                />
                <div className="flex gap-2 justify-end">
                  <button
                    type="button"
                    onClick={() => { setReportOpen(false); setReportReason(""); }}
                    className="border border-gray-300 rounded px-3 py-1 text-xs font-semibold"
                  >
                    Zrušit
                  </button>
                  <button
                    type="submit"
                    disabled={reportBusy}
                    className="bg-brand hover:bg-branddark text-white rounded px-3 py-1 text-xs font-semibold disabled:opacity-50"
                  >
                    {reportBusy ? "Odesílám…" : "Odeslat hlášení"}
                  </button>
                </div>
              </form>
            )}

            {/* Stav obchodu: Dokončeno / Rezervováno — výrazný pruh nad zprávami. */}
            {tx?.status === "completed" && (
              <div className="mb-2 rounded-lg border border-green-300 bg-green-50 px-3 py-2 text-sm text-green-800">
                <strong>Dokončeno</strong> — {isSeller ? "prodáno" : "zakoupeno"} za{" "}
                <strong>{fmtPrice(tx.priceCzk)}</strong>{" "}
                {isSeller ? `kupujícímu ${otherName}` : `od ${otherName}`}.
              </div>
            )}
            {tx?.status !== "completed" && activeReservation && !reservationConfirmed && (
              <div className="mb-2 rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900 flex flex-wrap items-center justify-between gap-2">
                <span>
                  ⏳ Rezervace za <strong>{fmtPrice(activeReservation.priceCzk)}</strong>{" "}
                  {pendingForThisBuyer
                    ? (isSeller ? `pro ${otherName} čeká na potvrzení.` : "čeká na potvrzení prodejcem.")
                    : "(aktivní rezervace jiného kupce čeká na potvrzení)."}
                </span>
                <div className="flex flex-wrap gap-1.5">
                  {canReserveAction && (
                    <button
                      type="button"
                      onClick={() => setReserveConfirm(true)}
                      className="bg-navy hover:bg-navydeep text-white rounded px-3 py-1 text-xs font-semibold"
                    >
                      {pendingForThisBuyer ? "Potvrdit rezervaci" : "Rezervovat tohoto kupujícího"}
                    </button>
                  )}
                  {canCancelReservation && (
                    <button
                      type="button"
                      onClick={() => setCancelConfirm(true)}
                      className="border border-amber-400 bg-white hover:bg-amber-100 text-amber-900 rounded px-3 py-1 text-xs font-semibold"
                    >
                      Zrušit rezervaci
                    </button>
                  )}
                </div>
              </div>
            )}
            {tx?.status !== "completed" && activeReservation && reservationConfirmed && (
              <div className="mb-2 rounded-lg border border-blue-200 bg-blue-50 px-3 py-2 text-sm text-navydeep flex flex-wrap items-center justify-between gap-2">
                <span>
                  🔒 Rezervováno za <strong>{fmtPrice(activeReservation.priceCzk)}</strong>
                  {reservedForThisBuyer
                    ? (isSeller ? ` pro ${otherName}` : " pro vás")
                    : ` (aktivní rezervace jiného kupce)`}
                </span>
                <div className="flex flex-wrap gap-1.5">
                  {canConfirmSale && (
                    <button
                      type="button"
                      onClick={() => setCompleteConfirm(true)}
                      className="bg-brand hover:bg-branddark text-white rounded px-3 py-1 text-xs font-semibold"
                    >
                      Potvrdit prodej
                    </button>
                  )}
                  {canReserveAction && (
                    <button
                      type="button"
                      onClick={() => setReserveConfirm(true)}
                      className="bg-navy hover:bg-navydeep text-white rounded px-3 py-1 text-xs font-semibold"
                    >
                      Rezervovat tohoto kupujícího
                    </button>
                  )}
                  {canCancelReservation && (
                    <button
                      type="button"
                      onClick={() => setCancelConfirm(true)}
                      className="border border-gray-300 bg-white hover:border-brand hover:text-brand text-gray-700 rounded px-3 py-1 text-xs font-semibold"
                    >
                      Zrušit rezervaci
                    </button>
                  )}
                </div>
              </div>
            )}
            {canReserveAction && !activeReservation && (
              <div className="mb-2 flex justify-end">
                <button
                  type="button"
                  onClick={() => setReserveConfirm(true)}
                  className="border border-navy text-navy rounded px-3 py-1 text-xs font-semibold hover:bg-navy hover:text-white"
                >
                  Rezervovat tohoto kupujícího ({fmtPrice(listing?.priceCzk ?? 0)})
                </button>
              </div>
            )}

            <div ref={listRef} className="flex-1 min-h-0 flex flex-col gap-2 overflow-y-auto mb-3">
              {hasOlder && (
                <button
                  type="button"
                  onClick={() => void loadOlder()}
                  disabled={loadingOlder}
                  className="self-center border border-gray-300 rounded-full px-4 py-1 text-sm hover:border-navy disabled:opacity-50"
                >
                  {loadingOlder ? "Načítám…" : "Načíst starší zprávy"}
                </button>
              )}
              {msgs.map((m) => {
                const mine = m.senderId === user.id;
                if (m.kind === "system") {
                  return (
                    <div
                      key={m.id}
                      className={`self-center max-w-[92%] rounded-full border px-3 py-1 text-xs text-center ${
                        m.bodyText.includes("Dokončeno")
                          ? "border-green-300 bg-green-50 text-green-800 font-semibold"
                          : "border-gray-200 bg-gray-50 text-gray-600"
                      }`}
                    >
                      {m.bodyText}
                    </div>
                  );
                }
                if (m.kind === "offer") {
                  const status = m.offerStatus ?? "pending";
                  const statusCls = status === "accepted"
                    ? "bg-green-100 text-green-800 border-green-300"
                    : status === "rejected"
                      ? "bg-gray-100 text-gray-600 border-gray-300"
                      : "bg-amber-100 text-amber-900 border-amber-300";
                  return (
                    <div
                      key={m.id}
                      className={`max-w-[88%] rounded-lg border border-amber-300 bg-amber-50 px-3 py-2 text-sm ${
                        mine ? "self-end" : "self-start"
                      }`}
                    >
                      <div className="flex items-center justify-between gap-3 flex-wrap">
                        <span className="text-xs font-semibold text-amber-900">
                          💰 Cenová nabídka {mine ? "(vaše)" : ""}
                        </span>
                        <span className={`text-[11px] font-semibold border rounded px-1.5 py-0.5 ${statusCls}`}>
                          {OFFER_STATUS_LABEL[status] ?? status}
                        </span>
                      </div>
                      <p className="text-xl font-bold text-navydeep mt-1">
                        {m.offerPriceCzk != null ? fmtPrice(m.offerPriceCzk) : ""}
                      </p>
                      {m.bodyText && (
                        <p className="text-xs text-gray-600 mt-0.5 [overflow-wrap:anywhere]">{m.bodyText}</p>
                      )}
                      {status === "pending" && isSeller && (
                        <div className="mt-2 pt-2 border-t border-amber-200">
                          <div className="flex flex-wrap gap-2">
                            {canAcceptOffers && (
                              <button
                                type="button"
                                onClick={() => setAcceptTarget({ messageId: m.id, price: m.offerPriceCzk ?? 0 })}
                                className="bg-green-700 hover:bg-green-800 text-white rounded px-3 py-1.5 text-xs font-semibold"
                              >
                                Přijmout nabídku
                              </button>
                            )}
                            <button
                              type="button"
                              onClick={() => setRejectTarget({ messageId: m.id, price: m.offerPriceCzk ?? 0 })}
                              className="border border-red-300 bg-white hover:bg-red-50 text-red-700 rounded px-3 py-1.5 text-xs font-semibold"
                            >
                              Zamítnout
                            </button>
                          </div>
                          {canAcceptOffers && (
                            <p className="text-[11px] text-amber-900 mt-1">
                              Přijetím se změní cena inzerátu na {m.offerPriceCzk != null ? fmtPrice(m.offerPriceCzk) : "—"} Kč
                              a inzerát bude rezervován kupujícímu {otherName}.
                            </p>
                          )}
                        </div>
                      )}
                      {status === "pending" && !isSeller && (
                        <p className="text-[11px] text-amber-900 mt-1">
                          Prodejce nabídku ještě nevyjádřil. Přijetím prodejcem se cena inzerátu změní na tuto částku.
                        </p>
                      )}
                      {status === "accepted" && (
                        <p className="text-[11px] text-green-800 mt-1">
                          Nabídka přijata — cena inzerátu byla změněna na tuto částku.
                        </p>
                      )}
                      {status === "rejected" && (
                        <p className="text-[11px] text-gray-600 mt-1">
                          Tato nabídka byla zamítnuta a cenu inzerátu nezměnila.
                        </p>
                      )}
                    </div>
                  );
                }
                return (
                  <div
                    key={m.id}
                    className={`max-w-[80%] rounded-lg px-3 py-2 text-sm [overflow-wrap:anywhere] ${
                      mine ? "self-end bg-navy text-white" : "self-start bg-gray-100"
                    }`}
                  >
                    {m.bodyText}
                  </div>
                );
              })}
              {!msgs.length && <p className="text-sm text-gray-500">Zatím bez zpráv.</p>}
            </div>

            {!!quickReplies.length && (
              <div className="flex flex-wrap gap-1.5 mb-2">
                {quickReplies.map((q) => (
                  <button
                    key={q}
                    type="button"
                    onClick={() => setDraft((d) => (d ? `${d} ${q}` : q))}
                    className="text-xs border border-gray-300 rounded-full px-2.5 py-1 hover:border-navy hover:text-navy"
                  >
                    {q}
                  </button>
                ))}
              </div>
            )}

            {isBuyer && listing?.status === "active" && (
              <form onSubmit={sendOffer} className="flex gap-2 mb-2">
                <input
                  value={offerDraft}
                  onChange={(e) => setOfferDraft(e.target.value)}
                  placeholder="Nabídnout cenu (Kč), např. 1999,90"
                  inputMode="decimal"
                  className="flex-1 min-w-0 border border-amber-300 rounded px-3 py-1.5 text-sm"
                />
                <button
                  disabled={offerBusy}
                  className="shrink-0 border border-amber-500 text-amber-900 hover:bg-amber-100 rounded px-3 py-1.5 text-sm font-semibold disabled:opacity-50"
                >
                  {offerBusy ? "Posílám…" : "Nabídnout cenu"}
                </button>
              </form>
            )}

            <form onSubmit={send} className="flex gap-2">
              <input
                value={draft}
                onChange={(e) => setDraft(e.target.value)}
                placeholder="Napsat zprávu…"
                maxLength={8192}
                className="flex-1 min-w-0 border border-gray-300 rounded px-3 py-2 text-sm"
              />
              <button className="shrink-0 bg-brand hover:bg-branddark text-white rounded px-4 py-2 text-sm font-semibold">
                Odeslat
              </button>
            </form>
          </>
        )}
      </div>

      <ConfirmDialog
        open={acceptTarget !== null}
        title={`Přijmout nabídku za ${acceptTarget ? fmtPrice(acceptTarget.price) : ""}?`}
        message={`Přijetím nabídky se cena inzerátu změní na ${acceptTarget ? fmtPrice(acceptTarget.price) : ""} a inzerát bude rezervován kupujícímu ${otherName}. Inzerát zůstane v nabídce jako rezervovaný, dokud obchod nedokončíte.`}
        confirmLabel={acceptBusy ? "Přijímám…" : "Přijmout a změnit cenu"}
        confirmDisabled={acceptBusy}
        onConfirm={() => void confirmAcceptOffer()}
        onCancel={() => setAcceptTarget(null)}
      />
      <ConfirmDialog
        open={rejectTarget !== null}
        title={`Zamítnout nabídku za ${rejectTarget ? fmtPrice(rejectTarget.price) : ""}?`}
        message={`Nabídka za ${rejectTarget ? fmtPrice(rejectTarget.price) : ""} bude zamítnuta. Cena inzerátu zůstane beze změny a kupující může poslat novou nabídku.`}
        confirmLabel={rejectBusy ? "Zamítám…" : "Zamítnout nabídku"}
        confirmDisabled={rejectBusy}
        danger
        onConfirm={() => void confirmRejectOffer()}
        onCancel={() => setRejectTarget(null)}
      />
      <ConfirmDialog
        open={reserveConfirm}
        title={pendingForThisBuyer ? "Potvrdit rezervaci tohoto kupujícího?" : "Rezervovat inzerát tomuto kupujícímu?"}
        message={pendingForThisBuyer
          ? `Potvrzením se rezervace za ${activeReservation ? fmtPrice(activeReservation.priceCzk) : "—"} přiřadí kupujícímu ${otherName} a zobrazí se na hlavní stránce jako rezervovaná. Inzerát zůstane aktivní.`
          : `Inzerát bude rezervován kupujícímu ${otherName} za ${listing ? fmtPrice(listing.priceCzk) : "—"}${reservedForOther ? ". Dosavadní rezervace jiného kupce bude zrušena" : ""}. Inzerát zůstane aktivní a v nabídce jako rezervovaný.`}
        confirmLabel={reserveBusy ? "Rezervuji…" : pendingForThisBuyer ? "Potvrdit rezervaci" : "Rezervovat"}
        confirmDisabled={reserveBusy}
        onConfirm={() => void confirmReserve()}
        onCancel={() => setReserveConfirm(false)}
      />
      <ConfirmDialog
        open={completeConfirm && canConfirmSale}
        title="Potvrdit prodej?"
        message={activeReservation
          ? `Prodej inzerátu „${listingTitle}“ kupujícímu ${otherName} za ${fmtPrice(activeReservation.priceCzk)} bude dokončen. Inzerát se označí jako prodaný a obchod se zapíše do historie.`
          : ""}
        confirmLabel={completeBusy
          ? "Dokončuji…"
          : `Potvrdit prodej za ${activeReservation ? fmtPrice(activeReservation.priceCzk) : ""}`}
        confirmDisabled={completeBusy}
        onConfirm={() => void confirmComplete()}
        onCancel={() => setCompleteConfirm(false)}
      />
      <ConfirmDialog
        open={cancelConfirm && canCancelReservation}
        title="Zrušit rezervaci?"
        message={activeReservation
          ? isSeller
            ? `Rezervace inzerátu „${listingTitle}“ pro ${otherName} za ${fmtPrice(activeReservation.priceCzk)} bude zrušena. Inzerát se uvolní dalším zájemcům.`
            : `Vaše rezervace inzerátu „${listingTitle}“ za ${fmtPrice(activeReservation.priceCzk)} bude zrušena. Inzerát se uvolní dalším zájemcům.`
          : ""}
        confirmLabel={cancelBusy ? "Ruším…" : "Zrušit rezervaci"}
        confirmDisabled={cancelBusy}
        danger
        onConfirm={() => void confirmCancelReservation()}
        onCancel={() => setCancelConfirm(false)}
      />
    </div>
  );
}
