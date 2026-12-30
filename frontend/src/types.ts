/**
 * Typy odpovídající JSON, který vrací Spring Boot API (`/home/sacram/poslitodal/backend`).
 * Zdroj pravdy je server — když se tvar odpovědi změní, sem se propíše změna
 * a `tsc` v `npm run build` ji najde.
 */

export type SellerType = "private" | "trader";
export type TransactionStatus = "completed" | "withdrawn";
export type ReservationStatus = "pending" | "confirmed" | "cancelled" | "expired" | "completed";
export type DisputeStatus = "open" | "upheld" | "rejected";
export type VerificationStatus = "pending" | "verified" | "rejected";

/** Stránkovaný výpis — všude stejný tvar `{data, nextCursor}`. */
export interface Page<T> {
  data: T[];
  nextCursor: string | null;
}

export interface Tokens {
  token: string;
  refreshToken: string;
}

export interface AuthResponse extends Tokens {
  id: number;
}

export interface ListingImage {
  id: number;
  mime: string;
  /** Pořadí v galerii inzerátu. */
  sortOrder?: number;
  /** Dostupnost odvozených velikostí; backend při čtení fallbackuje thumb → medium → full. */
  hasThumb?: boolean;
  hasMedium?: boolean;
  /** Rozměry plné fotky (jen u fotek nahraných po migraci V17). */
  width?: number | null;
  height?: number | null;
}

export interface Listing {
  id: number;
  sellerId: number;
  sellerName?: string | null;
  title: string;
  description: string;
  priceCzk: number;
  category: string;
  condition: string;
  city: string;
  lat?: number | null;
  lon?: number | null;
  sellerType: SellerType;
  status: string;
  createdAt: string;
  images?: ListingImage[];
  /** Pouze u GET /favorites/mine. */
  savedPriceCzk?: number;
  priceDrop?: number;
  /** Pahýl: inzerát byl smazán nebo odstraněn moderací. */
  removed?: boolean;
  /** Aktivní rezervace (inzerát zůstává active a v nabídce, jen je rezervovaný). */
  reserved?: boolean;
  reservedForMe?: boolean;
  reservedBuyerId?: number | null;
  reservedBuyerName?: string | null;
}

export interface ListingPayload {
  title: string;
  description: string;
  priceCzk: number;
  category: string;
  condition: string;
  city: string;
  lat?: number | null;
  lon?: number | null;
}

export interface RightsInfo {
  withdrawalApplies: boolean;
  sellerType: SellerType;
  explanationCs: string;
}

/** Právo odstoupení spotřebitele u konkrétní rezervace. */
export interface WithdrawalRights {
  applies: boolean;
  days: number;
  completedAt: string | null;
  deadline: string | null;
  eligible: boolean;
  explanationCs: string;
}

export interface Reservation {
  id: number;
  listingId: number;
  listingTitle?: string | null;
  buyerId: number;
  sellerId: number;
  priceCzk: number;
  status: ReservationStatus;
  sellerType: SellerType;
  createdAt: string;
  confirmed: boolean;
  confirmedAt: string | null;
  expiresAt: string | null;
  closedAt?: string | null;
  role: "buyer" | "seller" | null;
}

/** Souhrn aktivní rezervace v detailu konverzace. */
export interface ReservationSummary {
  id: number;
  listingId: number;
  /** Chybí u cizí aktivní rezervace v detailu konverzace (ochrana soukromí kupujícího). */
  buyerId?: number;
  sellerId: number;
  priceCzk: number;
  status: ReservationStatus;
  createdAt?: string;
  confirmed?: boolean;
  confirmedAt?: string | null;
  expiresAt?: string | null;
}

export interface TransactionSummary {
  id: number;
  listingId: number;
  buyerId?: number;
  sellerId: number;
  priceCzk: number;
  status: TransactionStatus;
  completedAt: string | null;
  withdrawnAt: string | null;
  confirmed?: boolean;
  confirmedAt?: string | null;
}

export interface SaleTransaction {
  id: number;
  listingId: number;
  listingTitle?: string | null;
  buyerId: number;
  sellerId: number;
  priceCzk: number;
  status: TransactionStatus;
  sellerType: SellerType;
  completedAt: string | null;
  withdrawnAt: string | null;
  role: "buyer" | "seller" | null;
  /** Libovolná recenze k obchodu (zpětně kompatibilní). */
  hasReview: boolean;
  /** Recenze od přihlášeného uživatele (kupující i prodejce). */
  hasMyReview?: boolean;
}

/** Přehled obchodů (GET /transactions/overview). */
export interface DealOverview {
  asSeller: SellerOverviewSide;
  asBuyer: BuyerOverviewSide;
}

interface BaseOverviewSide {
  reserved: number;
  completed: number;
  withdrawn: number;
}

export interface SellerOverviewSide extends BaseOverviewSide {
  revenueCzk: number;
  ratingAverage: number;
  ratingCount: number;
}

export interface BuyerOverviewSide extends BaseOverviewSide {
  ratingAverage: number;
  ratingCount: number;
}

export interface Review {
  id: number;
  transactionId: number;
  reviewerId: number;
  revieweeId: number;
  revieweeRole?: "seller" | "buyer";
  listingId: number;
  rating: number;
  text: string;
  verifiedPurchase: boolean;
  moderationStatus: string;
  responseText: string | null;
  disputeStatus: DisputeStatus | null;
  createdAt: string;
}

export interface Rating {
  /** Zpětně kompatibilní hodnota = hodnocení jako prodejce. */
  average: number;
  count: number;
  sellerAverage?: number;
  sellerCount?: number;
  buyerAverage?: number;
  buyerCount?: number;
}

/** Odznaky prodejce — část statická, část odvozená z historie (GET /users/:id/badges). */
export interface Badges {
  trader: boolean;
  privateSeller: boolean;
  hasDac7Profile: boolean;
  verifiedTrader: boolean;
  trustedSeller: boolean;
  highlyRated: boolean;
  experienced: boolean;
  cleanRecord: boolean;
  ratingAverage: number;
  ratingCount: number;
  completedSales: number;
}

export interface Dispute {
  id: number;
  reviewId: number;
  disputerId: number;
  reason: string;
  status: DisputeStatus;
  resolutionNote: string | null;
  createdAt: string;
  resolvedAt: string | null;
}

export interface Dac7Status {
  salesCount: number;
  totalAmountCzk: number;
  isReportable: boolean;
}

export interface VerificationState {
  status: VerificationStatus;
  hasDocument: boolean;
  verifiedAt: string | null;
  note: string | null;
}

/** Vlastní daňový profil pro předvyplnění formuláře v účtu (GET /users/me/seller-info). */
export interface SellerInfo {
  sellerType: SellerType;
  hasProfile: boolean;
  fullName: string | null;
  dateOfBirth: string | null;
  street: string | null;
  city: string | null;
  postalCode: string | null;
  country: string | null;
  taxId: string | null;
  ico: string | null;
  iban: string | null;
  selfCertification: boolean;
  hasIdDocument: boolean;
}

export interface PendingVerification {
  userId: number;
  displayName?: string;
  status: VerificationStatus;
  hasIco: boolean;
  selfCert: boolean;
  submittedAt: string | null;
  verified: boolean;
}

export interface UserProfile {
  id: number;
  displayName: string;
  sellerType: SellerType;
  createdAt: string;
}

/** Přihlášený uživatel v klientovi (uložený v localStorage). */
export interface Session {
  id: number;
  displayName?: string;
  /** Příznak, že token nese některou administrační roli — jen pro zobrazení administrace. */
  isAdmin?: boolean;
  /** Role z podepsaného access tokenu (claim `roles`) — SUPPORT | COMPLIANCE | FINANCE | ADMIN. */
  roles?: string[];
}

export interface Notification {
  id: number;
  type: "price_drop";
  listingId: number;
  title: string;
  oldPriceCzk: number | null;
  newPriceCzk: number | null;
  read: boolean;
  createdAt: string;
}

export interface Conversation {
  id: number;
  listingId: number;
  buyerId: number;
  sellerId: number;
  createdAt: string;
}

export type MessageKind = "user" | "offer" | "system";
export type OfferStatus = "pending" | "accepted" | "rejected";

export interface ChatMessage {
  id: number;
  conversationId: number;
  senderId: number;
  bodyText: string;
  sentAt: string;
  kind?: MessageKind;
  offerPriceCzk?: number | null;
  offerStatus?: OfferStatus | null;
  offerAcceptedAt?: string | null;
}

/** Souhrn konverzace pro polling (GET /chat/conversations/summary). */
export interface ConversationSummary {
  conversationId: number;
  listingId: number;
  listingTitle: string | null;
  buyerId?: number;
  sellerId?: number;
  otherUserId: number;
  otherDisplayName: string | null;
  lastMessage: ChatMessage | null;
}

/** Serverem vypočtené akce nad rezervací v konverzaci pro přihlášeného uživatele. */
export interface ReservationActions {
  canConfirmReservation: boolean;
  canConfirmSale: boolean;
  canCancelReservation: boolean;
}

export interface ChatListing {
  id: number;
  title: string;
  priceCzk: number;
  status: string;
  city: string;
  sellerId: number;
  sellerType: SellerType;
  reservedBuyerName?: string | null;
}

export interface ConversationDetail {
  id: number;
  listingId: number;
  buyerId: number;
  sellerId: number;
  createdAt: string;
  role: "buyer" | "seller";
  otherUser?: { id: number; displayName: string; sellerType: SellerType };
  listing?: ChatListing;
  activeReservation?: ReservationSummary | null;
  reservationActions?: ReservationActions;
  transaction?: TransactionSummary | null;
  acceptedMessageId?: number;
}

export interface ModerationReport {
  id: number;
  targetType: "listing" | "review" | "chat";
  targetId: number;
  reporterId: number;
  reason: string;
  trustedFlagger: boolean;
  status: string;
  createdAt: string;
}

export interface ModerationChatTarget {
  id: number;
  listingId: number;
  listingTitle: string | null;
  buyerId: number;
  buyerName: string | null;
  sellerId: number;
  sellerName: string | null;
  createdAt: string;
  hiddenAt: string | null;
  messages: Array<ChatMessage & { senderName?: string | null }>;
}

export interface ModerationListingTarget {
  id: number;
  title: string;
  description: string;
  priceCzk: number;
  category: string;
  condition: string;
  city: string;
  status: string;
  sellerId: number;
  sellerName: string | null;
  createdAt: string;
}

export interface ModerationReviewTarget {
  id: number;
  transactionId: number;
  listingId: number;
  listingTitle: string | null;
  reviewerId: number;
  reviewerName: string | null;
  revieweeId: number;
  revieweeName: string | null;
  revieweeRole: "seller" | "buyer";
  rating: number;
  text: string;
  moderationStatus: string;
  responseText: string | null;
  createdAt: string;
}

export interface ModerationReportDetail {
  report: ModerationReport;
  reporterName?: string | null;
  target: ModerationListingTarget | ModerationReviewTarget | ModerationChatTarget | null;
}

/** Odpověď POST /moderation/reports (totéž co vládl v seznamu fronty). */
export type Report = ModerationReport;

export interface AuditEntry {
  id: number;
  actorId: number | null;
  action: string;
  targetType: string | null;
  targetId: number | null;
  createdAt: string;
}

export interface AdminUser {
  id: number;
  email: string | null;
  displayName: string;
  sellerType: SellerType;
  isAdmin: boolean;
  roles?: string[];
  blocked: boolean;
  blockReason: string | null;
  deleted: boolean;
  processingRestricted?: boolean;
  createdAt: string;
}

export interface Dac7Summary {
  year: number;
  sellerCount: number;
  reportableSellerCount: number;
  totalSales: number;
  totalAmountCzk: number;
  countThreshold: number;
  amountThresholdCzk: number;
  sellers: unknown[];
}

/**
 * Souhlas evidovaný backendem. POST /consents vrací {id, purpose, granted}
 * (bez createdAt), GDPR export naopak {purpose, granted, createdAt} (bez id)
 * — obě pole jsou proto volitelná.
 */
export interface Consent {
  id?: number;
  purpose: string;
  granted: boolean;
  createdAt?: string;
}

/** Aktuální stav souhlasů pro každý účel (historie zůstává jen na backendu a v GDPR exportu). */
export interface ConsentState {
  current: Record<string, boolean>;
}

export interface GeoPlace {
  zip: string;
  city: string | null;
  lat: number;
  lon: number;
}

/** Chyba API — `code` je strojový kód, `messageCs` česká hláška pro uživatele. */
export interface ApiErrorBody {
  code: string;
  messageCs: string;
}