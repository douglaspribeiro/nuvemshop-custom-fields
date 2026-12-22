import type { CashbackCheckoutProvider, CheckoutContext, CheckoutQuote } from "./provider";

const REQUEST_TIMEOUT_MS = 8_000;

export type Checkout = { context: CheckoutContext; buyer: string | null; coupon: string | null; locale: string; cartState?: string };
export type CheckoutView = "loading" | "ready" | "confirm" | "applying" | "applied" | "error";
export type QuoteAmounts = { currency: string; available: bigint; applicable: bigint };

export type CheckoutPresentation = {
  view: CheckoutView;
  locale: string;
  amounts?: QuoteAmounts;
  widgetColor?: string;
  onUse: () => void;
  onKeep: () => void;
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

function sameCheckout(first: Checkout, second: Checkout | undefined) {
  if (!second) return false;
  const a = first.context;
  const b = second.context;
  return a.platform === b.platform && a.appId === b.appId && a.storeId === b.storeId && a.cartId === b.cartId && a.sessionId === b.sessionId
    && a.currency === b.currency && first.buyer === second.buyer && (first.cartState ?? "") === (second.cartState ?? "");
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

async function withDeadline<T>(request: AbortController, action: (signal: AbortSignal) => Promise<T>): Promise<T> {
  const { signal } = request;
  const timer = setTimeout(() => request.abort(), REQUEST_TIMEOUT_MS);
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

  function render(checkout: Checkout, view: CheckoutView, quote?: Quote) {
    phase = view;
    activeQuote = quote;
    surface.render({ view, locale: checkout.locale, amounts: quote?.amounts, widgetColor: quote?.widgetColor,
      onUse: () => { if (quote) void useCashback(checkout, quote, view); },
      onKeep: () => {
        if (activeQuote === quote && phase === "confirm" && inCurrentCheckout(checkout, true)) {
          render(checkout, "ready", quote);
        }
      },
      onRetry: () => { if (phase === "error") void refresh(surface.current()); },
    });
  }

  function clear() {
    currentRequest?.abort();
    currentRequest = undefined;
    active = undefined;
    phase = undefined;
    activeQuote = undefined;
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

  async function refresh(checkout: Checkout | undefined, forceRefresh = false) {
    if (checkout && active && phase === "applying" && sameCheckout(active, checkout) && !forceRefresh) return;
    clear();
    if (!checkout || !supports(checkout)) return;
    active = checkout;
    const request = start();
    render(checkout, "loading");
    try {
      const quote = await withDeadline(request, signal => provider.quote(checkout.context, signal));
      if (!responseIsCurrent(request, checkout, true)) return;
      if (!quote) {
        clear();
        return;
      }
      render(checkout, "ready", verifyQuote(quote, checkout.context.currency));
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
      const result = await withDeadline(request, signal => provider.apply(
        checkout.context, quote.id, checkout.coupon, signal,
      ));
      // A confirmed application can itself change the active coupon.
      if (!responseIsCurrent(request, checkout, false)) return;
      if (result === "applied") render(checkout, "applied", quote);
      else await refresh(surface.current(), true);
    } catch {
      if (responseIsCurrent(request, checkout, false)) render(checkout, "error");
    }
  }

  surface.onChange((checkout, forceRefresh) => void refresh(checkout, forceRefresh));
  surface.onComplete(clear);
  void refresh(surface.current());
}
