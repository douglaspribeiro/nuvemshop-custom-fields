import type {
  CashbackCheckoutProvider, CheckoutContext, CheckoutQuote, CouponGateway,
} from "./provider";

/**
 * Real provider for the cashback checkout widget (etapa 2b), aligned with the
 * backend CashbackCheckoutController contract:
 *
 *   POST {apiBase}/cashback/checkout/quote
 *     body: { storeId:number, email, customerId, cartId, sessionId, currency,
 *             eligibleBase:"100.00" }   (major units, decimal string)
 *     200:  { status:"available", quoteId, currency, availableMinor,
 *             applicableMinor, remainingMinor, widgetColor, expiresAt }
 *           { status:"unavailable" }    -> no balance/unauthorized (uniform)
 *     403 also maps to unavailable; 429/5xx/network surface the error state.
 *
 *   POST {apiBase}/cashback/checkout/apply
 *     body: { storeId, quoteId, requestId:UUID (idempotency), email, cartId,
 *             sessionId, currency, eligibleBase, existingCouponPresent,
 *             replaceConfirmed }
 *     200:  { status:"coupon_issued", reservationId, couponCode, discountMinor }
 *           The couponCode is single-use, short-lived and SECRET: it is only
 *           handed to the platform via coupon:add, never rendered or logged.
 *           { status:"pending" }  -> issuance uncertain; retry with the SAME
 *             requestId to learn the outcome (never a second reservation).
 *           { status:"changed"|"consumed"|"unavailable" } -> re-quote.
 *
 *   POST {apiBase}/cashback/checkout/confirm
 *     body: { storeId, reservationId, email, applied:true }
 *     Best-effort: settlement reconciles by paid order, so a confirm failure
 *     never undoes a discount the buyer already sees.
 *
 *   POST {apiBase}/cashback/checkout/remove
 *     body: { storeId, reservationId, email } -- release the reservation.
 *     Idempotent. Called after coupon:remove:success, after a failed
 *     coupon:add, and when the applied coupon is removed/swapped externally
 *     (coupon:removed). Best-effort: expiry/conciliation is the backstop.
 *
 * Identity: `email` comes from state.customer in the browser. It is NOT
 * proof of identity (the platform signs nothing for us); the backend matches
 * it to the balance owner, rate-limits, caps pilot amounts and answers
 * uniformly. See dev-team/reports/cashback-spike-resgate.md, section 2.
 * `replaceConfirmed` is true exactly when a coupon is present, because the
 * state machine only calls apply() after the buyer confirms the swap.
 */

export type CashbackApiConfig = {
  appId: string;
  apiBase: string;
  /** Per-request timeout; the state machine also enforces an overall deadline. */
  timeoutMs?: number;
};

const CURRENCIES = new Set(["BRL", "ARS", "MXN", "COP", "CLP"]);
const DEFAULT_TIMEOUT_MS = 5_000;
const RELEASE_TIMEOUT_MS = 3_000;
const PENDING_ATTEMPTS = 3;
const PENDING_DELAY_MS = 800;

export function normalizeApiBase(apiBase: string | undefined): string | null {
  if (!apiBase?.trim()) return null;
  try {
    const url = new URL(apiBase.trim());
    const local = url.hostname === "localhost" || url.hostname === "127.0.0.1";
    if (url.protocol !== "https:" && !(local && url.protocol === "http:")) return null;
    if (url.username || url.password || url.search || url.hash) return null;
    return url.href.replace(/\/+$/, "");
  } catch {
    return null;
  }
}

function validEmail(email: string | null | undefined): email is string {
  return typeof email === "string" && /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.trim());
}

type Json = Record<string, unknown>;

function asJson(value: unknown): Json | null {
  return value !== null && typeof value === "object" && !Array.isArray(value)
    ? value as Json : null;
}

function minorString(value: unknown): string | null {
  if (typeof value === "string" && /^(0|[1-9][0-9]{0,18})$/.test(value)) return value;
  if (typeof value === "number" && Number.isSafeInteger(value) && value >= 0) return String(value);
  return null;
}

/** Minor units -> major-unit decimal string the backend parses as BigDecimal. */
function eligibleBase(context: CheckoutContext): string | null {
  const minor = minorString(context.eligibleBaseMinor ?? context.cartSubtotalMinor);
  if (minor === null || minor === "0") return null;
  const digits = new Intl.NumberFormat("en", { style: "currency", currency: context.currency })
    .resolvedOptions().maximumFractionDigits ?? 0;
  if (digits === 0) return minor;
  const padded = minor.padStart(digits + 1, "0");
  return `${padded.slice(0, -digits)}.${padded.slice(-digits)}`;
}

function requestId(): string {
  const crypto = globalThis.crypto;
  if (crypto?.randomUUID) return crypto.randomUUID();
  const bytes = new Uint8Array(16);
  crypto?.getRandomValues?.(bytes);
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = [...bytes].map(byte => byte.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

const delay = (ms: number, signal: AbortSignal) => new Promise<void>((resolve, reject) => {
  if (signal.aborted) {
    reject(new Error("cashback_request_failed"));
    return;
  }
  const timer = setTimeout(resolve, ms);
  signal.addEventListener("abort", () => {
    clearTimeout(timer);
    reject(new Error("cashback_request_failed"));
  }, { once: true });
});

export function createCashbackApiProvider(
  config: CashbackApiConfig,
  gateway: CouponGateway,
  fetchFn: typeof fetch = (...args) => fetch(...args),
): CashbackCheckoutProvider {
  const apiBase = normalizeApiBase(config.apiBase);
  const appId = config.appId?.trim() ?? "";
  const timeoutMs = config.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  // Reservation applied in this session, for remove/notify. Never the code.
  let activeReservationId: string | null = null;

  function storeId(context: CheckoutContext): number | null {
    const id = Number(context.storeId);
    return Number.isSafeInteger(id) && id > 0 ? id : null;
  }

  function checkoutBody(context: CheckoutContext) {
    return {
      storeId: storeId(context),
      email: context.email?.trim().toLowerCase() ?? null,
      customerId: context.customerId ?? null,
      cartId: context.cartId,
      sessionId: context.sessionId,
      currency: context.currency,
      eligibleBase: eligibleBase(context),
    };
  }

  function reservationBody(context: CheckoutContext, reservationId: string | null) {
    return {
      storeId: storeId(context),
      reservationId,
      email: context.email?.trim().toLowerCase() ?? null,
    };
  }

  async function post(
    path: string,
    body: unknown,
    signal: AbortSignal | undefined,
    deadlineMs = timeoutMs,
  ): Promise<{ status: number; json: Json | null }> {
    if (!apiBase) throw new Error("cashback_unconfigured");
    const timeout = AbortSignal.timeout(deadlineMs);
    const combined = signal ? AbortSignal.any([signal, timeout]) : timeout;
    let response: Response;
    try {
      response = await fetchFn(`${apiBase}/cashback/checkout/${path}`, {
        method: "POST",
        credentials: "omit",
        cache: "no-store",
        headers: { "Content-Type": "application/json", Accept: "application/json" },
        body: JSON.stringify(body),
        signal: combined,
      });
    } catch {
      // Network error, timeout or abort: never surface details (or a code).
      throw new Error("cashback_request_failed");
    }
    if (response.status === 204) return { status: 204, json: null };
    let json: Json | null = null;
    try {
      json = asJson(await response.json());
    } catch {
      json = null;
    }
    return { status: response.status, json };
  }

  /** Best-effort release; expiry/conciliation covers a lost call. */
  async function release(context: CheckoutContext, reservationId: string | null) {
    try {
      await post("remove", reservationBody(context, reservationId), undefined, RELEASE_TIMEOUT_MS);
    } catch {
      // Silent by design: the native checkout must never break on our API.
    }
    if (activeReservationId === reservationId) activeReservationId = null;
  }

  return {
    supportsCheckout(context) {
      return apiBase !== null && appId !== "" && context.platform === "nuvemshop"
        && context.appId === appId && CURRENCIES.has(context.currency)
        && storeId(context) !== null && Boolean(context.cartId && context.sessionId)
        && validEmail(context.email) && eligibleBase(context) !== null;
    },

    async quote(context, signal): Promise<CheckoutQuote | null> {
      const { status, json } = await post("quote", checkoutBody(context), signal);
      // Uniform no-balance / unauthorized: render nothing, probe nothing.
      if (status === 204 || status === 401 || status === 403 || status === 404) return null;
      if (status !== 200 || !json) throw new Error("cashback_request_failed");
      if (json.status === "unavailable" || json.status === "none") return null;
      const availableMinor = minorString(json.availableMinor);
      const applicableMinor = minorString(json.applicableMinor);
      const id = typeof json.quoteId === "string" ? json.quoteId
        : typeof json.id === "string" ? json.id : "";
      if (!id || typeof json.currency !== "string" || availableMinor === null || applicableMinor === null) {
        throw new Error("cashback_request_failed");
      }
      if (availableMinor === "0") return null;
      return {
        id,
        currency: json.currency,
        availableMinor,
        applicableMinor,
        widgetColor: typeof json.widgetColor === "string" ? json.widgetColor : undefined,
        expiresAt: typeof json.expiresAt === "string" ? json.expiresAt : undefined,
      };
    },

    async apply(context, quoteId, expectedCoupon, signal) {
      const id = requestId();
      const body = {
        ...checkoutBody(context),
        quoteId,
        requestId: id,
        existingCouponPresent: expectedCoupon !== null,
        // The state machine only reaches apply() after swap confirmation.
        replaceConfirmed: expectedCoupon !== null,
      };
      let json: Json | null = null;
      for (let attempt = 0; attempt < PENDING_ATTEMPTS; attempt++) {
        if (attempt > 0) await delay(PENDING_DELAY_MS, signal);
        const result = await post("apply", body, signal);
        if (result.status === 409 || result.json?.status === "changed") return "changed";
        if (result.status !== 200 || !result.json) throw new Error("cashback_request_failed");
        json = result.json;
        if (json.status !== "pending") break;
        // Issuance uncertain: same requestId learns the outcome, idempotently.
      }
      if (!json || json.status === "changed" || json.status === "consumed"
          || json.status === "unavailable" || json.status === "none") return "changed";
      if (json.status === "applied") return "applied";
      if (json.status === "pending") throw new Error("cashback_request_failed");
      const reservationId = typeof json.reservationId === "string" ? json.reservationId : null;
      const couponCode = typeof json.couponCode === "string" ? json.couponCode : "";
      if (!reservationId || !couponCode) throw new Error("cashback_request_failed");

      const added = await gateway.addCoupon(couponCode, signal).catch(() => false);
      if (!added) {
        // Fail, timeout or abort: retire the reservation so the secret code
        // cannot be spent later, then surface the designed error state.
        await release(context, reservationId);
        throw new Error("cashback_request_failed");
      }
      activeReservationId = reservationId;
      try {
        await post("confirm", { ...reservationBody(context, reservationId), applied: true }, signal);
      } catch {
        // Discount is already in the cart; settlement reconciles by order.
      }
      return "applied";
    },

    async remove(context, signal) {
      // Cart first: releasing the hold while the coupon still discounts the
      // cart would let the buyer pay with unheld cashback.
      const removed = await gateway.removeCoupon(signal).catch(() => false);
      if (!removed) throw new Error("cashback_request_failed");
      await release(context, activeReservationId);
    },

    notifyCouponRemoved(context) {
      void release(context, activeReservationId);
    },
  };
}
