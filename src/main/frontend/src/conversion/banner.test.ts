import type {NubeComponent, NubeSDK, NubeSDKState} from "@tiendanube/nube-sdk-types";
import {afterEach, beforeEach, expect, it, vi} from "vitest";
import {createBanner} from "./banner";

const SLOT = "after_product_detail_add_to_cart";
const initialTime = Date.parse("2030-01-01T15:00:00Z");
const banner = {
    id: 7, title: "Faixa", message: "Oferta por tempo limitado", background: "#ffffff", foreground: "#111111",
    endsAt: new Date(initialTime + 1_500).toISOString(), linkUrl: "https://shop.example/regras",
    linkLabel: "Ver regras", countdown: true, shippingCondition: null as string | null,
};

const ok = (active: object | null = banner, nextStartsAt: string | null = null) => ({
    ok: true, json: async () => ({
        active, nextStartsAt, serverNow: new Date(initialTime + performance.now()).toISOString(),
        zone: "America/Sao_Paulo",
    }),
});

function app(hasSlot = true, language = "pt") {
    const page = {store: {language}} as NubeSDKState;
    const render = vi.fn<(slot: string, tree: NubeComponent) => void>();
    const clearSlot = vi.fn();
    const send = vi.fn();
    const sync = createBanner({
        render, clearSlot, send,
        api: {getAvailableSlots: () => ({getStatic: async () => hasSlot ? [{slotId: SLOT}] : []})},
    } as unknown as NubeSDK);
    return {open: (key = "42:1") => sync(key, page), leave: () => sync("", page), render, clearSlot, send};
}

const queries = () => vi.mocked(fetch).mock.calls.filter(([, options]) => options?.method !== "POST");

beforeEach(() => {
    vi.useFakeTimers({toFake: ["Date", "performance", "setTimeout", "clearTimeout"]});
    vi.stubGlobal("self", {__APP_DATA__: {id: "conversion-test"}});
    vi.stubGlobal("fetch", vi.fn(async () => ok()));
});

afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
});

it("renders one accessible link in the confirmed slot and expires against server time despite clock changes", async () => {
    const widget = app();
    await widget.open();
    expect(widget.render).toHaveBeenCalledTimes(1);
    const [slot, tree] = widget.render.mock.calls[0];
    expect(slot).toBe(SLOT);
    expect(tree).toMatchObject({
        id: "wzhub-conversion-banner",
        style: {width: "100%", overflowWrap: "anywhere"},
        children: expect.arrayContaining([expect.objectContaining({type: "link", href: expect.stringContaining("/banner-links/7/")})]),
    });
    expect(JSON.stringify(tree)).toContain("1 minuto");
    expect(JSON.stringify(tree)).not.toContain("Frete grátis");
    expect(widget.send).not.toHaveBeenCalled();

    vi.setSystemTime(new Date("2012-01-01"));
    await vi.advanceTimersByTimeAsync(1499);
    expect(widget.clearSlot).not.toHaveBeenCalled();
    vi.setSystemTime(new Date("2090-01-01"));
    await vi.advanceTimersByTimeAsync(1);
    expect(widget.clearSlot).toHaveBeenCalledExactlyOnceWith(SLOT);
    await widget.leave();
});

it("keeps a short campaign visible when the server samples time after a slow outgoing request", async () => {
    vi.mocked(fetch).mockImplementationOnce(async () => {
        await new Promise(resolve => setTimeout(resolve, 1_000));
        const response = ok();
        return {...response, json: async () => {
            const window = await response.json();
            await new Promise(resolve => setTimeout(resolve, 100));
            return window;
        }} as Response;
    });
    const widget = app();
    const opened = widget.open();
    await vi.advanceTimersByTimeAsync(1_100);
    await opened;

    expect(queries()).toHaveLength(2);
    expect(widget.render).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(399);
    expect(widget.clearSlot).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(widget.clearSlot).toHaveBeenCalledExactlyOnceWith(SLOT);
    await widget.leave();
});

it("does not show a stale active response that arrives after expiry", async () => {
    vi.mocked(fetch).mockImplementationOnce(async () => {
        await new Promise(resolve => setTimeout(resolve, 1_000));
        const sampled = await ok().json();
        await new Promise(resolve => setTimeout(resolve, 700));
        return {ok: true, json: async () => sampled} as Response;
    }).mockImplementationOnce(async () => ok(null) as unknown as Response);
    const widget = app();
    const opened = widget.open();
    await vi.advanceTimersByTimeAsync(1_700);
    await opened;

    expect(queries()).toHaveLength(2);
    expect(widget.render).not.toHaveBeenCalled();
    expect(widget.send).not.toHaveBeenCalled();
    await widget.leave();
});

it("leaves the native button available when both samples still straddle expiry", async () => {
    const uncertain = async (outgoing: number, incoming: number) => {
        await new Promise(resolve => setTimeout(resolve, outgoing));
        const sampled = await ok({...banner, endsAt: new Date(initialTime + 275).toISOString()}).json();
        await new Promise(resolve => setTimeout(resolve, incoming));
        return {ok: true, json: async () => sampled} as Response;
    };
    vi.mocked(fetch).mockImplementationOnce(() => uncertain(100, 80)).mockImplementationOnce(() => uncertain(40, 50));
    const widget = app();
    const opened = widget.open();
    await vi.advanceTimersByTimeAsync(270);
    await opened;
    expect(queries()).toHaveLength(2);
    expect(widget.render).not.toHaveBeenCalled();
    expect(widget.send).not.toHaveBeenCalled();
    await widget.leave();
});

it("waits for the published window and shows the declared shipping condition in Spanish", async () => {
    const fetch = vi.mocked(globalThis.fetch);
    fetch.mockResolvedValueOnce(ok(null, new Date(initialTime + 500).toISOString()) as unknown as Response)
        .mockResolvedValueOnce(ok({...banner, shippingCondition: "Desde $1.000", linkUrl: "javascript:alert(1)"}) as unknown as Response);
    const widget = app(true, "es");
    await widget.open();
    expect(widget.render).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(500);
    expect(widget.render).toHaveBeenCalledTimes(1);
    const tree = JSON.stringify(widget.render.mock.calls[0][1]);
    expect(tree).toContain("Envío gratis · Desde $1.000");
    expect(tree).not.toContain("javascript:");
    await widget.leave();
});

it("does not request a banner for a theme without the slot", async () => {
    const widget = app(false);
    await widget.open();
    expect(fetch).not.toHaveBeenCalled();
    expect(widget.clearSlot).not.toHaveBeenCalled();
    expect(widget.render).not.toHaveBeenCalled();
    expect(widget.send).not.toHaveBeenCalled();
});

it("clears the banner on request failure, leaves checkout actions alone and recovers on refresh", async () => {
    const later = {...banner, endsAt: new Date(initialTime + 90_000).toISOString(), countdown: false};
    const loadSample = vi.fn().mockResolvedValueOnce(ok(later))
        .mockResolvedValueOnce({ok: false}).mockResolvedValueOnce(ok(later));
    vi.mocked(globalThis.fetch).mockImplementation(async (_url, options) =>
        options?.method === "POST" ? {ok: true} as Response : loadSample());
    const widget = app();
    await widget.open();
    await vi.advanceTimersByTimeAsync(15_000);
    expect(widget.clearSlot).toHaveBeenCalledExactlyOnceWith(SLOT);
    expect(widget.send).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(15_000);
    expect(widget.render).toHaveBeenCalledTimes(2);
    await widget.leave();
});

it("does not duplicate the same offer on repeated page events or show a late result from a previous product", async () => {
    let reply!: (value: Response) => void;
    vi.mocked(fetch).mockImplementationOnce(() => new Promise(resolve => { reply = resolve; }))
        .mockImplementationOnce(async () => ok(null) as unknown as Response);
    const widget = app();
    const old = widget.open();
    await Promise.resolve();
    await widget.open("42:2");
    await widget.open("42:2");
    reply(ok() as unknown as Response);
    await old;
    expect(queries()).toHaveLength(2);
    expect(widget.render).not.toHaveBeenCalled();
    await widget.leave();
});

it("uses a stable click link per campaign view and reports one impression", async () => {
    const widget = app();
    await widget.open();
    const tree = widget.render.mock.calls[0][1] as {children: {type: string; href?: string}[]};
    const link = tree.children.find(child => child.type === "link")!;
    expect(new URL(link.href!).pathname).toMatch(/\/42\/conversion\/products\/1\/banner-links\/7\/[a-f0-9-]{36}$/);
    expect(link.href).not.toContain(banner.linkUrl);
    await widget.open();
    const kinds = vi.mocked(fetch).mock.calls.filter(([, options]) => options?.method === "POST")
        .map(([, options]) => JSON.parse(String(options?.body)).kind);
    expect(kinds).toEqual(["IMPRESSION"]);
    await widget.leave();
});
