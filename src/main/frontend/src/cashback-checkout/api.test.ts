import { describe, expect, it, vi } from "vitest";
import { createCashbackApiProvider, normalizeApiBase } from "./api";
import type { CheckoutContext, CouponGateway } from "./provider";

const context: CheckoutContext = {
  platform: "nuvemshop", appId: "cashback-721", storeId: "991", cartId: "cart-1",
  sessionId: "session-a", currency: "BRL", email: "Buyer@Example.test",
  customerId: "12", locale: "pt-BR", currentCouponCode: null,
  currentCouponDiscountMinor: null, cartSubtotalMinor: "10000", eligibleBaseMinor: "9000",
};
const signal = () => new AbortController().signal;

type Call = { url: string; body: Record<string, unknown> };

function setup(responses: Record<string, { status: number; json?: unknown }>, gatewayOk = true) {
  const calls: Call[] = [];
  const order: string[] = [];
  const fetchFn = vi.fn(async (url: string, init: { body: string }) => {
    const path = url.split("/").pop()!;
    calls.push({ url, body: JSON.parse(init.body) as Record<string, unknown> });
    order.push(`post:${path}`);
    const response = responses[path] ?? { status: 200, json: { status: "ok" } };
    return { status: response.status, json: async () => response.json };
  });
  const gateway: CouponGateway = {
    addCoupon: vi.fn(async () => { order.push("coupon:add"); return gatewayOk; }),
    removeCoupon: vi.fn(async () => { order.push("coupon:remove"); return gatewayOk; }),
  };
  const provider = createCashbackApiProvider(
    { appId: "cashback-721", apiBase: "https://api.example.test/" },
    gateway,
    fetchFn as unknown as typeof fetch,
  );
  return { provider, gateway, calls, order, fetchFn };
}

const quoteOk = {
  quote: { status: 200, json: { status: "available", quoteId: "q-1", currency: "BRL", availableMinor: "5000", applicableMinor: "2000", widgetColor: "#123456" } },
};
const applyOk = {
  ...quoteOk,
  apply: { status: 200, json: { status: "coupon_issued", reservationId: "r-1", couponCode: "CASH-SECRET", discountMinor: "2000" } },
};

describe("cashback API provider", () => {
  it("is fail-closed without appId, valid HTTPS base, platform or e-mail", () => {
    const { provider, gateway } = setup(quoteOk);
    expect(provider.supportsCheckout(context)).toBe(true);
    expect(provider.supportsCheckout({ ...context, email: null })).toBe(false);
    expect(provider.supportsCheckout({ ...context, email: "not-an-email" })).toBe(false);
    expect(provider.supportsCheckout({ ...context, appId: "other" })).toBe(false);
    expect(provider.supportsCheckout({ ...context, platform: "shopify" })).toBe(false);
    const insecure = createCashbackApiProvider(
      { appId: "cashback-721", apiBase: "http://api.example.test" }, gateway);
    expect(insecure.supportsCheckout(context)).toBe(false);
    expect(normalizeApiBase("https://api.example.test///")).toBe("https://api.example.test");
    expect(normalizeApiBase("http://localhost:8080")).toBe("http://localhost:8080");
    expect(normalizeApiBase("https://user:pass@api.example.test")).toBeNull();
    expect(normalizeApiBase("")).toBeNull();
  });

  it("quotes with normalized identity and returns amounts", async () => {
    const { provider, calls } = setup(quoteOk);
    await expect(provider.quote(context, signal())).resolves.toEqual({
      id: "q-1", currency: "BRL", availableMinor: "5000", applicableMinor: "2000",
      widgetColor: "#123456", expiresAt: undefined,
    });
    expect(calls[0].url).toBe("https://api.example.test/cashback/checkout/quote");
    expect(calls[0].body).toMatchObject({
      storeId: 991, email: "buyer@example.test", customerId: "12", eligibleBase: "90.00",
    });
  });

  it.each([
    [{ status: 200, json: { status: "unavailable" } }],
    [{ status: 204 }],
    [{ status: 403, json: { error: "nope" } }],
    [{ status: 200, json: { status: "available", quoteId: "q", currency: "BRL", availableMinor: "0", applicableMinor: "0" } }],
  ])("maps no-balance/unauthorized to null: %j", async response => {
    const { provider } = setup({ quote: response });
    await expect(provider.quote(context, signal())).resolves.toBeNull();
  });

  it("throws a generic error on API failure, without leaking the body", async () => {
    const { provider } = setup({ quote: { status: 500, json: { error: "db password" } } });
    await expect(provider.quote(context, signal())).rejects.toThrow("cashback_request_failed");
  });

  it("times out a hanging quote", async () => {
    const gateway: CouponGateway = { addCoupon: vi.fn(), removeCoupon: vi.fn() };
    const fetchFn = vi.fn((_url: string, init: { signal: AbortSignal }) => new Promise((_resolve, reject) => {
      init.signal.addEventListener("abort", () => reject(new Error("aborted")));
    }));
    const provider = createCashbackApiProvider(
      { appId: "cashback-721", apiBase: "https://api.example.test", timeoutMs: 10 },
      gateway, fetchFn as unknown as typeof fetch,
    );
    await expect(provider.quote(context, signal())).rejects.toThrow("cashback_request_failed");
  });

  it("reserves, applies via coupon:add only, then confirms — code never in API bodies after apply", async () => {
    const { provider, gateway, calls, order } = setup(applyOk);
    await expect(provider.apply(context, "q-1", "NATAL", signal())).resolves.toBe("applied");
    expect(gateway.addCoupon).toHaveBeenCalledWith("CASH-SECRET", expect.any(AbortSignal));
    expect(order).toEqual(["post:apply", "coupon:add", "post:confirm"]);
    expect(calls[0].body).toMatchObject({
      quoteId: "q-1", existingCouponPresent: true, replaceConfirmed: true, eligibleBase: "90.00",
    });
    expect(calls[0].body.requestId).toMatch(/^[0-9a-f-]{36}$/);
    expect(calls[1].body).toMatchObject({ reservationId: "r-1" });
    expect(JSON.stringify(calls)).not.toContain("CASH-SECRET");
  });

  it("returns changed on a stale quote and never touches the coupon", async () => {
    const { provider, gateway } = setup({ apply: { status: 409, json: { status: "changed" } } });
    await expect(provider.apply(context, "q-1", null, signal())).resolves.toBe("changed");
    expect(gateway.addCoupon).not.toHaveBeenCalled();
  });

  it("releases the reservation when coupon:add fails", async () => {
    const { provider, calls, order } = setup(applyOk, false);
    await expect(provider.apply(context, "q-1", null, signal())).rejects.toThrow("cashback_request_failed");
    expect(order).toEqual(["post:apply", "coupon:add", "post:remove"]);
    expect(calls[calls.length - 1]?.body).toMatchObject({ reservationId: "r-1" });
    expect(JSON.stringify(calls)).not.toContain("CASH-SECRET");
  });

  it("removes the coupon from the cart before releasing the reservation", async () => {
    const { provider, calls, order } = setup(applyOk);
    await provider.apply(context, "q-1", null, signal());
    order.length = 0;
    await provider.remove(context, signal());
    expect(order).toEqual(["coupon:remove", "post:remove"]);
    expect(calls[calls.length - 1]?.body).toMatchObject({ reservationId: "r-1" });
  });

  it("keeps the hold when coupon:remove fails", async () => {
    const { provider, calls } = setup(applyOk);
    await provider.apply(context, "q-1", null, signal());
    const before = calls.length;
    const failing = createCashbackApiProvider(
      { appId: "cashback-721", apiBase: "https://api.example.test" },
      { addCoupon: vi.fn(), removeCoupon: vi.fn(async () => false) },
      vi.fn(async () => ({ status: 200, json: async () => ({}) })) as unknown as typeof fetch,
    );
    await expect(failing.remove(context, signal())).rejects.toThrow("cashback_request_failed");
    expect(calls).toHaveLength(before);
  });

  it("retries a pending apply with the same requestId", async () => {
    let attempts = 0;
    const { provider, calls } = setup({
      apply: { status: 200, json: { status: "pending", reservationId: "r-1" } },
    });
    void provider;
    // First call pending, second issued: rebuild with a counting fetch.
    const gateway: CouponGateway = { addCoupon: vi.fn(async () => true), removeCoupon: vi.fn(async () => true) };
    const fetchFn = vi.fn(async (url: string, init: { body: string }) => {
      calls.push({ url, body: JSON.parse(init.body) as Record<string, unknown> });
      attempts++;
      const json = url.endsWith("/apply") && attempts === 1
        ? { status: "pending", reservationId: "r-1" }
        : url.endsWith("/apply")
          ? { status: "coupon_issued", reservationId: "r-1", couponCode: "CASH-SECRET" }
          : { status: "ok" };
      return { status: 200, json: async () => json };
    });
    const retrying = createCashbackApiProvider(
      { appId: "cashback-721", apiBase: "https://api.example.test" },
      gateway, fetchFn as unknown as typeof fetch,
    );
    await expect(retrying.apply(context, "q-1", null, signal())).resolves.toBe("applied");
    const applyCalls = calls.filter(call => call.url.endsWith("/apply"));
    expect(applyCalls).toHaveLength(2);
    expect(applyCalls[0].body.requestId).toBe(applyCalls[1].body.requestId);
    expect(applyCalls[0].body).toMatchObject({ existingCouponPresent: false, replaceConfirmed: false });
  });

  it("notifies removal fire-and-forget and swallows API failure", async () => {
    const { provider, calls } = setup({ remove: { status: 500, json: {} } });
    provider.notifyCouponRemoved?.(context);
    await vi.waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0].url).toContain("/cashback/checkout/remove");
  });
});
