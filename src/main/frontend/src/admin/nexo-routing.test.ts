import { readFileSync } from "node:fs";
import { expect, it, vi } from "vitest";

const script = readFileSync(new URL("../../../resources/static/assets/nuvemshop-admin-nexo.js", import.meta.url), "utf8");
const origin = "https://nc-stag.wzhub.pro";

async function openEmbeddedPage(path: string, referrer: string, rememberedPath?: string) {
    const handlers = new Map<string, (event: { source: unknown; data: unknown }) => void>();
    const parent = { postMessage: vi.fn() };
    const location = { origin, pathname: path, search: "", hash: "", assign: vi.fn(), replace: vi.fn() };
    const window = {
        parent, location, setTimeout, clearTimeout,
        sessionStorage: { getItem: () => rememberedPath, setItem: vi.fn() },
        addEventListener: (name: string, handler: (event: { source: unknown; data: unknown }) => void) => handlers.set(name, handler),
    };
    const document = { referrer, currentScript: { dataset: { clientId: "test" } }, querySelector: () => null };
    new Function("window", "document", script)(window, document);
    const send = (type: string, payload?: object) => handlers.get("message")!({ source: parent, data: { type, payload } });
    send("app/connected");
    await Promise.resolve();
    const navigate = (path: string, replace = false) => send("app/navigate/sync", { path, replace });
    return { parent, location, navigate };
}

it("preserves the product list when the Admin initially echoes the previous page", async () => {
    const { parent, location, navigate } = await openEmbeddedPage("/admin/products", origin + "/admin");
    expect(parent.postMessage).toHaveBeenCalledWith({ type: "app/navigate/sync", payload: { pathname: "/admin/products" } }, "*");
    navigate("/admin");
    expect(location.assign).not.toHaveBeenCalled();
    navigate("/admin/products", true);
    expect(location.replace).not.toHaveBeenCalled();
    const clock = vi.spyOn(Date, "now").mockReturnValue(Date.now() + 2000);
    try {
        navigate("/admin", true);
        expect(location.replace).toHaveBeenCalledWith("/admin");
    } finally {
        clock.mockRestore();
    }
});

it("keeps the editor open when products is echoed after confirmation and Referer is absent", async () => {
    const { parent, location, navigate } = await openEmbeddedPage("/admin/products/123/fields", "", "/admin/products?page=2");
    expect(parent.postMessage.mock.calls.map(([message]) => message.type)).toEqual([
        "app/connected", "app/navigate/sync", "app/ready",
    ]);
    navigate("/admin/products/123/fields", true);
    navigate("/admin/products", true);
    navigate("/admin/products?page=2", false);
    expect(location.assign).not.toHaveBeenCalled();
    expect(location.replace).not.toHaveBeenCalled();
    navigate("/admin/templates", false);
    expect(location.assign).toHaveBeenCalledWith("/admin/templates");
});

it("honors the initial destination from the Admin on a fresh entry", async () => {
    const { location, navigate } = await openEmbeddedPage("/admin", "https://shop.example.com/admin/apps");
    navigate("/admin/products/123/fields");
    expect(location.assign).toHaveBeenCalledWith("/admin/products/123/fields");
});
