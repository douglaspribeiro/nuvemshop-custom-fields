import type { CashbackCheckoutProvider, CheckoutContext, CheckoutQuote } from "./provider";

const QUOTE_TIMEOUT_MS = 8_000;
// Apply/remove chain reserve -> coupon:add/remove event -> confirm/release.
const APPLY_TIMEOUT_MS = 15_000;

export type Checkout = {
  context: CheckoutContext;
  buyer: string | null;
  coupon: string | null;
  /** Discount of the current coupon, minor units, when the platform exposes it. */
  couponDiscountMinor?: string | null;
  locale: string;
  cartState?: string;
};
export type CheckoutView = "loading" | "ready" | "confirm" | "applying" | "applied" | "removing" | "error";
export type QuoteAmounts = { currency: string; available: bigint; applicable: bigint };

export type CheckoutPresentation = {
  view: CheckoutView;
  locale: string;
  amounts?: QuoteAmounts;
  widgetColor?: string;
  /** Current coupon discount for the swap comparison; never a coupon code. */
  currentCouponDiscount?: bigint;
  onUse: () => void;
  onKeep: () => void;
  onRemove: () => void;
  onRetry: () => void;
};

export interface CheckoutSurface {
  current(): Checkout | undefined;
  onChange(listener: (checkout: Checkout | undefined, forceRefresh?: boolean) => void): void;
  onComplete(listener: () => void): void;
  render(presentation: CheckoutPresentation): void;
  clear(): void;
}

type Quote = { id: string; amounts: QuoteAmounts; widgetColor?: string };
/** Cashback applied in this session. `coupon` is the platform-observed code
 * (opaque, only compared, never rendered/logged); null = not observed yet. */
type Applied = { quote: Quote; coupon: string | null; checkout: Checkout };

function sameCheckout(first: Checkout, second: Checkout | undefined) {
  if (!second) return false;
  const a = first.context;
  const b = second.context;
  return a.platform === b.platform && a.appId === b.appId && a.storeId === b.storeId && a.cartId === b.cartId && a.sessionId === b.sessionId
    && a.currency === b.currency && (a.email ?? null) === (b.email ?? null)
    && first.buyer === second.buyer && (first.cartState ?? "") === (second.cartState ?? "");
}

function verifyQuote(quote: CheckoutQuote, currency: string): Quote {
  const minor = /^(0|[1-9][0-9]{0,18})$/;
  if (typeof quote.id !== "string" || !quote.id || quote.currency !== currency
      || typeof quote.availableMinor !== "string" || typeof quote.applicableMinor !== "string"
      || !minor.test(quote.availableMinor) || !minor.test(quote.applicableMinor)) {
    throw new Error("Cotação inválida");
  }
  const available = BigInt(quote.availableMinor);
  const applicable = BigInt(quote.applicableMinor);
  if (applicable > available) throw new Error("Valor aplicável excede o saldo");
  return { id: quote.id, amounts: { currency, available, applicable }, widgetColor: quote.widgetColor };
}

async function withDeadline<T>(
  request: AbortController,
  timeoutMs: number,
  action: (signal: AbortSignal) => Promise<T>,
): Promise<T> {
  const { signal } = request;
  const timer = setTimeout(() => request.abort(), timeoutMs);
  let onAbort: () => void = () => {};
  try {
    const aborted = new Promise<never>((_, reject) => {
      onAbort = () => reject(new Error("Consulta interrompida"));
      signal.addEventListener("abort", onAbort, { once: true });
    });
    return await Promise.race([aborted, action(signal)]);
  } finally {
    clearTimeout(timer);
    signal.removeEventListener("abort", onAbort);
  }
}

export function mountCashbackCheckout(surface: CheckoutSurface, provider: CashbackCheckoutProvider) {
  let currentRequest: AbortController | undefined;
  let active: Checkout | undefined;
  let phase: CheckoutView | undefined;
  let activeQuote: Quote | undefined;
  let applied: Applied | undefined;
  let renderedLocale: string | undefined;

  function render(checkout: Checkout, view: CheckoutView, quote?: Quote) {
    phase = view;
    activeQuote = quote;
    renderedLocale = checkout.locale;
    const discount = checkout.couponDiscountMinor;
    surface.render({
      view, locale: checkout.locale, amounts: quote?.amounts, widgetColor: quote?.widgetColor,
      currentCouponDiscount: discount && /^(0|[1-9][0-9]{0,18})$/.test(discount) ? BigInt(discount) : undefined,
      onUse: () => { if (quote) void useCashback(checkout, quote, view); },
      onKeep: () => {
        if (activeQuote === quote && phase === "confirm" && inCurrentCheckout(checkout, true)) {
          render(checkout, "ready", quote);
        }
      },
      onRemove: () => { void removeCashback(checkout); },
      onRetry: () => {
        if (phase !== "error") return;
        // Removal failed but our coupon is still in the cart: back to applied.
        const latest = surface.current();
        if (applied && latest && sameCheckout(applied.checkout, latest)
            && (applied.coupon === null || applied.coupon === latest.coupon)) {
          active = latest;
          render(latest, "applied", applied.quote);
          return;
        }
        void refresh(latest, true);
      },
    });
  }

  function clear() {
    currentRequest?.abort();
    currentRequest = undefined;
    active = undefined;
    phase = undefined;
    activeQuote = undefined;
    renderedLocale = undefined;
    surface.clear();
  }

  function start() {
    currentRequest?.abort();
    currentRequest = new AbortController();
    return currentRequest;
  }

  function inCurrentCheckout(checkout: Checkout, checkCoupon: boolean) {
    const latest = surface.current();
    if (latest && sameCheckout(checkout, latest) && (!checkCoupon || checkout.coupon === latest.coupon)
        && supports(latest)) return true;
    void refresh(latest, true);
    return false;
  }

  function responseIsCurrent(request: AbortController, checkout: Checkout, checkCoupon: boolean) {
    return currentRequest === request && inCurrentCheckout(checkout, checkCoupon);
  }

  function supports(checkout: Checkout) {
    try {
      return provider.supportsCheckout(checkout.context);
    } catch {
      return false;
    }
  }

  function notifyRemoved(context: CheckoutContext) {
    try {
      provider.notifyCouponRemoved?.(context);
    } catch {
      // Fire-and-forget: never break the native checkout.
    }
  }

  /**
   * Applied cashback vs a checkout change. Returns true when the applied
   * state absorbs the change (same coupon still in the cart).
   */
  function reconcileApplied(checkout: Checkout | undefined): boolean {
    if (!applied || !checkout) return false;
    if (sameCheckout(applied.checkout, checkout)) {
      if (applied.coupon === null && checkout.coupon !== null) {
        applied = { ...applied, coupon: checkout.coupon, checkout };
      }
      if (applied.coupon === checkout.coupon) {
        // Still applied (cart tweaks keep the absolute discount; settlement
        // reconciles). Re-render only on phase/locale change, no toast spam.
        active = checkout;
        if (phase !== "applied" || renderedLocale !== checkout.locale) {
          render(checkout, "applied", applied.quote);
        } else {
          phase = "applied";
          activeQuote = applied.quote;
        }
        return true;
      }
      // Removed or swapped by the buyer (coupon:removed / another coupon):
      // release the reservation and fall through to a fresh quote.
      notifyRemoved(checkout.context);
      applied = undefined;
      return false;
    }
    const a = applied.checkout.context;
    const b = checkout.context;
    const sameCartSession = a.platform === b.platform && a.appId === b.appId
      && a.storeId === b.storeId && a.cartId === b.cartId && a.sessionId === b.sessionId;
    if (sameCartSession) {
      // Identity changed on the same cart: the previous buyer's cashback
      // must not stay spendable. Take the coupon out and release, silently.
      const context = applied.checkout.context;
      applied = undefined;
      void provider.remove(context, AbortSignal.timeout(APPLY_TIMEOUT_MS)).catch(() => undefined);
    }
    // Other scope changes (new session/cart, leaving checkout): keep the
    // reservation for expiry/conciliation; a paid order settles by coupon.
    return false;
  }

  async function refresh(checkout: Checkout | undefined, forceRefresh = false) {
    if (checkout && active && (phase === "applying" || phase === "removing")
        && sameCheckout(active, checkout) && !forceRefresh) return;
    // Even on forceRefresh (customer:update): applied cashback either stands,
    // is released (coupon gone/swapped) or is pulled (identity changed).
    if (phase !== "removing" && reconcileApplied(checkout)) return;
    clear();
    if (!checkout || !supports(checkout)) return;
    active = checkout;
    const request = start();
    render(checkout, "loading");
    try {
      const quote = await withDeadline(request, QUOTE_TIMEOUT_MS,
        signal => provider.quote(checkout.context, signal));
      if (!responseIsCurrent(request, checkout, true)) return;
      if (!quote) {
        clear();
        return;
      }
      const verified = verifyQuote(quote, checkout.context.currency);
      if (verified.amounts.available === 0n) {
        // No balance: render nothing at all.
        clear();
        return;
      }
      render(checkout, "ready", verified);
    } catch {
      if (responseIsCurrent(request, checkout, true)) render(checkout, "error");
    }
  }

  async function useCashback(checkout: Checkout, quote: Quote, from: CheckoutView) {
    if (activeQuote !== quote || phase !== from || (from !== "ready" && from !== "confirm")
        || quote.amounts.applicable === 0n) return;
    if (!inCurrentCheckout(checkout, true)) return;
    if (from === "ready" && checkout.coupon !== null) {
      render(checkout, "confirm", quote);
      return;
    }
    const request = start();
    render(checkout, "applying", quote);
    try {
      const result = await withDeadline(request, APPLY_TIMEOUT_MS, signal => provider.apply(
        checkout.context, quote.id, checkout.coupon, signal,
      ));
      // A confirmed application can itself change the active coupon.
      if (!responseIsCurrent(request, checkout, false)) return;
      if (result === "applied") {
        const observed = surface.current()?.coupon ?? null;
        applied = {
          quote,
          // If the platform state has not caught up yet, adopt the next
          // coupon that appears instead of mistaking it for a swap.
          coupon: observed !== checkout.coupon ? observed : null,
          checkout,
        };
        render(checkout, "applied", quote);
      } else await refresh(surface.current(), true);
    } catch {
      if (responseIsCurrent(request, checkout, false)) render(checkout, "error", quote);
    }
  }

  async function removeCashback(checkout: Checkout) {
    if (!applied || phase !== "applied") return;
    if (!inCurrentCheckout(checkout, false)) return;
    const { quote } = applied;
    const request = start();
    render(checkout, "removing", quote);
    try {
      await withDeadline(request, APPLY_TIMEOUT_MS,
        signal => provider.remove(checkout.context, signal));
      if (currentRequest !== request) return;
      applied = undefined;
      // Back to a fresh quote: balance is spendable again, buyer may re-apply.
      await refresh(surface.current(), true);
    } catch {
      if (currentRequest === request) render(checkout, "error", quote);
    }
  }

  surface.onChange((checkout, forceRefresh) => void refresh(checkout, forceRefresh));
  surface.onComplete(() => {
    // Order placed: settlement reconciles by coupon; never release here.
    applied = undefined;
    clear();
  });
  void refresh(surface.current());
}
