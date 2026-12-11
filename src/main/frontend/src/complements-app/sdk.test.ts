import type { NubeSDK, NubeSDKState } from "@tiendanube/nube-sdk-types";
import { afterEach, expect, it, vi } from "vitest";
import { App } from "./sdk";
import { GROUP_PROPERTY, SDK_MARKER } from "./catalog";

afterEach(() => {
    vi.unstubAllGlobals();
    vi.useRealTimers();
});

it("leaves unselected items native and adds a selected extra once after the parent is confirmed", async () => {
    vi.useFakeTimers();
    vi.stubGlobal("self", {__APP_DATA__: {id: "complements-test"}});
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue({
        ok: true,
        json: async () => ({locale: "pt-BR", currency: "BRL", items: [
            {productId: 20, variantId: 21, label: "Passante", price: "12.00", stock: 3},
        ]}),
    }));
    const events = new Map<string, (state: NubeSDKState) => void>();
    const sent: {name: string; payload: any}[] = [];
    const base = {store: {id: 50}, location: {page: {type: "product", data: {product: {id: 10}}}}};
    const render = vi.fn();
    App({
        getState: () => base,
        on: (name: string, listener: (state: NubeSDKState) => void) => events.set(name, listener),
        send: (name: string, payload?: () => unknown) => sent.push({name, payload: payload?.()}),
        render,
        clearSlot: vi.fn(),
    } as unknown as NubeSDK);
    await vi.advanceTimersByTimeAsync(0);
    const component = render.mock.lastCall?.[1];
    expect(component.id).toBe(SDK_MARKER);
    const mutation = (requestId: string, product: number, variant: number, quantity: number) =>
        events.get("cart:before_update")!({eventPayload: {action: "ADD", request_id: requestId,
            item: {product_id: product, variant_id: variant, previous_quantity: 2, new_quantity: 2 + quantity}}} as unknown as NubeSDKState);
    const adds = () => sent.filter(event => event.name === "cart:add").map(event => event.payload.cart.items[0]);

    mutation("native", 10, 11, 1);
    expect(sent[sent.length - 1]?.payload.eventPayload.proceed).toBe(true);
    expect(adds()).toHaveLength(0);

    component.children[1].children[0].onChange();
    mutation("selected", 10, 11, 1);
    expect(adds()).toHaveLength(1);
    const parent = adds()[0];
    expect(parent).toMatchObject({product_id: 10, variant_id: 11, quantity: 1});
    mutation("own-parent", 10, 11, 1);
    expect(sent[sent.length - 1]?.payload.eventPayload.proceed).toBe(true);
    mutation("repeat", 10, 11, 1);
    expect(sent[sent.length - 1]?.payload.eventPayload.proceed).toBe(false);
    const confirm = (item: unknown) =>
        events.get("cart:add:success")!({eventPayload: item} as NubeSDKState);
    confirm({...parent, properties: {}});
    await vi.advanceTimersByTimeAsync(0);
    expect(adds()).toHaveLength(1);
    confirm(parent);
    confirm(parent);
    await vi.advanceTimersByTimeAsync(0);
    expect(adds()).toHaveLength(2);
    const extra = adds()[1];
    expect(extra).toMatchObject({product_id: 20, variant_id: 21, quantity: 1,
        properties: {[GROUP_PROPERTY]: parent.properties[GROUP_PROPERTY]}});
    confirm(extra);
    expect(sent[sent.length - 1]?.name).toBe("cart:open");
});
