import type { NubeComponent, NubeSDK } from "@tiendanube/nube-sdk-types";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { App } from "./sdk";

function page(id = 1) {
    return {store: {id: 42}, location: {page: {type: "product", data: {product: {id}}}}};
}

const product = {
    campaignId: 5, productId: 2, name: "Caderno", image: "/images/caderno.webp",
    productPath: "/produtos/caderno", title: "Oferta", message: "Complete seu pedido",
    locale: "pt-BR", currency: "BRL", background: "#ffffff", foreground: "#111111",
    chooseVariant: true, nativeSelection: false,
    variants: [{id: 20, name: "P", price: "20.00", stock: 4}, {id: 21, name: "M", price: "29.00", stock: 1}],
};

function harness(hasSlot = true) {
    const listeners = new Map<string, (state: unknown) => void>();
    let state = page();
    let slot: NubeComponent | undefined;
    const sends = vi.fn((event: string, makePayload?: () => unknown) => [event, makePayload?.()]);
    const navigation = vi.fn();
    const api = {
        getBrowserAPIs: () => ({navigate: navigation}),
        send: sends, on: (name: string, listen: (state: unknown) => void) => listeners.set(name, listen),
        getState: () => state, api: {getAvailableSlots: () => ({
            getStatic: async () => hasSlot ? [{slotId: "before_product_detail_add_to_cart"}] : [],
        })},
        render: (_slot: string, tree: NubeComponent) => { slot = tree; },
        clearSlot: () => { slot = undefined; },
    };
    App(api as unknown as NubeSDK);
    return {
        sends, navigation, slot: () => slot,
        action: (type: string) => {
            const root = slot as {children: {children: Record<string, unknown>[]}[]} | undefined;
            return root?.children[0].children.find(child => child.type === type);
        },
        emit: (event: string, payload: object = {}) => listeners.get(event)?.({...state, ...payload}),
        navigate: (id: number) => {
            state = page(id);
            listeners.get("location:updated")?.(state);
        },
    };
}

async function flush() {
    for (let index = 0; index < 12; index++) await Promise.resolve();
}

function eventKinds() {
    return vi.mocked(fetch).mock.calls.filter(([, options]) => options?.method === "POST")
        .map(([, options]) => JSON.parse(String(options?.body)).kind);
}

function loaded(...offers: object[]) {
    return {ok: true, json: async () => offers};
}

beforeEach(() => {
    vi.stubGlobal("self", {__APP_DATA__: {id: "conversion-test"}});
    vi.stubGlobal("fetch", vi.fn(async () => loaded(product)));
});

afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
});

describe("VC-02 NubeSDK", () => {
    it("requests only the selected variant and confirms only the correlated cart line", async () => {
        const app = harness();
        await flush();
        const initial = app.action("button")!;
        expect(initial.disabled).toBe(true);
        (initial.onClick as Function)();
        expect(app.sends).not.toHaveBeenCalled();

        (app.action("select")!.onChange as Function)({value: "21"});
        const button = app.action("button")!;
        (button.onClick as Function)();
        (button.onClick as Function)();
        (app.action("select")!.onChange as Function)({value: "20"});
        expect(app.sends).toHaveBeenCalledTimes(1);
        const [, payload] = app.sends.mock.results[0].value as [string, {cart: {items: object[]}}];
        const item = payload.cart.items[0];
        expect(item).toMatchObject({product_id: 2, variant_id: 21, quantity: 1});
        app.emit("cart:add:success", {eventPayload: {...item, id: 10, properties: {}}});
        expect(app.action("button")?.disabled).toBe(true);
        expect(eventKinds()).toEqual(["IMPRESSION", "CLICK"]);
        app.emit("cart:update", {cart: {items: [{...item, id: 10}]}});
        expect(JSON.stringify(app.slot())).toContain("Complemento adicionado");
        app.emit("cart:add:success", {eventPayload: {...item, id: 10}});
        expect(eventKinds()).toEqual(["IMPRESSION", "CLICK", "CONFIRMED_ADD"]);
        (button.onClick as Function)();
        expect(app.sends).toHaveBeenCalledTimes(1);
    });

    it("keeps an uncorrelated failure or partial response uncertain and blocks a duplicate", async () => {
        vi.useFakeTimers();
        vi.mocked(fetch).mockResolvedValueOnce(loaded({...product, chooseVariant: false}) as Response);
        const app = harness();
        await flush();
        const add = app.action("button")!.onClick as Function;
        add();
        app.emit("cart:add:fail");
        app.emit("cart:update", {cart: {items: [{id: 10, product_id: 2, variant_id: 20, quantity: 1}]}});
        expect(JSON.stringify(app.slot())).not.toContain("Complemento adicionado");
        expect(eventKinds()).toEqual(["IMPRESSION", "CLICK"]);
        vi.advanceTimersByTime(10000);
        expect(JSON.stringify(app.slot())).toContain("Confira a sacola");
        add();
        expect(app.sends).toHaveBeenCalledTimes(1);
    });

    it("preserves native purchase when the slot is missing and falls back to the product page for native variants", async () => {
        const unsupported = harness(false);
        await flush();
        expect(fetch).not.toHaveBeenCalled();
        expect(unsupported.slot()).toBeUndefined();
        vi.mocked(fetch).mockResolvedValueOnce(loaded({...product, nativeSelection: true}) as Response);
        const native = harness();
        await flush();
        (native.action("button")?.onClick as Function)();
        expect(native.navigation).toHaveBeenCalledExactlyOnceWith(product.productPath);
        expect(eventKinds()).toEqual(["IMPRESSION", "CLICK"]);
        expect(native.action("select")).toBeUndefined();
        expect(native.sends).not.toHaveBeenCalled();
    });

    it("ignores a stale catalog response after navigation", async () => {
        let resolve!: (response: Response) => void;
        vi.mocked(fetch).mockImplementationOnce(() => new Promise(done => { resolve = done; }))
            .mockResolvedValueOnce(loaded() as Response);
        const app = harness();
        await flush();
        app.navigate(3);
        await flush();
        resolve(loaded(product) as Response);
        await flush();
        expect(app.slot()).toBeUndefined();
    });
});

it("revalidates the same product on page load and ignores a stale click after losing access", async () => {
    let access = true;
    vi.mocked(fetch).mockImplementation(async (_url, options) =>
        (options?.method === "POST" ? {ok: false} : access ? loaded({...product, chooseVariant: false}) : loaded()) as Response);
    const app = harness();
    await flush();
    const oldAction = app.action("button")!.onClick as () => void;

    access = false;
    app.emit("page:loaded");
    await flush();
    oldAction();
    expect(app.slot()).toBeUndefined();
    expect(app.sends).not.toHaveBeenCalled();
});

it("expires a loaded offer on the open product even before refreshing the catalog", async () => {
    vi.useFakeTimers({toFake: ["performance", "setTimeout", "clearTimeout"]});
    vi.mocked(fetch).mockImplementation(async (_url, options) =>
        (options?.method === "POST" ? {ok: false} : {
            ...loaded({...product, chooseVariant: false}),
            headers: new Headers({"X-Conversion-Access-Ms": "500"}),
        }) as Response);
    const app = harness();
    await flush();
    const oldAction = app.action("button")!.onClick as () => void;

    await vi.advanceTimersByTimeAsync(499);
    expect(app.slot()).toBeDefined();
    await vi.advanceTimersByTimeAsync(1);
    oldAction();
    expect(app.slot()).toBeUndefined();
    expect(app.sends).not.toHaveBeenCalled();
    expect(vi.mocked(fetch).mock.calls.filter(([, options]) => options?.method !== "POST")).toHaveLength(1);
});

it("keeps native navigation and eligible additions available when the measurement POST fails", async () => {
    vi.mocked(fetch).mockImplementation(async (_url, options) => {
        if (options?.method === "POST") throw new TypeError("Telemetry unavailable");
        return loaded({...product, chooseVariant: false}, {...product, campaignId: 6, nativeSelection: true}) as Response;
    });
    const app = harness();
    await flush();
    (app.action("button")!.onClick as () => void)();
    expect(app.sends).toHaveBeenCalledWith("cart:add", expect.any(Function));
    app.navigate(2);
    await flush();
    const native = (app.slot() as {children: {children: Record<string, unknown>[]}[]})
        .children[1].children.find(child => child.type === "button");
    (native!.onClick as () => void)();
    expect(app.navigation).toHaveBeenCalledExactlyOnceWith(product.productPath);
    app.emit("cart:add:success", {eventPayload: {id: 0}});
});

it("clears the visible offer if a refresh returns with its conservative deadline already passed", async () => {
    vi.useFakeTimers({toFake: ["performance", "setTimeout", "clearTimeout"]});
    const payload = (ms: string) => ({
        ...loaded({...product, chooseVariant: false}), headers: new Headers({"X-Conversion-Access-Ms": ms}),
    } as unknown as Response);
    let reads = 0;
    vi.mocked(fetch).mockImplementation(async (_url, options) => {
        if (options?.method === "POST") return {ok: true} as Response;
        if (++reads === 1) return payload("15500");
        await new Promise(resolve => setTimeout(resolve, 300));
        return payload("200");
    });
    const app = harness();
    await flush();
    const oldAction = app.action("button")!.onClick as () => void;
    await vi.advanceTimersByTimeAsync(15_300);
    expect(reads).toBe(2);
    expect(app.slot()).toBeUndefined();
    await vi.advanceTimersByTimeAsync(201);
    oldAction();
    expect(app.sends).not.toHaveBeenCalled();
    expect(app.slot()).toBeUndefined();
});
