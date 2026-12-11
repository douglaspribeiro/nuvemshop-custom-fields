import { readFileSync } from "node:fs";
import { expect, it, vi } from "vitest";

const script = readFileSync(new URL("../../../resources/static/assets/nuvemshop-admin-nexo.js", import.meta.url), "utf8");
const origin = "https://nc-stag.wzhub.pro";

async function openEmbeddedPage({
    mode = "page", app, redirect = "/admin",
}: { mode?: string; app?: string; redirect?: string } = {}) {
    const handlers = new Map<string, (event: { source: unknown; data: unknown }) => void>();
    const parent = { postMessage: vi.fn() };
    const location = { origin, assign: vi.fn(), replace: vi.fn() };
    const window = {
        parent, location, setTimeout, clearTimeout,
        addEventListener: (name: string, handler: (event: { source: unknown; data: unknown }) => void) => handlers.set(name, handler),
    };
    const document = { currentScript: { dataset: { clientId: "test", mode, app } }, querySelector: () => null };
    const fetch = vi.fn(async () => ({ ok: true, json: async () => ({ redirect }) }));
    new Function("window", "document", "fetch", script)(window, document, fetch);
    const send = (type: string, payload?: object) => handlers.get("message")!({ source: parent, data: { type, payload } });
    send("app/connected");
    await Promise.resolve();
    const navigate = (path: string, replace = false) => send("app/navigate/sync", { path, replace });
    const authenticate = async () => {
        send("app/auth/sessionToken", { token: "fixture" });
        await vi.waitFor(() => expect(location.replace).toHaveBeenCalledTimes(1));
    };
    return { parent, location, navigate, fetch, authenticate, handlers };
}

it("leaves page navigation and history to the browser after an internal link or form redirect", async () => {
    const { parent, location, navigate, handlers } = await openEmbeddedPage();

    navigate("/admin/products");
    navigate("/admin/products/123/fields?variantId=456", true);
    handlers.get("popstate")?.({ source: undefined, data: undefined });
    await new Promise(resolve => setImmediate(resolve));
    navigate("/admin", true);

    expect(parent.postMessage.mock.calls.map(([message]) => message.type)).toEqual([
        "app/connected", "app/ready",
    ]);
    expect(location.assign).not.toHaveBeenCalled();
    expect(location.replace).not.toHaveBeenCalled();
});

it("uses the first valid entry route only after signing in", async () => {
    const { navigate, location, authenticate } = await openEmbeddedPage({ mode: "bootstrap" });

    navigate("https://another.example/admin/products");
    navigate("/admin/embedded");
    navigate("/admin/products/123/fields?variantId=456#fields");
    navigate("/admin");
    expect(location.replace).not.toHaveBeenCalled();

    await authenticate();
    navigate("/admin/templates");
    expect(location.replace).toHaveBeenCalledWith("/admin/products/123/fields?variantId=456#fields");
    expect(location.replace).toHaveBeenCalledTimes(1);
});

it("prioritizes the administrator link resolved by the server", async () => {
    const redirect = "/admin/buyer-uploads?orderId=300";
    const { navigate, location, authenticate } = await openEmbeddedPage({ mode: "bootstrap", redirect });

    navigate("/admin/products");
    await authenticate();
    expect(location.replace).toHaveBeenCalledWith(redirect);
});

it("opens the server default when the parent sends no route", async () => {
    const { location, authenticate } = await openEmbeddedPage({ mode: "bootstrap" });
    await authenticate();
    expect(location.replace).toHaveBeenCalledWith("/admin");
});

it("opens Avise-me using its own session endpoint and panel", async () => {
    const redirect = "/avise-me/painel";
    const { fetch, location, navigate, authenticate } = await openEmbeddedPage({ mode: "bootstrap", app: "restock", redirect });

    navigate("/admin/products");
    await authenticate();
    expect(fetch).toHaveBeenCalledWith("/avise-me/sessao", expect.objectContaining({ method: "POST" }));
    expect(location.replace).toHaveBeenCalledWith(redirect);
});
