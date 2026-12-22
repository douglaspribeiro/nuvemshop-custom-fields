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
    coupon, locale: LOCALES[currency], cartState: cartSnapshot(state) };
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

function nubeSurface(nube: NubeSDK, appId: string): CheckoutSurface {
  const normalize = (state: NubeSDKState | null) => checkoutFrom(state, appId);
  return {
    current: () => normalize(safeState(nube)),
    onChange(listener) {
      nube.on("checkout:ready", state => listener(normalize(state)));
      nube.on("cart:update", state => listener(normalize(state)));
      nube.on("coupon:add:success", state => listener(normalize(state)));
      nube.on("coupon:remove:success", state => listener(normalize(state)));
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
