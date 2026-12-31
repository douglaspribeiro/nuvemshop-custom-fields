import { expect, it, vi } from "vitest";
import {
  mountCashbackCheckout, type Checkout, type CheckoutPresentation, type CheckoutSurface,
} from "./checkout";
import type { CashbackCheckoutProvider, CheckoutQuote } from "./provider";

const checkout: Checkout = {
  context: { platform: "nuvemshop", appId: "cashback", storeId: "991",
    cartId: "gid://synthetic/Cart/81", sessionId: "session", currency: "BRL" },
  coupon: null, buyer: null, locale: "pt-BR",
};

function setup(initial: Checkout, available: string, supported = true) {
  let current = initial;
  let listener: ((checkout: Checkout | undefined, forceRefresh?: boolean) => void) | undefined;
  const surface: CheckoutSurface = {
    current: () => current, onChange: vi.fn(fn => { listener = fn; }),
    onComplete: vi.fn(), render: vi.fn(), clear: vi.fn(),
  };
  const provider = {
    supportsCheckout: vi.fn<CashbackCheckoutProvider["supportsCheckout"]>().mockReturnValue(supported),
    quote: vi.fn<CashbackCheckoutProvider["quote"]>().mockResolvedValue({
      id: "same-quote", currency: "BRL", availableMinor: available, applicableMinor: "100",
    }),
    apply: vi.fn<CashbackCheckoutProvider["apply"]>().mockResolvedValue("applied"),
    remove: vi.fn<CashbackCheckoutProvider["remove"]>().mockResolvedValue(undefined),
    notifyCouponRemoved: vi.fn(),
  };
  return {
    surface, provider,
    setCurrent: (next: Checkout, notify = true) => { current = next; if (notify) listener?.(next); },
    mount: () => mountCashbackCheckout(surface, provider),
    view: (): CheckoutPresentation | undefined => vi.mocked(surface.render).mock.lastCall?.[0],
  };
}

it("keeps quotes with the same opaque reference in separate platform, app and store scopes", async () => {
  const shopify = { ...checkout, context: { ...checkout.context, platform: "shopify" as const } };
  const nuvem = setup(checkout, "5000");
  const shop = setup(shopify, "8000");
  nuvem.mount();
  shop.mount();
  await vi.waitFor(() => {
    expect(nuvem.view()?.amounts?.available).toBe(5000n);
    expect(shop.view()?.amounts?.available).toBe(8000n);
  });
  nuvem.view()?.onUse();
  shop.view()?.onUse();
  expect(nuvem.provider.apply).toHaveBeenCalledExactlyOnceWith(checkout.context, "same-quote", null, expect.any(AbortSignal));
  expect(shop.provider.apply).toHaveBeenCalledExactlyOnceWith(shopify.context, "same-quote", null, expect.any(AbortSignal));
});

it("leaves checkout alone when the platform does not provide its checkout capability", () => {
  const context = { ...checkout.context, platform: "shopify" as const, storeId: "gid://shopify/Shop/991" };
  const shop = setup({ ...checkout, context }, "8000", false);
  shop.mount();
  expect(shop.provider.supportsCheckout).toHaveBeenCalledWith(context);
  expect(shop.provider.quote).not.toHaveBeenCalled();
  expect(shop.provider.apply).not.toHaveBeenCalled();
  expect(shop.surface.render).not.toHaveBeenCalled();
});

it.each([
  { platform: "shopify" as const },
  { appId: "cashback-other" },
  { storeId: "gid://shopify/Shop/991" },
  { cartId: "gid://synthetic/Cart/82" },
  { sessionId: "session-b" },
  { currency: "ARS" },
])("invalidates a previous quote if its checkout scope changes to %j", async (change) => {
  const f = setup(checkout, "5000");
  f.mount();
  await vi.waitFor(() => expect(f.view()?.view).toBe("ready"));
  const previous = f.view();
  const next = { ...checkout, context: { ...checkout.context, ...change } };
  f.setCurrent(next);
  previous?.onUse();
  expect(f.provider.apply).not.toHaveBeenCalled();
  expect(f.provider.quote).toHaveBeenLastCalledWith(next.context, expect.any(AbortSignal));
});

it("ignores a delayed quote from the previous platform after the checkout scope changes", async () => {
  let resolveOld!: (quote: CheckoutQuote) => void;
  const oldQuote = new Promise<CheckoutQuote>(resolve => { resolveOld = resolve; });
  const f = setup(checkout, "5000");
  f.provider.quote.mockReturnValueOnce(oldQuote)
    .mockResolvedValueOnce({ id: "shopify-quote", currency: "BRL", availableMinor: "8000", applicableMinor: "100" });
  f.mount();
  const shopify = {
    ...checkout,
    context: { ...checkout.context, platform: "shopify" as const, storeId: "gid://shopify/Shop/991" },
  };
  f.setCurrent(shopify);
  await vi.waitFor(() => expect(f.view()?.amounts?.available).toBe(8000n));
  expect(f.provider.quote.mock.calls[0][1].aborted).toBe(true);

  resolveOld({ id: "same-quote", currency: "BRL", availableMinor: "5000", applicableMinor: "100" });
  await Promise.resolve();
  await vi.waitFor(() => expect(f.view()?.amounts?.available).toBe(8000n));
  expect(f.view()?.view).toBe("ready");
  expect(f.provider.quote).toHaveBeenLastCalledWith(shopify.context, expect.any(AbortSignal));
  expect(f.provider.apply).not.toHaveBeenCalled();
});
