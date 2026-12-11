// @vitest-environment jsdom
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { SDK_MARKER } from "./catalog";

beforeEach(() => {
    vi.resetModules();
    vi.useFakeTimers();
    document.body.innerHTML = `<form id="product_form" action="/comprar/">
        <input name="add_to_cart" value="10"><input name="quantity" value="1"><button>Comprar</button>
    </form>`;
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue({
        ok: true,
        json: async () => ({locale: "pt-BR", currency: "BRL", items: [
            {productId: 20, variantId: 21, singleVariant: true, label: "Passante", price: "12.00"},
        ]}),
    }));
});

afterEach(() => {
    vi.unstubAllGlobals();
    vi.useRealTimers();
    document.body.replaceChildren();
});

async function boot() {
    const add = vi.fn((form: HTMLFormElement, _ready, _pending, _error, _stay, success: () => void) => {
        expect(new FormData(form).has("properties[Grupo de complementos]")).toBe(true);
        success();
    });
    vi.stubGlobal("LS", {store: {id: 50}, addToCartEnhanced: add});
    vi.stubGlobal("jQueryNuvem", (form: HTMLFormElement) => form);
    await import("./legacy");
    await vi.advanceTimersByTimeAsync(2600);
    return add;
}

it("adds the parent and one selected extra in order", async () => {
    const add = await boot();
    document.querySelector<HTMLInputElement>("#complementos-produto-legado input[type=checkbox]")!.checked = true;
    document.querySelector("form")!.dispatchEvent(new Event("submit", {cancelable: true}));
    await vi.advanceTimersByTimeAsync(0);
    const products = add.mock.calls.map(([form]) => new FormData(form).get("add_to_cart"));
    expect(products).toEqual(["10", "20"]);
});

it("removes the fallback when the SDK renders and does not handle the submission", async () => {
    const add = await boot();
    expect(document.getElementById("complementos-produto-legado")).not.toBeNull();
    const sdk = document.createElement("div");
    sdk.id = SDK_MARKER;
    document.body.append(sdk);
    await vi.advanceTimersByTimeAsync(0);
    expect(document.getElementById("complementos-produto-legado")).toBeNull();
    const submit = new Event("submit", {cancelable: true});
    document.querySelector("form")!.dispatchEvent(submit);
    expect(submit.defaultPrevented).toBe(false);
    expect(add).not.toHaveBeenCalled();
});
