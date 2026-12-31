import type { NubeSDK, NubeSDKState } from "@tiendanube/nube-sdk-types";
import { safeState } from "../shared/config";
import { createCashbackApiProvider, normalizeApiBase } from "./api";
import { mountCashbackCheckout, type Checkout, type CheckoutSurface } from "./checkout";
import type { CashbackCheckoutProvider, CouponGateway } from "./provider";
import { LOCALES, localeFor } from "./presentation";
import { CashbackCheckoutNotice, CashbackCheckoutView } from "./view";

const SLOT = "after_line_items_price";
const NOTICE_SLOT = "corner_bottom_right";

/** SDK prices are major units (e.g. 10.5); the API contract speaks minor units. */
function minorUnits(value: number | null | undefined, currency: string): string | null {
  if (typeof value !== "number" || !Number.isFinite(value) || value < 0) return null;
  const digits = new Intl.NumberFormat("en", { style: "currency", currency })
    .resolvedOptions().maximumFractionDigits ?? 0;
  return String(Math.round(value * 10 ** digits));
}

function checkoutFrom(state: NubeSDKState | null, appId: string): Checkout | undefined {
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
  // Identity for the backend: the checkout e-mail. It is correlation data
  // from the browser, not proof — the backend matches it to the balance
  // owner on every call. No e-mail yet (guest start) = provider stays silent.
  const rawEmail = state?.customer?.contact?.email ?? state?.customer?.email;
  const email = typeof rawEmail === "string" ? rawEmail.trim().toLowerCase() || null : null;
  const customerId = state?.customer?.id != null ? String(state.customer.id) : null;
  const locale = localeFor(state?.store?.language, currency);
  const couponDiscountMinor = coupon
    ? minorUnits(state?.cart?.prices?.discount_coupon, currency) : null;
  // Eligible base: merchandise subtotal minus non-coupon discounts (the
  // coupon itself is what cashback may replace, so it never reduces the base).
  const prices = state?.cart?.prices;
  const eligibleMajor = prices && typeof prices.subtotal === "number"
    ? prices.subtotal - (prices.discount_promotion ?? 0) - (prices.discount_gateway ?? 0)
    : null;
  const eligibleBaseMinor = eligibleMajor !== null && eligibleMajor > 0
    ? minorUnits(eligibleMajor, currency) : null;
  return {
    context: {
      platform: "nuvemshop", appId, storeId: String(storeId), cartId, sessionId, currency,
      email, customerId, locale,
      currentCouponCode: coupon,
      currentCouponDiscountMinor: couponDiscountMinor,
      cartSubtotalMinor: minorUnits(state?.cart?.prices?.subtotal, currency),
      eligibleBaseMinor,
    },
    buyer: customerId ?? email,
    coupon,
    couponDiscountMinor,
    locale,
    cartState: cartSnapshot(state),
  };
}

// Coupon discounts can change as a result of application. Other merchandise discounts affect eligibility.
function cartSnapshot(state: NubeSDKState | null): string {
  const cart = state?.cart;
  return JSON.stringify([
    cart?.prices?.subtotal ?? null,
    cart?.prices?.discount_promotion ?? null,
    cart?.prices?.discount_gateway ?? null,
    Array.isArray(cart?.items) ? cart.items.map(item =>
      [item.id, item.product_id, item.variant_id, item.quantity, item.price]) : null,
  ]);
}

/**
 * Platform coupon gateway. The secret cashback code goes straight into
 * coupon:add and is never rendered or logged; confirmation is the
 * coupon:add:success / coupon:add:fail event pair (same for remove).
 */
function couponGateway(nube: NubeSDK): CouponGateway {
  let pendingAdd: ((ok: boolean) => void) | undefined;
  let pendingRemove: ((ok: boolean) => void) | undefined;
  nube.on("coupon:add:success", () => { pendingAdd?.(true); pendingAdd = undefined; });
  nube.on("coupon:add:fail", () => { pendingAdd?.(false); pendingAdd = undefined; });
  nube.on("coupon:remove:success", () => { pendingRemove?.(true); pendingRemove = undefined; });
  nube.on("coupon:remove:fail", () => { pendingRemove?.(false); pendingRemove = undefined; });

  function wait(
    register: (resolve: (ok: boolean) => void) => void,
    send: () => void,
    signal: AbortSignal,
  ): Promise<boolean> {
    if (signal.aborted) return Promise.resolve(false);
    return new Promise<boolean>(resolve => {
      let settled = false;
      const done = (ok: boolean) => {
        if (settled) return;
        settled = true;
        signal.removeEventListener("abort", onAbort);
        resolve(ok);
      };
      const onAbort = () => done(false);
      signal.addEventListener("abort", onAbort, { once: true });
      register(done);
      try {
        send();
      } catch {
        done(false);
      }
    });
  }

  return {
    addCoupon: (code, signal) => wait(
      resolve => { pendingAdd = resolve; },
      () => nube.send("coupon:add", () => ({ cart: { coupon: { code } } })),
      signal,
    ),
    removeCoupon: signal => wait(
      resolve => { pendingRemove = resolve; },
      () => nube.send("coupon:remove"),
      signal,
    ),
  };
}

function nubeSurface(nube: NubeSDK, appId: string): CheckoutSurface {
  const normalize = (state: NubeSDKState | null) => checkoutFrom(state, appId);
  return {
    current: () => normalize(safeState(nube)),
    onChange(listener) {
      nube.on("checkout:ready", state => listener(normalize(state)));
      nube.on("cart:update", state => listener(normalize(state)));
      nube.on("coupon:add:success", state => listener(normalize(state)));
      nube.on("coupon:remove:success", state => listener(normalize(state)));
      // coupon:removed (buyer removed it, or it stopped being valid) is in
      // the platform docs but not yet in the installed SDK types.
      try {
        (nube.on as (event: string, fn: (state: NubeSDKState) => void) => void)(
          "coupon:removed", state => listener(normalize(state), true),
        );
      } catch {
        // Older runtime without the event: cart:update still reconciles.
      }
      nube.on("customer:update", state => listener(normalize(state), true));
      nube.on("location:updated", state => listener(normalize(state)));
    },
    onComplete(listener) { nube.on("checkout:success", listener); },
    render(presentation) {
      nube.render(SLOT, <CashbackCheckoutView {...presentation} />);
      if (presentation.view === "applied" || presentation.view === "error") {
        nube.render(NOTICE_SLOT, <CashbackCheckoutNotice view={presentation.view} locale={presentation.locale} />);
      }
    },
    clear() {
      nube.clearSlot(SLOT);
      nube.clearSlot(NOTICE_SLOT);
    },
  };
}

export function createCashbackCheckoutApp({ enabled = false, appId, apiBase, provider }: {
  enabled?: boolean;
  appId?: string;
  apiBase?: string;
  provider?: CashbackCheckoutProvider;
} = {}) {
  return (nube: NubeSDK) => {
    // Fail-closed: flag + appId + (provider or valid HTTPS apiBase), or the
    // native checkout is left completely alone.
    if (!enabled || !appId?.trim()) return;
    const effective = provider
      ?? (normalizeApiBase(apiBase)
        ? createCashbackApiProvider({ appId: appId.trim(), apiBase: apiBase! }, couponGateway(nube))
        : undefined);
    if (effective) mountCashbackCheckout(nubeSurface(nube, appId.trim()), effective);
  };
}

/**
 * Build-time config (tsup `define`, see tsup.config.js). Defaults are
 * disabled/empty: enabling requires a rebuild with
 * CASHBACK_CHECKOUT_ENABLED=true, CASHBACK_APP_ID and CASHBACK_API_BASE.
 */
export const App = createCashbackCheckoutApp({
  enabled: __CASHBACK_CHECKOUT_ENABLED__,
  appId: __CASHBACK_APP_ID__,
  apiBase: __CASHBACK_API_BASE__,
});
