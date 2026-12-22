import type { NubeSDK, NubeSDKState } from "@tiendanube/nube-sdk-types";
import { safeState } from "../shared/config";
import type { CashbackCheckoutProvider, CheckoutContext, CheckoutQuote } from "./provider";
import { CashbackCheckoutNotice, CashbackCheckoutView, type CheckoutView, type QuoteAmounts } from "./view";

const SLOT = "after_line_items_price";
const NOTICE_SLOT = "corner_bottom_right";
const REQUEST_TIMEOUT_MS = 8_000;

const LOCALES: Readonly<Record<string, string>> = {
  BRL: "pt-BR", ARS: "es-AR", MXN: "es-MX", COP: "es-CO", CLP: "es-CL",
};

type Checkout = { context: CheckoutContext; coupon: string | null; locale: string };
type Quote = { id: string; amounts: QuoteAmounts };

function checkoutFrom(state: NubeSDKState | null): Checkout | undefined {
  const page = state?.location?.page;
  if (page?.type !== "checkout" || (page.data.step !== "start" && page.data.step !== "payment")) return;
  const storeId = state?.store?.id;
  const cartId = state?.cart?.id;
  const sessionId = state?.session?.id;
  const currency = state?.store?.currency_details?.code ?? state?.store?.currency;
  if (!storeId || !Number.isSafeInteger(storeId) || storeId < 1 || !cartId || !sessionId
      || !currency || !Object.prototype.hasOwnProperty.call(LOCALES, currency)) return;
  const code = state?.cart?.coupon?.code;
  const coupon = typeof code === "string" ? code.trim() || null : null;
  if (coupon === null && state?.cart?.prices?.discount_coupon) return;
  return { context: { storeId, cartId, sessionId, currency }, coupon, locale: LOCALES[currency] };
}

function sameCheckout(first: Checkout, second: Checkout | undefined) {
  if (!second) return false;
  const a = first.context;
  const b = second.context;
  return a.storeId === b.storeId && a.cartId === b.cartId && a.sessionId === b.sessionId && a.currency === b.currency;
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
  return { id: quote.id, amounts: { currency, available, applicable } };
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

function mount(nube: NubeSDK, provider: CashbackCheckoutProvider) {
  let currentRequest: AbortController | undefined;
  let active: Checkout | undefined;
  let phase: CheckoutView | undefined;
  let activeQuote: Quote | undefined;

  function render(checkout: Checkout, view: CheckoutView, quote?: Quote) {
    phase = view;
    activeQuote = quote;
    nube.render(SLOT, (
      <CashbackCheckoutView
        view={view}
        locale={checkout.locale}
        amounts={quote?.amounts}
        onUse={() => { if (quote) void useCashback(checkout, quote, view); }}
        onKeep={() => {
          if (activeQuote === quote && phase === "confirm") render(checkout, "ready", quote);
        }}
        onRetry={() => { if (phase === "error") void refresh(safeState(nube)); }}
      />
    ));
    if (view === "applied" || view === "error") {
      nube.render(NOTICE_SLOT, <CashbackCheckoutNotice view={view} locale={checkout.locale} />);
    }
  }

  function clear() {
    currentRequest?.abort();
    currentRequest = undefined;
    active = undefined;
    phase = undefined;
    activeQuote = undefined;
    nube.clearSlot(SLOT);
    nube.clearSlot(NOTICE_SLOT);
  }

  function start() {
    currentRequest?.abort();
    currentRequest = new AbortController();
    return currentRequest;
  }

  async function refresh(state: NubeSDKState | null, buyerChanged = false) {
    const checkout = checkoutFrom(state);
    if (checkout && active && phase === "applying" && sameCheckout(active, checkout) && !buyerChanged) return;
    clear();
    if (!checkout) return;
    active = checkout;
    const request = start();
    render(checkout, "loading");
    try {
      const quote = await withDeadline(request, signal => provider.quote(checkout.context, signal));
      if (currentRequest !== request) return;
      if (!quote) {
        clear();
        return;
      }
      render(checkout, "ready", verifyQuote(quote, checkout.context.currency));
    } catch {
      if (currentRequest === request) render(checkout, "error");
    }
  }

  async function useCashback(checkout: Checkout, quote: Quote, from: CheckoutView) {
    if (activeQuote !== quote || phase !== from || (from !== "ready" && from !== "confirm")
        || quote.amounts.applicable === 0n) return;
    const state = safeState(nube);
    const latest = checkoutFrom(state);
    if (!latest || !sameCheckout(checkout, latest) || checkout.coupon !== latest.coupon) {
      await refresh(state);
      return;
    }
    if (from === "ready" && latest.coupon !== null) {
      render(checkout, "confirm", quote);
      return;
    }
    const request = start();
    render(checkout, "applying", quote);
    try {
      const result = await withDeadline(request, signal => provider.apply(
        checkout.context, quote.id, checkout.coupon, signal,
      ));
      if (currentRequest !== request) return;
      if (result === "applied") render(checkout, "applied", quote);
      else await refresh(safeState(nube), true);
    } catch {
      if (currentRequest === request) render(checkout, "error");
    }
  }

  nube.on("checkout:ready", state => void refresh(state));
  nube.on("cart:update", state => void refresh(state));
  nube.on("coupon:add:success", state => void refresh(state));
  nube.on("coupon:remove:success", state => void refresh(state));
  nube.on("customer:update", state => void refresh(state, true));
  nube.on("location:updated", state => void refresh(state));
  nube.on("checkout:success", clear);
  void refresh(safeState(nube));
}

export function createCashbackCheckoutApp({ enabled = false, provider }: {
  enabled?: boolean;
  provider?: CashbackCheckoutProvider;
} = {}) {
  return (nube: NubeSDK) => {
    if (enabled && provider) mount(nube, provider);
  };
}

export const App = createCashbackCheckoutApp();
