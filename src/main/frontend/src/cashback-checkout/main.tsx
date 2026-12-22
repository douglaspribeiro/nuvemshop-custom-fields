import type { NubeSDK, NubeSDKState } from "@tiendanube/nube-sdk-types";
import { safeState } from "../shared/config";
import { mountCashbackCheckout, type Checkout, type CheckoutSurface } from "./checkout";
import type { CashbackCheckoutProvider } from "./provider";
import { CashbackCheckoutNotice, CashbackCheckoutView } from "./view";

const SLOT = "after_line_items_price";
const NOTICE_SLOT = "corner_bottom_right";
const LOCALES: Readonly<Record<string, string>> = {
  BRL: "pt-BR", ARS: "es-AR", MXN: "es-MX", COP: "es-CO", CLP: "es-CL",
};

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
  // The SDK buyer ID only invalidates stale UI. The provider never receives it.
  return { context: { platform: "nuvemshop", appId, storeId: String(storeId), cartId, sessionId, currency }, buyer: state?.customer?.id != null ? String(state.customer.id) : null,
    coupon, locale: LOCALES[currency] };
}

function cartSnapshot(state: NubeSDKState | null): string {
  const cart = state?.cart;
  const prices = cart?.prices;
  return JSON.stringify([
    state?.store?.id ?? null,
    state?.store?.currency_details?.code ?? state?.store?.currency ?? null,
    state?.session?.id ?? null,
    state?.customer?.id ?? null,
    cart?.id ?? null,
    cart?.coupon ? [cart.coupon.code ?? null, cart.coupon.type ?? null, cart.coupon.value ?? null] : null,
    cart?.is_subscription ?? null,
    prices ? [prices.subtotal, prices.discount_coupon, prices.discount_promotion, prices.discount_gateway,
      prices.shipping, prices.total, prices.subtotal_without_taxes] : null,
    Array.isArray(cart?.items) ? cart.items.map(item =>
      [item.id, item.product_id, item.variant_id, item.quantity, item.price]) : null,
  ]);
}

function nubeSurface(nube: NubeSDK, appId: string): CheckoutSurface {
  const normalize = (state: NubeSDKState | null) => checkoutFrom(state, appId);
  let lastCart = cartSnapshot(safeState(nube));
  const changed = (state: NubeSDKState, listener: (checkout: Checkout | undefined, forceRefresh?: boolean) => void, force = false) => {
    lastCart = cartSnapshot(state);
    listener(normalize(state), force);
  };
  return {
    current: () => normalize(safeState(nube)),
    onChange(listener) {
      nube.on("checkout:ready", state => changed(state, listener));
      nube.on("cart:update", state => {
        const snapshot = cartSnapshot(state);
        const forceRefresh = snapshot !== lastCart;
        lastCart = snapshot;
        listener(normalize(state), forceRefresh);
      });
      nube.on("coupon:add:success", state => changed(state, listener));
      nube.on("coupon:remove:success", state => changed(state, listener));
      nube.on("customer:update", state => changed(state, listener, true));
      nube.on("location:updated", state => changed(state, listener));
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

export function createCashbackCheckoutApp({ enabled = false, appId, provider }: {
  enabled?: boolean;
  appId?: string;
  provider?: CashbackCheckoutProvider;
} = {}) {
  return (nube: NubeSDK) => {
    if (enabled && appId?.trim() && provider) mountCashbackCheckout(nubeSurface(nube, appId), provider);
  };
}

export const App = createCashbackCheckoutApp();
