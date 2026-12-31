import type { NubeSDK, NubeSDKState } from "@tiendanube/nube-sdk-types";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { App, createCashbackCheckoutApp } from "./main";
import type { CashbackCheckoutProvider, CheckoutQuote } from "./provider";

const QUOTE = { id: "quote-1", currency: "BRL", availableMinor: "5000", applicableMinor: "2000" };
const CHECKOUT = "after_line_items_price";

type Rendered = {
  type: string;
  children?: Rendered | string | (Rendered | string)[];
  onClick?: () => void;
  disabled?: boolean;
  style?: { backgroundColor?: string; color?: string };
};

function content(node: Rendered | string): string {
  if (typeof node === "string") return node;
  return [node.children ?? []].flat().map(content).join(" ");
}

function buttons(node: Rendered | string): Rendered[] {
  if (typeof node === "string") return [];
  return node.type === "button" ? [node] : [node.children ?? []].flat().flatMap(buttons);
}

function state(coupon?: string, currency = "BRL", session = "session-a", buyer = 12, language?: string): NubeSDKState {
  return {
    location: { page: { type: "checkout", data: { step: "payment" } } },
    cart: { id: "cart-1", coupon: { code: coupon } },
    store: { id: 991, currency, language },
    session: { id: session },
    customer: { id: buyer, contact: { email: "private@example.test" } },
  } as unknown as NubeSDKState;
}

function fixture(initial = state()) {
  let current = initial;
  const ui = new Map<string, Rendered>();
  const listeners = new Map<string, ((value: NubeSDKState) => void)[]>();
  const render = vi.fn((slot: string, node: Rendered) => ui.set(slot, node));
  const clearSlot = vi.fn((slot: string) => ui.delete(slot));
  const send = vi.fn();
  const nube = {
    getState: () => current, render, clearSlot, send,
    on: (event: string, listener: (value: NubeSDKState) => void) =>
      listeners.set(event, [...(listeners.get(event) ?? []), listener]),
  } as unknown as NubeSDK;
  const quote = vi.fn<CashbackCheckoutProvider["quote"]>().mockResolvedValue(QUOTE);
  const apply = vi.fn<CashbackCheckoutProvider["apply"]>().mockResolvedValue("applied");
  const supportsCheckout = vi.fn<CashbackCheckoutProvider["supportsCheckout"]>().mockReturnValue(true);
  const remove = vi.fn<CashbackCheckoutProvider["remove"]>().mockResolvedValue(undefined);
  const notifyCouponRemoved = vi.fn();
  return {
    nube, quote, apply, supportsCheckout, remove, notifyCouponRemoved, render, send, listeners, ui,
    start() { createCashbackCheckoutApp({ enabled: true, appId: "cashback-721",
      provider: { quote, apply, supportsCheckout, remove, notifyCouponRemoved } })(nube); },
    change(value: NubeSDKState, event?: string) {
      current = value;
      if (event) for (const listener of listeners.get(event) ?? []) listener(current);
    },
    text: () => content(ui.get(CHECKOUT) ?? ""),
    button: (label: string) => {
      const result = buttons(ui.get(CHECKOUT) ?? "").find(button => content(button) === label);
      if (!result) throw new Error(`Botão ausente: ${label}`);
      return result;
    },
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: Error) => void;
  const promise = new Promise<T>((done, fail) => { resolve = done; reject = fail; });
  return { promise, resolve, reject };
}

beforeEach(() => vi.stubGlobal("self", { __APP_DATA__: { id: "test-cashback" } }));
afterEach(() => {
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

describe("Checkout Cashback", () => {
  it("starts disabled and leaves the native checkout alone", () => {
    const f = fixture();
    App(f.nube);
    createCashbackCheckoutApp({ provider: f })(f.nube);
    createCashbackCheckoutApp({ enabled: true })(f.nube);
    expect(f.listeners.size).toBe(0);
    expect(f.render).not.toHaveBeenCalled();
    expect(f.send).not.toHaveBeenCalled();
    expect(f.quote).not.toHaveBeenCalled();
  });

  it("uses the color from the authorized quote for the checkout action", async () => {
    const f = fixture();
    f.quote.mockResolvedValue({ ...QUOTE, widgetColor: "#EEEEEE" });
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback").style)
      .toEqual({ backgroundColor: "#EEEEEE", color: "#000000", minHeight: "44px" }));
  });

  it("waits for an authorized quote, shows the amounts, and applies only on click", async () => {
    const f = fixture();
    f.start();
    expect(f.text()).toContain("Consultando seu cashback");
    await vi.waitFor(() => expect(f.text().replace(/\s/g, " ")).toContain("Saldo disponível R$ 50,00"));
    expect(f.text().replace(/\s/g, " ")).toContain("Você pode usar neste pedido R$ 20,00");
    expect(f.text().replace(/\s/g, " ")).toContain("Saldo após o pagamento se você usar o cashback R$ 30,00");
    expect(f.quote).toHaveBeenCalledWith({
      platform: "nuvemshop", appId: "cashback-721", storeId: "991", cartId: "cart-1",
      sessionId: "session-a", currency: "BRL", email: "private@example.test",
      customerId: "12", locale: "pt-BR", currentCouponCode: null,
      currentCouponDiscountMinor: null, cartSubtotalMinor: null, eligibleBaseMinor: null,
    }, expect.any(AbortSignal));
    expect(f.apply).not.toHaveBeenCalled();

    const click = f.button("Usar cashback").onClick!;
    click();
    click();
    expect(f.button("Aplicando cashback…").disabled).toBe(true);
    expect(f.apply).toHaveBeenCalledTimes(1);
    expect(f.apply).toHaveBeenCalledWith(expect.objectContaining({ storeId: "991" }),
      "quote-1", null, expect.any(AbortSignal));
    f.change(state("CASH-1"), "coupon:add:success");
    await vi.waitFor(() => expect(f.text()).toContain("Cashback aplicado ao pedido."));
    expect(f.ui.get("corner_bottom_right")?.type).toBe("toastRoot");
    expect(f.send).not.toHaveBeenCalled();
  });

  it("requires explicit replacement and lets the buyer keep their coupon", async () => {
    const f = fixture(state("NATAL"));
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    expect(f.text()).toContain("confirme a substituição do cupom");
    f.button("Manter cupom atual").onClick!();
    expect(f.apply).not.toHaveBeenCalled();
    f.button("Usar cashback").onClick!();
    f.button("Substituir cupom e usar cashback").onClick!();
    expect(f.apply).toHaveBeenCalledWith(expect.anything(), "quote-1", "NATAL", expect.any(AbortSignal));
    await vi.waitFor(() => expect(f.text()).toContain("Cashback aplicado ao pedido."));
  });

  it("invalidates replacement consent when the coupon changes", async () => {
    const f = fixture(state("NATAL"));
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    f.change(state("ANO-NOVO"));
    f.button("Substituir cupom e usar cashback").onClick!();
    expect(f.apply).not.toHaveBeenCalled();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    f.button("Substituir cupom e usar cashback").onClick!();
    expect(f.apply).toHaveBeenCalledWith(expect.anything(), "quote-1", "ANO-NOVO", expect.any(AbortSignal));
    await vi.waitFor(() => expect(f.text()).toContain("Cashback aplicado ao pedido."));
  });

  it("never displays a previous buyer's quote after an identity update", async () => {
    const f = fixture();
    const previous = deferred<CheckoutQuote>();
    f.quote.mockReturnValueOnce(previous.promise).mockResolvedValueOnce(null);
    f.start();
    const signal = f.quote.mock.calls[0][1];
    f.change(state(undefined, "BRL", "session-b"), "customer:update");
    expect(signal.aborted).toBe(true);
    previous.resolve(QUOTE);
    await vi.waitFor(() => expect(f.ui.has(CHECKOUT)).toBe(false));
    expect(f.render.mock.calls.map(([, node]) => content(node)).join()).not.toContain("Saldo disponível");
    expect(f.apply).not.toHaveBeenCalled();
  });

  it("ignores a completed application after the buyer changes on the same cart and session", async () => {
    const f = fixture();
    const previous = deferred<"applied">();
    f.apply.mockReturnValueOnce(previous.promise);
    f.quote.mockResolvedValueOnce(QUOTE).mockResolvedValueOnce(null);
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    f.change(state(), "customer:update");
    previous.resolve("applied");
    await vi.waitFor(() => expect(f.ui.has(CHECKOUT)).toBe(false));
    expect(f.ui.has("corner_bottom_right")).toBe(false);
  });

  it("rechecks the session before displaying a quote when the SDK event arrives late", async () => {
    const f = fixture();
    const previous = deferred<CheckoutQuote>();
    f.quote.mockReturnValueOnce(previous.promise).mockResolvedValue(null);
    f.start();
    const next = state(undefined, "BRL", "session-b");
    f.change(next);
    previous.resolve(QUOTE);

    await vi.waitFor(() => expect(f.ui.has(CHECKOUT)).toBe(false));
    expect(f.render.mock.calls.map(([, node]) => content(node)).join()).not.toContain("Saldo disponível");
    f.change(next, "customer:update");
    await vi.waitFor(() => expect(f.ui.has(CHECKOUT)).toBe(false));
    expect(f.quote).toHaveBeenLastCalledWith(expect.objectContaining({ sessionId: "session-b" }), expect.any(AbortSignal));
  });

  it("rechecks the session before announcing a successful application when the SDK event arrives late", async () => {
    const f = fixture();
    const previous = deferred<"applied">();
    f.apply.mockReturnValueOnce(previous.promise);
    f.quote.mockResolvedValueOnce(QUOTE).mockResolvedValue(null);
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    const next = state(undefined, "BRL", "session-b");
    f.change(next);
    previous.resolve("applied");

    await vi.waitFor(() => expect(f.ui.has(CHECKOUT)).toBe(false));
    expect(f.render.mock.calls.some(([slot]) => slot === "corner_bottom_right")).toBe(false);
    f.change(next, "customer:update");
    await vi.waitFor(() => expect(f.ui.has(CHECKOUT)).toBe(false));
    expect(f.apply).toHaveBeenCalledTimes(1);
  });

  it("suppresses a late failure when the buyer changes without changing the cart or session ID", async () => {
    const f = fixture();
    const previous = deferred<CheckoutQuote>();
    f.quote.mockReturnValueOnce(previous.promise).mockResolvedValue(null);
    f.start();
    f.change(state(undefined, "BRL", "session-a", 99));
    previous.reject(new Error("Falha da sessão anterior"));

    await vi.waitFor(() => expect(f.ui.has(CHECKOUT)).toBe(false));
    expect(f.render.mock.calls.some(([slot]) => slot === "corner_bottom_right")).toBe(false);
  });

  it("renders nothing when there is no balance", async () => {
    const f = fixture(state(undefined, "CLP"));
    f.quote.mockResolvedValueOnce({ ...QUOTE, currency: "CLP", availableMinor: "0", applicableMinor: "0" });
    f.start();
    await vi.waitFor(() => expect(f.ui.has(CHECKOUT)).toBe(false));
    expect(f.text()).toBe("");
    expect(f.apply).not.toHaveBeenCalled();
  });

  it("shows balance without zero lines when nothing is applicable, in the store language", async () => {
    const f = fixture(state(undefined, "CLP", "session-a", 12, "es"));
    f.quote.mockResolvedValueOnce({ ...QUOTE, currency: "CLP", availableMinor: "5000", applicableMinor: "0" });
    f.start();
    await vi.waitFor(() => expect(f.text()).toContain("El cashback no está disponible en este pedido."));
    expect(f.text()).toContain("Saldo disponible");
    expect(f.text()).not.toContain("Puedes usar");
    expect(f.text()).not.toContain("Saldo después");
    expect(buttons(f.ui.get(CHECKOUT) ?? "")).toHaveLength(0);
  });

  it("uses the store language, not the currency, for texts", async () => {
    const f = fixture(state(undefined, "BRL", "session-a", 12, "es"));
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    expect(f.text()).toContain("Saldo disponible");
    expect(f.quote).toHaveBeenCalledWith(expect.objectContaining({ locale: "es-BR" }), expect.any(AbortSignal));
  });

  it("compares current coupon vs cashback values before replacing, without any code", async () => {
    const initial = state("NATAL");
    (initial.cart as { prices?: unknown }).prices = { subtotal: 100, discount_coupon: 5 };
    const f = fixture(initial);
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    const text = f.text().replace(/\s/g, " ");
    expect(text).toContain("Cupom atual −R$ 5,00");
    expect(text).toContain("Cashback neste pedido −R$ 20,00");
    expect(text).not.toContain("NATAL");
    expect(f.apply).not.toHaveBeenCalled();
  });

  it("lets the buyer remove applied cashback and quotes again", async () => {
    const f = fixture();
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    await vi.waitFor(() => expect(f.button("Remover cashback")).toBeDefined());
    f.button("Remover cashback").onClick!();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    expect(f.remove).toHaveBeenCalledTimes(1);
    expect(f.quote).toHaveBeenCalledTimes(2);
  });

  it("releases and re-quotes when the applied coupon is removed externally", async () => {
    const f = fixture();
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    await vi.waitFor(() => expect(f.text()).toContain("Cashback aplicado ao pedido."));
    f.change(state("CASH-SECRET"), "coupon:add:success");
    expect(f.text()).not.toContain("CASH-SECRET");
    f.change(state(), "coupon:removed");
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    expect(f.notifyCouponRemoved).toHaveBeenCalledTimes(1);
    expect(f.text()).not.toContain("CASH-SECRET");
  });

  it("stays off when enabled without a valid HTTPS apiBase", () => {
    const f = fixture();
    createCashbackCheckoutApp({ enabled: true, appId: "cashback-721" })(f.nube);
    createCashbackCheckoutApp({ enabled: true, appId: "cashback-721", apiBase: "http://api.example.test" })(f.nube);
    expect(f.listeners.size).toBe(0);
    expect(f.render).not.toHaveBeenCalled();
  });

  it("wires the real API provider: quote, reserve, coupon:add, confirm, remove", async () => {
    const initial = state();
    (initial.cart as { prices?: unknown }).prices = { subtotal: 100, discount_promotion: 10 };
    const f = fixture(initial);
    const calls: { url: string; body: Record<string, unknown> }[] = [];
    const fetchFn = vi.fn(async (url: string, init: { body: string }) => {
      const body = JSON.parse(init.body) as Record<string, unknown>;
      calls.push({ url, body });
      const payload = url.endsWith("/quote")
        ? { status: "available", quoteId: "q-1", currency: "BRL", availableMinor: "5000", applicableMinor: "2000" }
        : url.endsWith("/apply")
          ? { status: "coupon_issued", reservationId: "r-1", couponCode: "CASH-SECRET", discountMinor: "2000" }
          : { status: "ok" };
      return { status: 200, json: async () => payload };
    });
    vi.stubGlobal("fetch", fetchFn);
    createCashbackCheckoutApp({ enabled: true, appId: "cashback-721", apiBase: "https://api.example.test/" })(f.nube);
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    expect(calls[0].url).toBe("https://api.example.test/cashback/checkout/quote");
    expect(calls[0].body).toMatchObject({ storeId: 991, email: "private@example.test", eligibleBase: "90.00" });

    f.button("Usar cashback").onClick!();
    await vi.waitFor(() => expect(f.send).toHaveBeenCalledWith("coupon:add", expect.any(Function)));
    const modifier = f.send.mock.calls.find(([event]) => event === "coupon:add")?.[1] as () => unknown;
    expect(modifier()).toEqual({ cart: { coupon: { code: "CASH-SECRET" } } });
    expect(f.text()).not.toContain("CASH-SECRET");
    const appliedState = state("CASH-SECRET");
    (appliedState.cart as { prices?: unknown }).prices = { subtotal: 100, discount_promotion: 10, discount_coupon: 20 };
    f.change(appliedState, "coupon:add:success");
    await vi.waitFor(() => expect(f.text()).toContain("Cashback aplicado ao pedido."));
    expect(calls.map(call => call.url.split("/").pop())).toEqual(["quote", "apply", "confirm"]);
    expect(JSON.stringify(calls)).not.toContain("CASH-SECRET");

    f.button("Remover cashback").onClick!();
    await vi.waitFor(() => expect(f.send).toHaveBeenCalledWith("coupon:remove"));
    f.change(initial, "coupon:remove:success");
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    expect(calls.map(call => call.url.split("/").pop())).toEqual(["quote", "apply", "confirm", "remove", "quote"]);
    expect(calls[3].body.reservationId).toBe("r-1");
  });

  it("hides an unauthorized quote even if the SDK has an ID and email", async () => {
    const f = fixture();
    f.quote.mockResolvedValueOnce(null);
    f.start();
    await vi.waitFor(() => expect(f.ui.has(CHECKOUT)).toBe(false));
    expect(f.apply).not.toHaveBeenCalled();
  });

  it("shows failure without leaking the provider error and retries by quoting again", async () => {
    const f = fixture();
    f.apply.mockRejectedValueOnce(new Error("private credentials or identifiers"));
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    await vi.waitFor(() => expect(f.text()).toContain("Você pode continuar a compra."));
    expect(f.text()).not.toContain("private credentials");
    f.button("Consultar cashback novamente").onClick!();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    expect(f.apply).toHaveBeenCalledTimes(1);
  });

  it("refreshes a changed quote without automatically applying a different amount", async () => {
    const f = fixture();
    f.quote.mockResolvedValueOnce(QUOTE)
      .mockResolvedValueOnce({ ...QUOTE, id: "quote-2", applicableMinor: "1800" });
    f.apply.mockResolvedValueOnce("changed");
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    await vi.waitFor(() => expect(f.text().replace(/\s/g, " ")).toContain("R$ 18,00"));
    expect(f.apply).toHaveBeenCalledTimes(1);
    expect(f.ui.has("corner_bottom_right")).toBe(false);
    expect(f.button("Usar cashback")).toBeDefined();
  });

  it("clears the stale balance and keeps the current coupon when debt blocks application", async () => {
    const f = fixture(state("EXISTING"));
    f.quote.mockResolvedValueOnce(QUOTE).mockResolvedValueOnce(null);
    f.apply.mockResolvedValueOnce("changed");
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    const confirm = f.button("Substituir cupom e usar cashback").onClick!;
    confirm();

    await vi.waitFor(() => expect(f.ui.has(CHECKOUT)).toBe(false));
    confirm();
    expect(f.apply).toHaveBeenCalledTimes(1);
    expect(f.apply.mock.calls[0]?.[2]).toBe("EXISTING");
    expect(f.ui.has("corner_bottom_right")).toBe(false);
  });

  it("clears balance and ignores the old CTA when checkout completes", async () => {
    const f = fixture();
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    const click = f.button("Usar cashback").onClick!;
    f.change(state(), "checkout:success");
    click();
    expect(f.ui.has(CHECKOUT)).toBe(false);
    expect(f.apply).not.toHaveBeenCalled();
  });

  it("times out an unresponsive provider without sending a checkout command", async () => {
    vi.useFakeTimers();
    const f = fixture();
    f.quote.mockReturnValueOnce(new Promise(() => {}));
    f.start();
    await vi.advanceTimersByTimeAsync(8_000);
    expect(f.text()).toContain("Você pode continuar a compra.");
    expect(f.quote.mock.calls[0][1].aborted).toBe(true);
    expect(f.send).not.toHaveBeenCalled();
  });

  it("fails closed when a quote is in another currency or exceeds the available balance", async () => {
    const f = fixture();
    f.quote.mockResolvedValueOnce({ ...QUOTE, currency: "ARS" })
      .mockResolvedValueOnce({ ...QUOTE, applicableMinor: "5001" });
    f.start();
    await vi.waitFor(() => expect(f.text()).toContain("Você pode continuar a compra."));
    f.button("Consultar cashback novamente").onClick!();
    await vi.waitFor(() => expect(f.text()).toContain("Você pode continuar a compra."));
    expect(f.text()).not.toContain("Saldo disponível");
    expect(f.apply).not.toHaveBeenCalled();
  });

  it("ignores an old quote and its button after a same-cart update", async () => {
    const f = fixture();
    f.quote.mockResolvedValueOnce(QUOTE)
      .mockResolvedValueOnce({ ...QUOTE, id: "quote-new", applicableMinor: "1800" });
    f.start();
    await vi.waitFor(() => expect(f.text().replace(/\s/g, " ")).toContain("R$ 20,00"));
    const oldClick = f.button("Usar cashback").onClick!;
    f.change(state(), "cart:update");
    oldClick();
    await vi.waitFor(() => expect(f.text().replace(/\s/g, " ")).toContain("R$ 18,00"));
    expect(f.apply).not.toHaveBeenCalled();
  });

  it.each([true, false])("revalidates a late application after the SDK cart changes, event sent first: %s", async (eventSent) => {
    const f = fixture();
    const previous = deferred<"applied">();
    f.quote.mockResolvedValueOnce(QUOTE)
      .mockResolvedValueOnce({ ...QUOTE, id: "quote-new", applicableMinor: "1800" });
    f.apply.mockReturnValueOnce(previous.promise);
    const initial = state();
    const changed = {
      ...initial,
      cart: { ...initial.cart, items: [{ id: 123, quantity: 1 }] },
    } as unknown as NubeSDKState;

    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    f.change(changed, eventSent ? "cart:update" : undefined);
    previous.resolve("applied");

    await vi.waitFor(() => expect(f.quote).toHaveBeenCalledTimes(2));
    await vi.waitFor(() => expect(f.text().replace(/\s/g, " ")).toContain("R$ 18,00"));
    expect(f.text()).not.toContain("Cashback aplicado ao pedido.");
    expect(f.ui.has("corner_bottom_right")).toBe(false);
    expect(f.apply).toHaveBeenCalledTimes(1);
  });

  it("keeps a pending application when cart:update repeats the same cart state", async () => {
    const f = fixture();
    const pending = deferred<"applied">();
    f.apply.mockReturnValueOnce(pending.promise);
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    const signal = f.apply.mock.calls[0][3];

    f.change(state(), "cart:update");

    expect(signal.aborted).toBe(false);
    expect(f.quote).toHaveBeenCalledTimes(1);
    expect(f.text()).toContain("Aplicando cashback");
    expect(f.button("Aplicando cashback…").disabled).toBe(true);

    pending.resolve("applied");
    await vi.waitFor(() => expect(f.text()).toContain("Cashback aplicado ao pedido."));
    expect(f.quote).toHaveBeenCalledTimes(1);
    expect(f.apply).toHaveBeenCalledTimes(1);
    expect(f.ui.get("corner_bottom_right")?.type).toBe("toastRoot");
  });

  it("cancels a pending application and re-quotes when cart:update has a real change", async () => {
    const f = fixture();
    const pending = deferred<"applied">();
    f.apply.mockReturnValueOnce(pending.promise);
    f.quote.mockResolvedValueOnce(QUOTE)
      .mockResolvedValueOnce({ ...QUOTE, id: "quote-new", applicableMinor: "1800" });
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    const signal = f.apply.mock.calls[0][3];
    const initial = state();
    const changed = {
      ...initial,
      cart: { ...initial.cart, items: [{ id: 123, quantity: 2 }], prices: { subtotal: 9000, total: 10500 } },
    } as unknown as NubeSDKState;

    f.change(changed, "cart:update");

    expect(signal.aborted).toBe(true);
    await vi.waitFor(() => expect(f.text().replace(/\s/g, " ")).toContain("R$ 18,00"));
    expect(f.quote).toHaveBeenCalledTimes(2);
    pending.resolve("applied");
    await Promise.resolve();
    expect(f.text()).not.toContain("Cashback aplicado ao pedido.");
    expect(f.button("Usar cashback")).toBeDefined();
    expect(f.ui.has("corner_bottom_right")).toBe(false);
  });

  it("offers a higher quote after a subtotal increase and replaces only after renewed confirmation", async () => {
    const initial = state("cashback-anterior");
    const f = fixture(initial);
    f.quote.mockResolvedValueOnce(QUOTE)
      .mockResolvedValueOnce({ ...QUOTE, id: "quote-higher", applicableMinor: "3000" });
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    const oldConfirmation = f.button("Substituir cupom e usar cashback").onClick!;

    const changed = { ...initial, cart: { ...initial.cart,
      prices: { ...initial.cart.prices, subtotal: 15000 } } };
    f.change(changed, "cart:update");
    oldConfirmation();
    await vi.waitFor(() => expect(f.text().replace(/\s/g, " ")).toContain("R$ 30,00"));
    expect(f.apply).not.toHaveBeenCalled();

    f.button("Usar cashback").onClick!();
    const confirm = f.button("Substituir cupom e usar cashback").onClick!;
    confirm();
    confirm();
    await vi.waitFor(() => expect(f.text()).toContain("Cashback aplicado ao pedido."));
    expect(f.apply).toHaveBeenCalledExactlyOnceWith(expect.anything(), "quote-higher", "cashback-anterior",
      expect.any(AbortSignal));
    expect(f.send).not.toHaveBeenCalled();
  });

  it("invalidates the pending application when only a competing promotion changes", async () => {
    const initial = state();
    const f = fixture(initial);
    const oldApplication = deferred<"applied">();
    f.apply.mockReturnValueOnce(oldApplication.promise);
    f.quote.mockResolvedValueOnce(QUOTE)
      .mockResolvedValueOnce({ ...QUOTE, id: "incompatible", applicableMinor: "0" });
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    const signal = f.apply.mock.calls[0][3];

    f.change({ ...initial, cart: { ...initial.cart, prices: {
      ...initial.cart.prices, discount_promotion: 1000,
    } } }, "cart:update");
    oldApplication.resolve("applied");

    expect(signal.aborted).toBe(true);
    await vi.waitFor(() => expect(f.text()).toContain("Neste pedido, o cashback não está disponível."));
    expect(() => f.button("Usar cashback")).toThrow();
    expect(f.text()).not.toContain("Cashback aplicado ao pedido.");
    expect(f.apply).toHaveBeenCalledTimes(1);
  });

  it("re-quotes when a real cart change arrives first in location:updated and then in cart:update with the same new state", async () => {
    const f = fixture();
    const pending = deferred<"applied">();
    f.apply.mockReturnValueOnce(pending.promise);
    f.quote.mockResolvedValueOnce(QUOTE)
      .mockResolvedValue({ ...QUOTE, id: "quote-new", applicableMinor: "1800" });
    f.start();
    await vi.waitFor(() => expect(f.button("Usar cashback")).toBeDefined());
    f.button("Usar cashback").onClick!();
    const signal = f.apply.mock.calls[0][3];
    const initial = state();
    const changed = {
      ...initial,
      cart: { ...initial.cart, items: [{ id: 123, quantity: 2 }], prices: { subtotal: 9000, total: 10500 } },
    } as unknown as NubeSDKState;

    f.change(changed, "location:updated");
    f.change(changed, "cart:update");

    expect(signal.aborted).toBe(true);
    await vi.waitFor(() => expect(f.text().replace(/\s/g, " ")).toContain("R$ 18,00"));
    expect(f.quote.mock.calls.length).toBeGreaterThanOrEqual(2);
    pending.resolve("applied");
    await Promise.resolve();
    expect(f.text()).not.toContain("Cashback aplicado ao pedido.");
    expect(f.button("Usar cashback")).toBeDefined();
    expect(f.ui.has("corner_bottom_right")).toBe(false);
  });
});
