import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { NubeSDK, NubeSDKState } from "@tiendanube/nube-sdk-types";
import { DISABLED } from "../shared/config";

type Node = { disabled?: boolean; type?: string; name?: string; label?: string; children?: Node[]; onClick?: () => void; ariaLabel?: string; onChange?: (event: { value: string }) => void; options?: {label: string; value: string; disabled?: boolean}[]; value?: string };

describe("SDK storefront without a legacy script", () => {
    type PreviewNode = Node & {
        id?: string;
        src?: string;
        onMessage?: (event: { value: unknown }) => Promise<void>;
    };

	let state: NubeSDKState;
	let listeners: Map<string, (state: NubeSDKState) => void | Promise<void>>;
	let render: ReturnType<typeof vi.fn>;
	let send: ReturnType<typeof vi.fn>;
	let nube: NubeSDK;
	beforeEach(() => {
		vi.resetModules();
		vi.useFakeTimers();
		// The actual SDK UI factories use this Worker global to generate IDs.
		vi.stubGlobal("self", { __APP_DATA__: { id: "test-storefront" } });
		vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ ok: true, json: async () => ({
			...DISABLED, enabled: true,
			fields: [{ label: "Nome", propertyName: "Nome", fieldType: "TEXT", required: true,
				maxLength: 30, placeholder: null, validationPattern: null, options: [] }],
		}) }));
		state = { store: { id: 7278258, theme: "patagonia" }, cart: { items: [] },
			location: { page: { type: "product", data: { product: { id: 341531127, variants: [{ id: 101 }] } } } },
		} as unknown as NubeSDKState;
		listeners = new Map();
		render = vi.fn(); send = vi.fn();
		nube = { getState: () => state, render, send, clearSlot: vi.fn(),
			on: (event: string, callback: (state: NubeSDKState) => void) => listeners.set(event, callback),
		} as unknown as NubeSDK;
	});
	afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); });

	async function boot() {
		const { App } = await import("./main");
		App(nube);
		await vi.waitFor(() => expect(render).toHaveBeenCalled());
		expect(send.mock.calls[0][0]).toBe("config:set");
		expect(send.mock.calls[0][1]()).toEqual({ config: { handle_cart_before_update: true } });
		send.mockClear();
	}
    it("shows the paused notice without adding fields or blocking native purchase", async () => {
        vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ok:true,json:async()=>({...DISABLED,paused:true,locale:"pt-BR"})}));
        await boot();
        const tree=render.mock.calls[render.mock.calls.length-1][1];
        expect(JSON.stringify(tree)).toContain("diretamente à loja");
        expect(JSON.stringify(tree)).not.toContain('"type":"field"');
        listeners.get("cart:before_update")?.({...state,cart:{...state.cart,items:[]}} as NubeSDKState);
        expect(send.mock.calls.some(([event])=>event==="cart:add")).toBe(false);
    });

	function field(node: Node): Node | undefined {
		if (node.type === "field" || node.type === "select" || node.type === "check") return node;
		for (const child of [node.children ?? []].flat()) {
			const found = field(child);
			if (found) return found;
		}
	}
	function add(requestId = "native", variant: number | null = 101) {
		return listeners.get("cart:before_update")!({ ...state, eventPayload: { request_id: requestId,
			action: "ADD", item: { product_id: 341531127, variant_id: variant,
				previous_quantity: 0, new_quantity: 2 } },
		} as unknown as NubeSDKState);
	}

    it("checks the current conditional policy on an open PDP and keeps the simple variant purchasable", async () => {
        state.store.theme = "idea";
        const page = state.location.page;
        if (page?.type !== "product") throw new Error("Missing test product");
        page.data.product.variants = [{id: 101}, {id: 102}] as typeof page.data.product.variants;
        const fetch = vi.mocked(globalThis.fetch);
        fetch.mockResolvedValue({ok: true, json: async () => ({...DISABLED, paused: true})} as Response);
        await boot();
        const answer = () => send.mock.calls.filter(([event]) => event === "cart:before_update:result").slice(-1)[0]?.[1]().eventPayload;
        await add("initial");
        expect(answer()).toMatchObject({request_id: "initial", proceed: true});
        fetch.mockResolvedValue({ok: true, json: async () => ({
            ...DISABLED, enabled: true, variantRestricted: true, variantIds: [101],
            fields: [
                {id: 40, label: "Personalizar", fieldType: "SELECT", options: ["Sim", "Não"]},
                {id: 41, label: "Nome", fieldType: "TEXT", options: [], required: true,
                    visibilityCondition: {sourceId: 40, option: "Sim"}},
            ],
        })} as Response);
        await add("conditional");
        expect(answer()).toMatchObject({request_id: "conditional", proceed: false, reason: "conditional_cart_requires_supported_path"});
        await add("simple", 102);
        expect(answer()).toMatchObject({request_id: "simple", proceed: true});
        expect(send.mock.calls.some(([event]) => event === "cart:add")).toBe(false);
    });

    it.each([true, false])("adds multiple complements after the main product is confirmed (full success: %s)", async fullSuccess => {
        const items = [
            {productId: 400, variantId: 201, label: "Passante", subtitle: "Um detalhe especial", price: "12.00", stock: 5,
                imageUrl: "https://store.test/passante.jpg", appearance: {backgroundColor: "#fff3f5", accentColor: "#b03450"}},
            {productId: 500, variantId: 301, label: "Marcador", price: "6.00", stock: 5, imageUrl: null},
            {productId: 600, variantId: 401, label: "Embalagem", price: "8.00", stock: 5, imageUrl: null},
        ];
        state.store.theme = "other";
        vi.stubGlobal("fetch", vi.fn(async (url: string) => ({ok: true, json: async () => url.endsWith("/complements")
            ? {locale: "pt-BR", currency: "BRL", items}
            : {...DISABLED, complements: true},
        })));
        await boot();

        function control(name: string, node = currentTree()): Node | undefined {
            if (node.name === name) return node;
            for (const child of node.children ?? []) {
                const match = control(name, child);
                if (match) return match;
            }
        }
        await vi.waitFor(() => expect(control("ncf-complement-201")).toBeDefined());
        expect(JSON.stringify(currentTree())).toContain("Um detalhe especial");
        expect(JSON.stringify(currentTree())).toContain("12,00 por unidade");
        expect(JSON.stringify(currentTree())).toContain("https://store.test/passante.jpg");
        expect(JSON.stringify(currentTree())).toContain("1px solid #b03450");
        expect(control("ncf-complement-201-quantity")).toBeUndefined();
        control("ncf-complement-201")!.onChange!({value: "true"});
        control("ncf-complement-201-quantity")!.onChange!({value: "3"});
        expect(JSON.stringify(currentTree())).toMatch(/Total do complemento: R\$\s36,00/);
        control("ncf-complement-301")!.onChange!({value: "true"});
        control("ncf-complement-401")!.onChange!({value: "true"});
        await Promise.all([add(), add("double-click")]);

        const sent = () => send.mock.calls.filter(([event]) => event === "cart:add")
            .map(([, build]) => build().cart.items[0]);
        const confirm = (item: object) => listeners.get("cart:add:success")!({...state, eventPayload: item} as NubeSDKState);
        expect(sent()).toHaveLength(1);
        const parent = sent()[0];
        expect(parent).toMatchObject({product_id: 341531127, variant_id: 101, quantity: 2});
        confirm({...parent, properties: {}});
        expect(sent()).toHaveLength(1);
        confirm(parent);
        expect(sent()).toHaveLength(1);
        await vi.advanceTimersByTimeAsync(1);
        const first = sent()[1];
        expect(first).toEqual({product_id: 400, variant_id: 201, quantity: 3, properties: parent.properties});
        if (!fullSuccess) {
            listeners.get("cart:add:fail")!({...state, eventPayload: null} as NubeSDKState);
            expect(sent()).toHaveLength(2);
            expect(JSON.stringify(currentTree())).toContain("Inclusão parcial");
            return;
        }
        // The storefront can report a partial event payload. The persisted cart line
        // confirms the same purchase even when cart:add:success omits the properties.
        confirm({product_id: first.product_id, variant_id: first.variant_id});
        await vi.advanceTimersByTimeAsync(1);
        expect(sent()).toHaveLength(2);
        state.cart.items = [parent, first];
        listeners.get("cart:update")!(state);
        await vi.advanceTimersByTimeAsync(1);
        expect(sent()).toHaveLength(2);
        state.cart.items = [parent, {...first, id: 91, properties: Object.entries(first.properties)
            .map(([name, value]) => ({ name, value }))}];
        listeners.get("cart:update")!(state);
        confirm(first);
        await vi.advanceTimersByTimeAsync(1);
        const second = sent()[2];
        expect(second).toEqual({product_id: 500, variant_id: 301, quantity: 1, properties: parent.properties});
        confirm(second);
        await vi.advanceTimersByTimeAsync(1);
        const third = sent()[3];
        expect(third).toEqual({product_id: 600, variant_id: 401, quantity: 1, properties: parent.properties});
        expect(send.mock.calls.some(([event]) => event === "cart:open")).toBe(false);
        confirm(third);
        expect(sent()).toHaveLength(4);
        expect(send.mock.calls.some(([event]) => event === "cart:open")).toBe(true);
    });

    it("adds two separately confirmed compositions for the same restricted variant", async () => {
        const confirmations: Record<string, unknown>[] = [];
        const references = ["NCF-FILE:00000000-0000-4000-8000-000000000001", "NCF-FILE:00000000-0000-4000-8000-000000000002"];
        const revision = "d".repeat(64);
        vi.stubGlobal("fetch", vi.fn(async (url: string, request?: RequestInit) => {
            if (url.endsWith("/buyer-uploads/composition")) {
                confirmations.push(JSON.parse(String(request?.body)));
                return {ok: true, json: async () => ({reference: references[confirmations.length - 1]})};
            }
            return {ok: true, json: async () => ({
                ...DISABLED, enabled: true, variantRestricted: true, variantIds: [101], livePreviewRevision: revision,
                fields: [{id: 14, label: "Nome", propertyName: "Nome", fieldType: "TEXT", options: []}],
                livePreview: {imageUrl: "https://cdn.example.test/base.jpg", fieldId: 14, left: 10, top: 20, width: 70, height: 40},
            })};
        }));
        await boot();
        const sent = () => send.mock.calls.filter(([event]) => event === "cart:add").map(([, build]) => build().cart.items[0]);
        field(currentTree())!.onChange!({value: "Ana"});
        await add("first");
        expect(sent()).toHaveLength(0);
        await vi.waitFor(() => expect(sent()).toHaveLength(1));
        state.cart.items = [sent()[0]];
        success(undefined);
        field(currentTree())!.onChange!({value: "Bia"});
        await add("second");
        await vi.waitFor(() => expect(sent()).toHaveLength(2));

        expect(confirmations).toEqual(["Ana", "Bia"].map(Nome => ({
            productId: 341531127, variantId: 101, revision, properties: {Nome},
        })));
        expect(sent().map(item => [item.variant_id, item.properties])).toEqual([
            [101, {Nome: "Ana", _ncf_composition_v1: references[0]}],
            [101, {Nome: "Bia", _ncf_composition_v1: references[1]}],
        ]);
    });

    it("updates only the preview slot while typing and sends the original cart properties", async () => {
        vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ok: true, json: async () => ({
            ...DISABLED, enabled: true,
            fields: [{id: 14, label: "Nome", propertyName: "Nome", fieldType: "TEXT", options: []}],
            livePreview: {imageUrl: "https://cdn.example.test/base.jpg", fieldId: 14, left: 10, top: 20, width: 70, height: 40},
        })}));
        await boot();
        const preview = () => {
            const updates = render.mock.calls.filter(([slot]) => slot === "after_product_detail_price");
            return JSON.stringify(updates[updates.length - 1]?.[1]);
        };
        expect(preview()).toContain("Preencha");
        const form = currentTree();
        render.mockClear();
        field(form)!.onChange!({value: "Ana"});
        expect(render.mock.calls.map(([slot]) => slot)).toEqual(["after_product_detail_price"]);
        expect(preview()).toContain("Ana");
        expect(preview()).toContain("20%");
        await action(form)!.onClick!();
        expect(send.mock.calls.find(([event]) => event === "cart:add")![1]().cart.items[0].properties).toEqual({Nome: "Ana"});
        listeners.get("location:updated")!({...state, location: {page: {type: "home"}}} as unknown as NubeSDKState);
        expect(nube.clearSlot).toHaveBeenCalledWith("after_product_detail_price");
    });

    it.each([
        {description: "an accent in the curve", value: "Jose\u0301", expected: "e\u0301", truncated: false, segmenter: true},
        {description: "an accent at the truncation boundary", value: "Jose\u0301!!", expected: "e\u0301", truncated: true, segmenter: true},
        {description: "a browser without grapheme segmentation", value: "Jose\u0301!!", expected: "Jose\u0301!!", truncated: false, segmenter: false},
    ])("preserves $description when switching faces and keeps the exact cart text", async ({value, expected, truncated, segmenter}) => {
        if (!segmenter) {
            vi.stubGlobal("Intl", Object.create(Intl, {Segmenter: {value: undefined}}));
        }
        const area = {fieldId: 14, left: 12, top: 20, width: 30, height: 45, font: "SERIF", color: "#813433",
            size: 10, alignment: "END", rotation: -15, curve: 25};
        vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ok: true, json: async () => ({
            ...DISABLED, enabled: true,
            fields: [{id: 14, label: "Nome", propertyName: "Nome", fieldType: "TEXT", options: []}],
            livePreviewFaces: [
                {name: "Frente", imageUrl: "https://cdn.example.test/front.jpg", areas: [{...area, curve: 0}]},
                {name: "Verso", imageUrl: "https://cdn.example.test/back.jpg", areas: [area]},
            ],
        })}));
        await boot();
        const form = currentTree();
        const previewTree = () => {
            const updates = render.mock.calls.filter(([slot]) => slot === "after_product_detail_price");
            return updates[updates.length - 1][1] as Node;
        };
        field(form)!.onChange!({value});
        expect(JSON.stringify(previewTree())).toContain("front.jpg");
        const select = field(previewTree())!;
        expect(select.options?.map(item => item.label)).toEqual(["Frente", "Verso"]);
        render.mockClear();
        select.onChange!({value: "1"});
        expect(render.mock.calls.map(([slot]) => slot)).toEqual(["after_product_detail_price"]);
        expect(JSON.stringify(previewTree())).toContain("back.jpg");
        expect(JSON.stringify(previewTree())).toContain("rotate(-15deg)");
        expect(JSON.stringify(previewTree())).toContain("serif");
        expect(JSON.stringify(previewTree())).toContain("#813433");
        const curved = JSON.stringify(previewTree());
        expect(curved).toContain(JSON.stringify(expected));
        expect(curved).not.toContain(JSON.stringify("\u0301"));
        expect(curved.includes(JSON.stringify("…"))).toBe(truncated);
        expect(curved).not.toContain("Preencha");
        field(previewTree())!.onChange!({value: "0"});
        expect(JSON.stringify(previewTree())).toContain(value);
        await action(form)!.onClick!();
        expect(send.mock.calls.find(([event]) => event === "cart:add")![1]().cart.items[0].properties).toEqual({Nome: value});
    });

    it("uses the configured percentages for curved glyph angles on a 2:1 face", async () => {
        const area = {fieldId: 14, left: 10, top: 20, width: 80, height: 60, font: "SANS", color: "#114488",
            size: 10, alignment: "CENTER", rotation: 13, curve: 25};
        vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ok: true, json: async () => ({
            ...DISABLED, enabled: true,
            fields: [{id: 14, label: "Nome", propertyName: "Nome", fieldType: "TEXT", options: []}],
            livePreviewFaces: [{name: "Frente", imageUrl: "https://cdn.example.test/front-1200x600.jpg", areas: [area]}],
        })}));
        await boot();
        field(currentTree())!.onChange!({value: "Jose\u0301"});
        const updates = render.mock.calls.filter(([slot]) => slot === "after_product_detail_price");
        const preview = JSON.stringify(updates[updates.length - 1]![1]);
        expect(preview).toContain("rotate(-59.98deg)");
        expect(preview).toContain("rotate(59.98deg)");
    });

    it("switches the face image by eligible variant and returns to the base image without clearing text", async () => {
        state.store.theme = "other";
        const page = state.location.page;
        if (page.type !== "product") throw new Error("expected product");
        page.data.product.variants.push({...page.data.product.variants[0], id: 102},
            {...page.data.product.variants[0], id: 103});
        state.location.url = "https://shop.example.test/product?variant=101";
        const area = {fieldId: 14, left: 10, top: 20, width: 70, height: 40, font: "SANS", color: "#ffffff",
            size: 7, alignment: "CENTER", rotation: 0, curve: 0};
        vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ok: true, json: async () => ({
            ...DISABLED, enabled: true, variantRestricted: true, variantIds: [101, 102],
            fields: [{id: 14, label: "Nome", propertyName: "Nome", fieldType: "TEXT", options: []}],
            livePreviewFaces: [{name: "Frente", imageUrl: "https://cdn.example.test/base.jpg", areas: [area],
                variantImages: [{variantId: 101, imageUrl: "https://cdn.example.test/blue.jpg"},
                    {variantId: 102, imageUrl: "javascript:invalid()"}]}],
        })}));
        await boot();
        field(currentTree())!.onChange!({value: "Ana"});
        const preview = () => {
            const updates = render.mock.calls.filter(([slot]) => slot === "after_product_detail_price");
            return JSON.stringify(updates[updates.length - 1]?.[1]);
        };
        const select = (variant_id: number, product_id = 341531127) => listeners.get("product:variant_selected")!({
            ...state, eventPayload: {variant_id, product_id},
        } as unknown as NubeSDKState);
        expect(preview()).toContain("blue.jpg");
        select(102);
        expect(preview()).toContain("base.jpg");
        expect(preview()).toContain("Ana");
        select(101, 42);
        expect(preview()).toContain("base.jpg");
        select(101);
        expect(preview()).toContain("blue.jpg");
        expect(preview()).toContain("Ana");
        select(103);
        expect(nube.clearSlot).toHaveBeenCalledWith("after_product_detail_price");
    });

    it("keeps the standard form when the preview configuration is invalid", async () => {
        vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ok: true, json: async () => ({
            ...DISABLED, enabled: true,
            fields: [{id: 14, label: "Nome", propertyName: "Nome", fieldType: "TEXT", options: []}],
            livePreview: {imageUrl: "https://cdn.example.test/base.jpg", fieldId: 14, left: 90, top: 20, width: 70, height: 40},
        })}));
        await boot();
        expect(field(currentTree())?.name).toBe("Nome");
        expect(render.mock.calls.every(([slot]) => slot === "before_product_detail_add_to_cart")).toBe(true);
    });

    it("clips typed or pasted text at the configured limit", async () => {
        await boot();
        field(render.mock.calls[render.mock.calls.length - 1][1])!.onChange!({value:"A".repeat(31)});
        expect(field(render.mock.calls[render.mock.calls.length - 1][1])!.value).toBe("A".repeat(30));
    });

    function action(node: Node): Node | undefined {
        if(node.type === "button" && String(node.children).includes("Adicionar com personalização")) return node;
        for(const child of node.children ?? []) {const found=action(child);if(found)return found;}
    }
    function quantity(node: Node): Node | undefined {
        if(node.type === "numberfield")return node;
        for(const child of node.children ?? []) {const found=quantity(child);if(found)return found;}
    }
    function variantSelect(node: Node | Node[]): Node | undefined {
        if (Array.isArray(node)) {
            for (const child of node) { const found = variantSelect(child); if (found) return found; }
            return undefined;
        }
        if (node.type === "select" && node.name?.startsWith("ncf-variant-")) return node;
        for (const child of node.children ?? []) { const found = variantSelect(child as Node | Node[]); if (found) return found; }
    }
    it.each(["TEXT", "NUMBER", "TEXTAREA"])("keeps %s typing and quantity edits in the mounted form, including after validation", async fieldType => {
        vi.stubGlobal("fetch", vi.fn().mockResolvedValue({ok:true,json:async()=>({...DISABLED,enabled:true,
            fields:[{label:"Nome",propertyName:"Nome",fieldType,required:true,options:[]}],
        })}));
        await boot();
        await action(render.mock.calls.slice(-1)[0]![1])!.onClick!();
        const tree = render.mock.calls.slice(-1)[0]![1] as Node;
        function input(node: Node): Node | undefined {
            if (node.name === "Nome") return node;
            for (const child of node.children ?? []) { const found=input(child); if(found) return found; }
        }
        render.mockClear();
        for (const value of ["1", "12", "123"]) input(tree)!.onChange!({value});
        quantity(tree)!.onChange!({value:"12"});
        expect(render).not.toHaveBeenCalled();
        await action(tree)!.onClick!();
        expect(send.mock.calls.filter(([event])=>event==="cart:add").slice(-1)[0]![1]().cart.items[0])
            .toMatchObject({quantity:12,properties:{Nome:"123"}});
    });
    it("validates and sends through its own Patagonia button without a native gate event",async()=>{
        await boot();
        let tree=render.mock.calls[render.mock.calls.length-1][1] as Node;
        await action(tree)!.onClick!();
        expect(send.mock.calls.some(c=>c[0]==="cart:add")).toBe(false);
        tree=render.mock.calls[render.mock.calls.length-1][1];
        field(tree)!.onChange!({value:"Ana"});
        quantity(tree)!.onChange!({value:"3"});
        await action(tree)!.onClick!();
        const calls=send.mock.calls.filter(c=>c[0]==="cart:add");
        expect(calls).toHaveLength(1);
        expect(calls[0][1]().cart.items).toEqual([{product_id:341531127,variant_id:101,quantity:3,properties:{Nome:"Ana"}}]);
        expect(send.mock.calls.some(c=>c[0]==="cart:before_update:result")).toBe(false);
        await action(tree)!.onClick!();
        expect(send.mock.calls.filter(c=>c[0]==="cart:add")).toHaveLength(1);
    });
    it("rejects an unresolved variant or invalid quantity on its direct button",async()=>{
        await boot();
        let tree=render.mock.calls[render.mock.calls.length-1][1] as Node;
        field(tree)!.onChange!({value:"Ana"});quantity(tree)!.onChange!({value:"1.5"});await action(tree)!.onClick!();
        expect(send.mock.calls.some(c=>c[0]==="cart:add")).toBe(false);
        expect(JSON.stringify(render.mock.calls[render.mock.calls.length-1][1])).toContain("quantidade inteira");
    });
    it("does not expose the Patagonia direct action on other themes",async()=>{
        state.store.theme="other";await boot();
        expect(action(render.mock.calls[render.mock.calls.length-1][1])).toBeUndefined();
    });
    it("controls the Patagonia variant itself when the theme omits its selected-variant event", async () => {
        const page = state.location.page;
        if (page?.type === "product") page.data.product.variants = [
            {id: 101, position: 2, values: [{es: "Una"}, {es: "Flores"}]},
            {id: 102, position: 3, values: [{es: "Dos"}, {es: "Flores"}]},
        ] as typeof page.data.product.variants;
        if (page?.type === "product") page.data.product.attributes = [{es: "Mascotas"}, {es: "Diseño"}] as typeof page.data.product.attributes;
        await boot();
        let tree = currentTree();
        field(tree)!.onChange!({value: "Ana"});
        expect(JSON.stringify(tree)).toContain("ncf-variant-0");
        variantSelect(tree)!.onChange!({value: "Dos"});
        tree = currentTree();
        await action(tree)!.onClick!();
        expect(send.mock.calls.find(c => c[0] === "cart:add")![1]().cart.items[0]).toMatchObject({variant_id: 102, properties: {Nome: "Ana"}});
    });

    it.each(["idea", "patagonia"])("limits the conditional cart guard to the requested variant on %s", async theme => {
        const fields = [
            {id: 10, label: "Personalizar", fieldType: "SELECT", options: ["Sim", "Não"]},
            {id: 11, label: "Nome", fieldType: "TEXT", required: true, options: [],
                visibilityCondition: {sourceId: 10, option: "Sim"}},
        ];
        const product = {id: 341531127, variants: [{id: 101}, {id: 102}]};
        state = {...state, store: {...state.store, theme}, location: {
            url: "https://store.test/produtos/caneca/?variant=101",
            page: {type: "product", data: {product}},
        }} as unknown as NubeSDKState;
        vi.mocked(fetch).mockResolvedValue({ok: true, json: async () => ({
            ...DISABLED, enabled: true, variantRestricted: true, variantIds: [101], variantFields: {101: fields},
        })} as Response);
        await boot();

        await add("plain", 102);
        await add("conditional", 101);
        await add("unknown", 999);
        await add("unspecified", null);

        expect(send.mock.calls.filter(([event]) => event === "cart:before_update:result")
            .map(([, payload]) => payload().eventPayload)).toEqual([
            {request_id: "plain", proceed: true, reason: undefined},
            {request_id: "conditional", proceed: false, reason: "conditional_cart_requires_supported_path"},
            {request_id: "unknown", proceed: false, reason: "conditional_cart_requires_supported_path"},
            {request_id: "unspecified", proceed: false, reason: "conditional_cart_requires_supported_path"},
        ]);
        expect(send.mock.calls.some(([event]) => event === "cart:add")).toBe(false);
    });

    it("rejects coincident conditional adds and retains the latest draft after a late confirmation", async () => {
        const fields = [
            {id: 10, label: "Personalizar", propertyName: "Personalizar", fieldType: "SELECT", required: true, options: ["Sí", "sí", "No"]},
            {id: 11, label: "Nome", propertyName: "Nome", fieldType: "TEXT", required: true, options: [],
                visibilityCondition: {sourceId: 10, option: "Sí"}},
        ];
        vi.mocked(fetch).mockResolvedValue({ok: true, json: async () => ({
            ...DISABLED, enabled: true, variantRestricted: true, variantIds: [101], fields,
        })} as Response);
        await boot();
        function named(node: Node, name: string): Node | undefined {
            if (node.name === name) return node;
            for (const child of node.children ?? []) {
                const match = named(child, name);
                if (match) return match;
            }
        }
        const select = (value: string) => named(currentTree(), "Personalizar")!.onChange!({value});
        const text = () => named(currentTree(), "Nome");
        select("sí");
        expect(text()).toBeUndefined();
        select("Sí");
        const oldEditor = text()!;
        oldEditor.onChange!({value: "Ana"});
        state.cart.items = [{product_id: 341531127, variant_id: 101, properties: {Personalizar: "Sí", Nome: "Bia"}}] as unknown as typeof state.cart.items;

        // Same product, variant and quantity. An apparent echo is no more trustworthy
        // than a duplicate native click.
        await action(currentTree())!.onClick!();
        await Promise.all([add("native-A"), add("native-B"), add("possible-echo")]);
        expect(send.mock.calls.filter(([event]) => event === "cart:add")).toHaveLength(0);
        expect(send.mock.calls.filter(([event]) => event === "cart:before_update:result").map(([, payload]) => payload().eventPayload))
            .toEqual(["native-A", "native-B", "possible-echo"].map(request_id => ({
                request_id, proceed: false, reason: "conditional_cart_requires_supported_path",
            })));
        expect(state.cart.items[0].properties).toEqual({Personalizar: "Sí", Nome: "Bia"});

        select("No");
        expect(text()).toBeUndefined();
        select("Sí");
        oldEditor.onChange!({value: "Stale"});
        expect(text()!.value).toBe("");
        text()!.onChange!({value: "Novo rascunho"});
        listeners.get("page:loaded")!(state);
        expect(text()!.value).toBe("Novo rascunho");
        success({Personalizar: "Sí", Nome: "Ana"});
        listeners.get("page:loaded")!(state);
        expect(text()!.value).toBe("Novo rascunho");
    });

    it("sends different personalization without modifying an existing cart line", async () => {
        await boot();
        state.cart.items = [{product_id:341531127,variant_id:101,properties:{Nome:"Ana"}}] as unknown as typeof state.cart.items;
        field(currentTree())!.onChange!({value:"Bia"});
        await action(currentTree())!.onClick!();
        expect(send.mock.calls.find(c => c[0] === "cart:add")![1]().cart.items[0]).toMatchObject({variant_id:101,properties:{Nome:"Bia"}});
        expect(state.cart.items[0].properties).toEqual({Nome:"Ana"});
    });
    function success(properties: unknown, variant = 101) {
        listeners.get("cart:add:success")!({...state, eventPayload: {
            product_id: 341531127, variant_id: variant, properties,
        }} as unknown as NubeSDKState);
    }
    function currentTree(): Node { return render.mock.calls[render.mock.calls.length - 1][1]; }
    it("preserves filled values after an unrelated native addition", async () => {
        await boot();
        field(currentTree())!.onChange!({value: "Ana"});
        success([]);
        await action(currentTree())!.onClick!();
        expect(send.mock.calls.find(c => c[0] === "cart:add")![1]().cart.items[0].properties).toEqual({Nome: "Ana"});
    });
    it("preserves the draft when the SDK acknowledgement omits properties", async () => {
        await boot();
        field(currentTree())!.onChange!({value: "Ana"});
        await action(currentTree())!.onClick!();
        success([]);
        send.mockClear();
        await action(currentTree())!.onClick!();
        expect(send.mock.calls.find(c => c[0] === "cart:add")![1]().cart.items[0].properties).toEqual({Nome: "Ana"});
    });
    it("preserves edits made during submission and clears only the confirmed draft", async () => {
        await boot();
        field(currentTree())!.onChange!({value: "Ana"});
        await action(currentTree())!.onClick!();
        field(currentTree())!.onChange!({value: "Bia"});
        success({Nome: "Ana"});
        send.mockClear();
        await action(currentTree())!.onClick!();
        expect(send.mock.calls.find(c => c[0] === "cart:add")![1]().cart.items[0].properties).toEqual({Nome: "Bia"});
        success([{name: "Nome", value: "Bia"}]);
        send.mockClear();
        await action(currentTree())!.onClick!();
        expect(send.mock.calls.some(c => c[0] === "cart:add")).toBe(false);
    });


    it("hides excluded variants, drops stale drafts and reopens empty required fields", async () => {
        const fields = [{id:14,label:"Nome",propertyName:"Nome",fieldType:"TEXT",required:true,maxLength:30,options:[]}];
        const livePreview = {imageUrl: "https://cdn.example.test/base.jpg", fieldId: 14, left: 10, top: 20, width: 70, height: 40};
        vi.mocked(fetch).mockResolvedValue({ok:true,json:async()=>({...DISABLED,enabled:true,variantRestricted:true,variantIds:[101],fields,livePreview})} as Response);
        await boot();
        const page = state.location.page;
        if (page?.type === "product") page.data.product.variants.push({id:999} as typeof page.data.product.variants[number]);
        const original = field(render.mock.calls[render.mock.calls.length - 1][1])!;
        expect(render).toHaveBeenCalledWith("after_product_detail_price", expect.anything());
        original.onChange!({value:"Ana"});
        listeners.get("product:variant_selected")!({...state,eventPayload:{variant_id:999}} as unknown as NubeSDKState);
        expect(nube.clearSlot).toHaveBeenCalledWith("after_product_detail_price");
        send.mockClear();await add("plain",999);
        expect(send.mock.calls[0][1]().eventPayload.proceed).toBe(true);
        expect(send.mock.calls.some(c=>c[0]==="cart:add")).toBe(false);
        listeners.get("product:variant_selected")!({...state,eventPayload:{variant_id:101}} as unknown as NubeSDKState);
        original.onChange!({value:"Stale callback"});
        send.mockClear();await add();
        expect(send.mock.calls[0][1]().eventPayload.proceed).toBe(false);
        field(render.mock.calls[render.mock.calls.length - 1][1])!.onChange!({value:"Bia"});
        send.mockClear();await add();
        expect(send.mock.calls.find(c=>c[0]==="cart:add")![1]().cart.items[0]).toMatchObject({variant_id:101,quantity:2,properties:{Nome:"Bia"}});
        if (page?.type === "product") page.data.product.variants = page.data.product.variants.filter(variant => variant.id !== 101);
        send.mockClear();await add("removed",101);
        expect(send.mock.calls[0][1]().eventPayload.proceed).toBe(true);
        expect(send.mock.calls.some(c=>c[0]==="cart:add")).toBe(false);
    });

    it("resolves a valid initial variant URL without guessing another combination", async () => {
        state.location.url="https://store.test/product?variant=102";
        const page=state.location.page;
        if(page?.type === "product") page.data.product.variants=[{id:101},{id:102}] as typeof page.data.product.variants;
        vi.mocked(fetch).mockResolvedValue({ok:true,json:async()=>({...DISABLED,enabled:true,variantRestricted:true,variantIds:[102],
            fields:[{label:"Nome",propertyName:"Nome",fieldType:"TEXT",required:true,maxLength:30,options:[]}]})} as Response);
        await boot();expect(field(render.mock.calls[render.mock.calls.length-1][1])?.name).toBe("Nome");
        field(render.mock.calls[render.mock.calls.length-1][1])!.onChange!({value:"Ana"});await add("url",102);
        expect(send.mock.calls.find(c=>c[0]==="cart:add")![1]().cart.items[0].variant_id).toBe(102);
    });

    it("blocks a conflicting personalization already in the same variant cart line", async () => {
        vi.mocked(fetch).mockResolvedValue({ok:true,json:async()=>({...DISABLED,enabled:true,variantRestricted:true,variantIds:[101],
            fields:[{label:"Nome",propertyName:"Nome",fieldType:"TEXT",required:true,maxLength:30,options:[]}]})} as Response);
        await boot();
        state.cart.items = [{product_id:341531127,variant_id:101,properties:{Nome:"Ana"}}] as unknown as typeof state.cart.items;
        field(render.mock.calls[render.mock.calls.length - 1][1])!.onChange!({value:"Bia"});
        await add();
        expect(send.mock.calls[0][1]().eventPayload).toMatchObject({proceed:false,reason:"personalization_cart_conflict"});
        expect(send.mock.calls.some(c=>c[0]==="cart:add")).toBe(false);
    });

	it("renders Patagonia fields inside the Worker without DOM or a transition asset", async () => {
		expect(typeof document).toBe("undefined");
		expect(typeof window).toBe("undefined");
		await boot();
		expect(render.mock.calls[0][0]).toBe("before_product_detail_add_to_cart");
		expect(field(render.mock.calls[0][1])?.name).toBe("Nome");
		expect(vi.mocked(fetch)).toHaveBeenCalledWith(
			"https://app.test/public/stores/7278258/personalization?productId=341531127",
			expect.objectContaining({ headers: { Accept: "application/json" } }));
	});

    it.each(["image", "pdf", "error", "unseen-error", "unseen-ok"])("confirms the whole composition and handles photo state %s", async status => {
        const page = state.location.page;
        if (page.type !== "product") throw new Error("expected product");
        page.data.product.variants.push({...page.data.product.variants[0], id: 102});
        const token = "a".repeat(64);
        const upload = "NCF-FILE:00000000-0000-4000-8000-000000000001";
        const revision = "b".repeat(64);
        const storage = {getItem: vi.fn(async (key: string) => key.startsWith("ncf-upload-session") ? token : null),
            setItem: vi.fn(async () => {})};
        const post = vi.fn();
        Object.assign(nube, {getBrowserAPIs: () => ({asyncSessionStorage: storage, postMessageToIframe: post})});
        const fetchMock = vi.mocked(fetch).mockImplementation(async url => {
            const body = String(url).includes("/personalization?") ? {...DISABLED, enabled: true, variantRestricted: true,
                variantIds: [101], fields: [
                    {id: 11, label: "Arte", propertyName: "_ncf_file_11", fieldType: "FILE_UPLOAD",
                        required: true, options: ["JPEG", "PNG", "PDF"]},
                    {id: 14, label: "Nome", propertyName: "Nome", fieldType: "TEXT", options: []},
                ], livePreviewRevision: revision,
                livePreviewFaces: [
                    {name: "Frente", imageUrl: "https://cdn.example.test/front.jpg", areas: [{
                        fieldId: 11, left: 10, top: 20, width: 70, height: 40,
                        photo: {position: false, scale: true, crop: true, rotate: false},
                    }]},
                    {name: "Verso", imageUrl: "https://cdn.example.test/back.jpg", areas: [{
                        fieldId: 14, left: 10, top: 20, width: 70, height: 40, font: "SANS",
                        color: "#ffffff", size: 7, alignment: "CENTER", rotation: 0, curve: 0,
                    }]},
                ],
            } : String(url).endsWith("/composition") ? {reference: "NCF-FILE:00000000-0000-4000-8000-000000000002"} : {ready: true};
            if (String(url).endsWith("/preview-image")) return status === "unseen-ok"
                ? {ok: true, status: 200, headers: new Headers({"Content-Type": "image/png"})} as Response
                : {ok: false, status: 503} as Response;
            return {ok: true, json: async () => body} as Response;
        });
        await boot();
        function find(node: PreviewNode, check: (node: PreviewNode) => boolean): PreviewNode | undefined {
            if (check(node)) return node;
            for (const child of Array.isArray(node.children) ? node.children : node.children ? [node.children] : []) {
                const match = find(child, check);
                if (match) return match;
            }
        }
        const preview = () => {
            const updates = render.mock.calls.filter(([slot]) => slot === "after_product_detail_price");
            return updates[updates.length - 1]?.[1] as PreviewNode;
        };
        const selectFace = (value: string) => find(preview(), node => node.name === "ncf-preview-face")!.onChange!({value});
        const hasConfirmed = () => fetchMock.mock.calls.some(([url]) => String(url).endsWith("/composition"));
        const uploadFrame = find(currentTree(), node => Boolean(node.src?.includes("/buyer-upload.html")))!;
        if (status.startsWith("unseen")) selectFace("1");
        await uploadFrame.onMessage!({value: {type: "ncf-upload-value", value: `arte.${status === "pdf" ? "pdf" : "png"} — ${upload}`, token}});
        if (status.startsWith("unseen")) {
            await add("unseen");
            await vi.advanceTimersByTimeAsync(1);
            const unseenRequest = fetchMock.mock.calls.find(([url]) => String(url).endsWith("/preview-image"))?.[1];
            expect(unseenRequest?.headers).toMatchObject({"X-Upload-Session": token});
            expect(JSON.parse(String(unseenRequest?.body))).toEqual({
                productId: 341531127, variantId: 101, fieldId: 11, references: [upload],
            });
            expect(hasConfirmed()).toBe(status === "unseen-ok");
            expect(send.mock.calls.some(([event]) => event === "cart:add")).toBe(status === "unseen-ok");
            if (status === "unseen-ok") return;
            selectFace("0");
        }
        let imageFrame = find(preview(), node => Boolean(node.src?.endsWith("/buyer-photo-preview.html")))!;
        expect(imageFrame.src).not.toContain(token);
        expect(JSON.stringify(preview())).toContain('"overflow":"hidden"');
        await add();
        expect(send.mock.calls.some(([event]) => event === "cart:add")).toBe(false);
        await imageFrame.onMessage!({value: {type: "ncf-photo-ready"}});
        expect(post).toHaveBeenCalledWith(imageFrame, expect.objectContaining({type: "ncf-photo-source", token,
            store: 7278258, product: 341531127, field: 11, references: [upload]}));
        if (status === "error") {
            await imageFrame.onMessage!({value: {type: "ncf-photo-status", status: "error"}});
            selectFace("1");
            await add("hidden-error");
            await vi.advanceTimersByTimeAsync(1);
            expect(hasConfirmed()).toBe(false);
            expect(send.mock.calls.some(([event]) => event === "cart:add")).toBe(false);
            selectFace("0");
            find(preview(), node => node.type === "button")!.onClick!();
            const retried = find(preview(), node => Boolean(node.src?.endsWith("/buyer-photo-preview.html")))!;
            expect(retried.id).not.toBe(imageFrame.id);
            imageFrame = retried;
        }
        await imageFrame.onMessage!({value: {type: "ncf-photo-status", status: status === "pdf" ? "pdf" : "image"}});
        expect(find(preview(), node => node.name === "ncf-photo-0-0-x")).toBeUndefined();
        expect(find(preview(), node => node.name === "ncf-photo-0-0-rotation")).toBeUndefined();
        if (status !== "pdf") {
            find(preview(), node => node.name === "ncf-photo-0-0-zoom")!.onChange!({value: "140"});
            expect(post).toHaveBeenLastCalledWith(imageFrame, {type: "ncf-photo-pose",
                pose: {x: 0, y: 0, zoom: 140, crop: false, rotation: 0}});
        } else {
            expect(find(preview(), node => node.name === "ncf-photo-0-0-zoom")).toBeUndefined();
            expect(JSON.stringify(preview())).toContain("O PDF será enviado");
        }
        await add("photo");
        await vi.waitFor(() => expect(send.mock.calls.some(([event]) => event === "cart:add")).toBe(true));
        const request = fetchMock.mock.calls.find(([url]) => String(url).endsWith("/composition"))![1]!;
        const body = JSON.parse(String(request.body));
        expect(body.properties._ncf_file_11).toBe(upload);
        if (status !== "pdf") {
            expect(body.adjustments).toEqual([{face: 0, area: 0, pose: {x: 0, y: 0, zoom: 140, crop: false, rotation: 0}}]);
        } else {
            expect(body).not.toHaveProperty("adjustments");
        }
        listeners.get("product:variant_selected")!({...state, eventPayload: {variant_id: 102, product_id: 341531127}} as unknown as NubeSDKState);
        expect(nube.clearSlot).toHaveBeenCalledWith("after_product_detail_price");
        const calls = post.mock.calls.length;
        await imageFrame.onMessage!({value: {type: "ncf-photo-ready"}});
        expect(post.mock.calls).toHaveLength(calls);
    });

    it.each(["visible", "unopened-available", "unopened-unavailable"])("checks option image availability for %s", async scenario => {
        const first = "/public/stores/7278258/images/00000000-0000-4000-8000-000000000011";
        const second = "/public/stores/7278258/images/00000000-0000-4000-8000-000000000012";
        const reference = "NCF-FILE:00000000-0000-4000-8000-000000000002";
        const images = [{label: "Floral", imageUrl: first, thumbnailUrl: first, productionRef: "first"},
            {label: "Verde", imageUrl: second, thumbnailUrl: second, productionRef: "second"}];
        const post = vi.fn();
        const storage = {getItem: vi.fn(async () => null), setItem: vi.fn()};
        Object.assign(nube, {getBrowserAPIs: () => ({asyncSessionStorage: storage, postMessageToIframe: post})});
        const fetchMock = vi.mocked(fetch).mockImplementation(async url => String(url).endsWith("/preview-option")
            ? {ok: scenario !== "unopened-unavailable", status: scenario === "unopened-unavailable" ? 503 : 204} as Response : ({
            ok: true, json: async () => String(url).endsWith("/composition") ? {reference} : {...DISABLED, enabled: true,
                fields: [{id: 19, label: "Capa", propertyName: "Capa", fieldType: "IMAGE_SELECT", options: ["Floral", "Verde"],
                    imageOptions: images}, {id: 14, label: "Nome", propertyName: "Nome", fieldType: "TEXT", options: []}],
                livePreviewRevision: "b".repeat(64),
                livePreviewFaces: [{name: "Frente", imageUrl: "https://cdn.example.test/front.jpg", areas: [{
                    fieldId: 19, left: 10, top: 20, width: 70, height: 40,
                    photo: {optionImage: true, position: false, scale: true, crop: false, rotate: false},
                }]}, {name: "Verso", imageUrl: "https://cdn.example.test/back.jpg", areas: [{
                    fieldId: 14, left: 10, top: 20, width: 70, height: 40, font: "SANS", color: "#ffffff",
                    size: 7, alignment: "CENTER", rotation: 0, curve: 0,
                }]}],
            },
        }) as Response);
        await boot();
        function find(node: PreviewNode, check: (node: PreviewNode) => boolean): PreviewNode | undefined {
            if (check(node)) return node;
            for (const child of Array.isArray(node.children) ? node.children : node.children ? [node.children] : []) {
                const match = find(child, check);
                if (match) return match;
            }
        }
        const tree = (slot: string) => {
            const updates = render.mock.calls.filter(([name]) => name === slot);
            return updates[updates.length - 1]?.[1] as PreviewNode;
        };
        const form = () => tree("before_product_detail_add_to_cart");
        const preview = () => tree("after_product_detail_price");
        const frame = () => find(preview(), node => Boolean(node.src?.endsWith("/buyer-photo-preview.html")));
        const choose = (name: string) => find(form(), node => node.ariaLabel?.startsWith(`Capa: ${name}`) === true)!.onClick!();
        if (scenario !== "visible") {
            find(preview(), node => node.name === "ncf-preview-face")!.onChange!({value: "1"});
            choose("Verde");
            expect(frame()).toBeUndefined();
            await add("option-on-unopened-face");
            await vi.advanceTimersByTimeAsync(1);
            const attemptedPurchase = scenario === "unopened-available";
            expect(fetchMock.mock.calls.some(([url]) => String(url).endsWith("/composition"))).toBe(attemptedPurchase);
            expect(send.mock.calls.some(([event]) => event === "cart:add")).toBe(attemptedPurchase);
            const check = fetchMock.mock.calls.find(([url]) => String(url).endsWith("/preview-option"))?.[1];
            expect(check?.headers).toEqual({"Content-Type": "application/json"});
            expect(JSON.parse(String(check?.body))).toEqual({
                productId: 341531127, variantId: 101, fieldId: 19, imageId: "00000000-0000-4000-8000-000000000012",
            });
            if (!attemptedPurchase) expect(JSON.stringify(form())).toContain("Confira a imagem em todas as faces");
            return;
        }
        expect(frame()).toBeUndefined();
        choose("Floral");
        const previous = frame()!;
        await previous.onMessage!({value: {type: "ncf-photo-ready"}});
        expect(post).toHaveBeenLastCalledWith(previous, expect.objectContaining({type: "ncf-option-source", path: first}));
        await previous.onMessage!({value: {type: "ncf-photo-status", status: "image"}});
        find(preview(), node => node.name === "ncf-photo-0-0-zoom")!.onChange!({value: "140"});
        expect(find(preview(), node => node.name === "ncf-photo-0-0-x")).toBeUndefined();

        choose("Verde");
        const selected = frame()!;
        await selected.onMessage!({value: {type: "ncf-photo-ready"}});
        expect(post).toHaveBeenLastCalledWith(selected, expect.objectContaining({type: "ncf-option-source", path: second,
            pose: {x: 0, y: 0, zoom: 100, crop: false, rotation: 0}}));
        await previous.onMessage!({value: {type: "ncf-photo-status", status: "error"}});
        await selected.onMessage!({value: {type: "ncf-photo-status", status: "image"}});
        expect(storage.getItem).not.toHaveBeenCalled();
        await add("chosen-option");
        await vi.waitFor(() => expect(send.mock.calls.some(([event]) => event === "cart:add")).toBe(true));
        const request = fetchMock.mock.calls.find(([url]) => String(url).endsWith("/composition"))?.[1];
        const body = JSON.parse(String(request?.body));
        expect(body.properties).toEqual({Capa: "Verde", _ncf_image_19: "second"});
        expect(body.adjustments).toBeUndefined();
        expect(send.mock.calls.find(([event]) => event === "cart:add")![1]().cart.items[0].properties)
            .toEqual({Capa: "Verde", _ncf_image_19: "second", _ncf_composition_v1: reference});
        find(form(), node => node.type === "button" && JSON.stringify(node).includes("Limpar seleção"))!.onClick!();
        expect(frame()).toBeUndefined();
    });

    it.each([true,false])("revalidates uploaded artwork on the server before cart add, ready=%s",async ready=>{
        const reference="arte.png (10 bytes) — NCF-FILE:00000000-0000-4000-8000-000000000001";
        const storage={getItem:vi.fn(async(key:string)=>key.startsWith("ncf-upload-session")?"a".repeat(64):reference),setItem:vi.fn(async()=>{})};
        Object.assign(nube,{getBrowserAPIs:()=>({asyncSessionStorage:storage,resetForm:vi.fn()})});
        let valid=true;
        vi.mocked(fetch).mockImplementation(async url=>String(url).includes("/personalization?")
            ? {ok:true,json:async()=>({...DISABLED,enabled:true,fields:[{id:11,label:"Arte",propertyName:"_ncf_file_11",fieldType:"FILE_UPLOAD",required:true,maxLength:null,options:["PNG"]}]})} as Response
            : {ok:valid,json:async()=>valid?{ready:true}:{error:"Arquivo expirado.",code:"upload.expired"}} as Response);
        await boot();
        await vi.waitFor(()=>expect(render.mock.calls.length).toBeGreaterThan(1));
        valid=ready;send.mockClear();await add();
        expect(send.mock.calls[0][1]().eventPayload.proceed).toBe(false);
        if(ready){
            await vi.waitFor(()=>expect(send.mock.calls.some(call=>call[0]==="cart:add")).toBe(true));
            const payload=send.mock.calls.find(call=>call[0]==="cart:add")![1]();
            expect(payload.cart.items[0].properties).toEqual({_ncf_file_11:"NCF-FILE:00000000-0000-4000-8000-000000000001",Arte:"arte.png"});
        }else{
            await vi.waitFor(()=>expect(JSON.stringify(render.mock.calls[render.mock.calls.length-1])).toContain("Arquivo expirado."));
            expect(send.mock.calls.some(call=>call[0]==="cart:add")).toBe(false);
        }
    });

	it("shows the custom list prompt, blocks empty choice and sends a real option", async () => {
        vi.mocked(fetch).mockResolvedValue({ ok: true, json: async () => ({ ...DISABLED, enabled: true,
            fields: [{ label: "Moagem", propertyName: "Moagem", fieldType: "SELECT", required: false,
                maxLength: null, placeholder: "Escolha a moagem", validationPattern: null, options: ["Grano", "Molido"] }] }) } as Response);
        await boot();
        const select = field(render.mock.calls[0][1])!;
        expect(select.options?.[0]).toEqual({label: "Escolha a moagem", value: ""});
        expect(select.value).toBe("");
        await add();
        expect(send.mock.calls[0][1]().eventPayload.proceed).toBe(false);
        select.onChange!({value: "Molido"});
        expect(field(render.mock.calls[render.mock.calls.length - 1][1])!.value).toBe("Molido");
        send.mockClear();
        await add();
        expect(send.mock.calls[1][1]().cart.items[0].properties).toEqual({Moagem: "Molido"});
    });

    it.each(['pt-BR', 'es-AR'])('renders and submits controlled checkbox in %s', async (locale) => {
        vi.mocked(fetch).mockResolvedValue({ok:true, json:async()=>({...DISABLED, enabled:true, locale,
            fields:[{label:'Confirmo', propertyName:'Confirmo', fieldType:'CHECKBOX',required:true,options:[]}]})} as Response);
        await boot();
        const checkbox = () => field(render.mock.calls[render.mock.calls.length - 1][1])!;
        expect(checkbox().type).toBe('check');
        expect((checkbox() as unknown as {checked:boolean}).checked).toBe(false);
        await add(); expect(send.mock.calls[0][1]().eventPayload.proceed).toBe(false);
        (checkbox().onChange as unknown as (e:{value:boolean})=>void)({value:true});
        expect((checkbox() as unknown as {checked:boolean}).checked).toBe(true);
        send.mockClear(); await add();
        expect(send.mock.calls[1][1]().cart.items[0].properties).toEqual({Confirmo:locale==='pt-BR'?'Sim':'Sí'});
        listeners.get('cart:add:fail')!(state);
        (checkbox().onChange as unknown as (e:{value:boolean})=>void)({value:false});
        send.mockClear(); await add();
        expect(send.mock.calls[0][1]().eventPayload.proceed).toBe(false);
        (checkbox().onChange as unknown as (e:{value:boolean})=>void)({value:true});
        send.mockClear(); await add();
        success({Confirmo: locale === 'pt-BR' ? 'Sim' : 'Sí'});
        expect((checkbox() as unknown as {checked:boolean}).checked).toBe(false);
    });

    it.each([true, false])('supports multiple SDK choices with required=%s', async (required) => {
        vi.mocked(fetch).mockResolvedValue({ok:true,json:async()=>({...DISABLED,enabled:true,
            fields:[{label:'Adicionais',fieldType:'CHECKBOX',required,options:['Laço','Cartão','Embalagem']}]})} as Response);
        await boot();
        type Check = {type?:string;children?:Check[];checked?:boolean;onChange?:(e:{value:boolean})=>void};
        const checks = () => {
            const collect = (node:Check):Check[] => node.type === 'check' ? [node] : (Array.isArray(node.children) ? node.children : []).flatMap(collect);
            return collect(render.mock.calls[render.mock.calls.length-1][1]);
        };
        expect(checks().map(box=>box.checked)).toEqual([false,false,false]);
        await add();expect(send.mock.calls[0][1]().eventPayload.proceed).toBe(!required);
        checks()[0].onChange!({value:true}); checks()[2].onChange!({value:true});
        expect(checks().map(box=>box.checked)).toEqual([true,false,true]);
        send.mockClear();await add();
        expect(send.mock.calls[1][1]().cart.items[0].properties).toEqual({Adicionais:'Laço, Embalagem'});
        listeners.get('cart:add:fail')!(state);checks()[0].onChange!({value:false});
        send.mockClear();await add();
        expect(send.mock.calls[1][1]().cart.items[0].properties).toEqual({Adicionais:'Embalagem'});
        success({Adicionais: 'Embalagem'});
        expect(checks().map(box=>box.checked)).toEqual([false,false,false]);
    });

    it('adds a bouquet with repeated flower quantities and resets after success',async()=>{
        vi.mocked(fetch).mockResolvedValue({ok:true,json:async()=>({...DISABLED,enabled:true,locale:'pt-BR',fields:[{
            label:'Flores',fieldType:'QUANTITY_SELECT',required:false,options:['Rosa','Margarida'],minSelections:7,maxSelections:7}]})} as Response);
        await boot();
        type Q={type?:string;name?:string;styled?:string;style?:{incrementButton?:{backgroundColor?:string;color?:string;borderRadius?:string}};children?:Q[];label?:string;value?:number;onChange?:(e:{value:string})=>void};
        const nodes=(node:Q):Q[]=>node.type==='numberfield'&&node.name?.includes('__quantity_')?[node]:(Array.isArray(node.children)?node.children:[]).flatMap(nodes);
        const quantities=()=>nodes(render.mock.calls[render.mock.calls.length-1][1]);
        expect(quantities()[0].style?.incrementButton).toMatchObject({backgroundColor:'var(--main-background, #ffffff)',color:'var(--main-foreground, #333333)',borderRadius:'50%'});
        const styles=(node:Q):string[]=>[node.styled??'',...(Array.isArray(node.children)?node.children:[]).flatMap(styles)];
        // The live NubeSDK renderer rejects universal selectors and aborts the complete product slot.
        expect(styles(render.mock.calls[render.mock.calls.length-1][1]).join('')).not.toContain('*');
        quantities()[0].onChange!({value:'3'});quantities()[1].onChange!({value:'3'});
        await add();expect(send.mock.calls[0][1]().eventPayload.proceed).toBe(false);
        quantities()[1].onChange!({value:'4'});send.mockClear();await add();
        expect(send.mock.calls[1][1]().cart.items[0].properties).toEqual({Flores:'Rosa × 3; Margarida × 4'});
        success({Flores:'Rosa × 3; Margarida × 4'});
        expect(quantities().map(input=>input.value)).toEqual([0,0]);
    });

    it('requires exactly seven SDK choices and preserves them in the cart', async () => {
        const options=Array.from({length:40},(_,i)=>String(i+1));
        vi.mocked(fetch).mockResolvedValue({ok:true,json:async()=>({...DISABLED,enabled:true,locale:'pt-BR',
            fields:[{label:'Flores',fieldType:'CHECKBOX',required:false,options,minSelections:7,maxSelections:7}]})} as Response);
        await boot();
        type Check={type?:string;children?:Check[];checked?:boolean;onChange?:(e:{value:boolean})=>void};
        const collect=(node:Check):Check[]=>node.type==='check'?[node]:(Array.isArray(node.children)?node.children:[]).flatMap(collect);
        const checks=()=>collect(render.mock.calls[render.mock.calls.length-1][1]);
        for(let i=0;i<6;i++)checks()[i].onChange!({value:true});
        await add();expect(send.mock.calls[0][1]().eventPayload.proceed).toBe(false);
        checks()[6].onChange!({value:true});checks()[7].onChange!({value:true});
        expect(checks().filter(box=>box.checked)).toHaveLength(7);
        send.mockClear();await add();
        expect(send.mock.calls[1][1]().cart.items[0].properties).toEqual({Flores:'1, 2, 3, 4, 5, 6, 7'});
    });

	it("blocks a native add with an empty required field", async () => {
		await boot();
		await add();
		expect(send.mock.calls).toHaveLength(1);
		expect(send.mock.calls[0][0]).toBe("cart:before_update:result");
		expect(send.mock.calls[0][1]()).toEqual({ eventPayload: {
			request_id: "native", proceed: false, reason: "validation_failed" } });
	});

	it("reissues native quantity and variant with properties once and allows its own add", async () => {
		await boot();
		field(render.mock.calls[0][1])!.onChange!({ value: "  Pauli  " });
		await add("native", 102);
		expect(send.mock.calls[1][0]).toBe("cart:add");
		expect(send.mock.calls[1][1]()).toEqual({ cart: { items: [{
			product_id: 341531127, variant_id: 102, quantity: 2, properties: { Nome: "Pauli" },
		}] } });
		await add("self", 102);
		expect(send.mock.calls.filter(([event]) => event === "cart:add")).toHaveLength(1);
		expect(send.mock.calls[2][1]()).toEqual({ eventPayload: { request_id: "self", proceed: true } });
	});
    it.each([
        {showImageZoom:undefined,mobileImageColumns:undefined},
        {showImageZoom:true,mobileImageColumns:2},
        {showImageZoom:false,mobileImageColumns:3},
    ])("renders SDK image options with %o and carries the historical reference", async ({showImageZoom,mobileImageColumns}) => {
        vi.mocked(fetch).mockResolvedValue({ok:true,json:async()=>({...DISABLED,enabled:true,
            fields:[{id:41,label:"Capa",propertyName:"Capa",fieldType:"IMAGE_SELECT",required:true,maxLength:100,showImageZoom,mobileImageColumns,
                placeholder:null,validationPattern:null,options:["Floral"],imageOptions:[{label:"Floral",thumbnailUrl:"/public/thumb",imageUrl:"/public/large",productionRef:"signed-image"}]}],
        })} as Response);
        await boot();await add();expect(send.mock.calls[0][1]().eventPayload.proceed).toBe(false);
        expect(JSON.stringify(render.mock.calls[render.mock.calls.length-1][1]).includes("Ampliar imagem"))
            .toBe(showImageZoom !== false);
        const tree=JSON.stringify(render.mock.calls[render.mock.calls.length-1][1]);
        expect(tree.includes("@media (max-width:767px)")).toBe(!!mobileImageColumns);
        if (mobileImageColumns) expect(tree).toContain(`repeat(${mobileImageColumns},minmax(0,1fr))`);
        function button(node:Node):Node|undefined {
            if(node.type==="button" && node.ariaLabel?.includes("Floral"))return node;
            for(const child of node.children ?? []) {const result=button(child);if(result)return result;}
        }
        button(render.mock.calls[render.mock.calls.length-1][1])!.onClick!();send.mockClear();await add();
        expect(send.mock.calls[1][1]().cart.items[0].properties).toEqual({Capa:"Floral",_ncf_image_41:"signed-image"});
    });

    async function bootColors({ required, showColorNames, locale = "pt-BR" }:
        { required: boolean; showColorNames?: boolean; locale?: string }) {
        vi.mocked(fetch).mockResolvedValue({ ok: true, json: async () => ({
            ...DISABLED, enabled: true, locale,
            fields: [{ label: "Cor", propertyName: "Cor", fieldType: "COLOR_SELECT", required, showColorNames,
                maxLength: 100, placeholder: null, validationPattern: null,
                options: ["Azul marinho", "Azul imperial"],
                colorOptions: [{ label: "Azul marinho", color: "#123ABC" }, { label: "Azul imperial", color: "#123ABC" }] }],
        }) } as Response);
        await boot();
    }

    function colorSwatch(name: string, node = currentTree()): Node | undefined {
        if (node.type === "button" && node.ariaLabel?.includes(name)) return node;
        for (const child of [node.children ?? []].flat()) {
            const match = colorSwatch(name, child);
            if (match) return match;
        }
    }

    it.each([true, undefined])("renders names on SDK swatches with showColorNames=%s", async showColorNames => {
        await bootColors({ required: true, showColorNames });
        expect(field(currentTree())).toBeUndefined();
        const swatch = colorSwatch("Azul marinho")!;
        expect(JSON.stringify(swatch.children)).toContain("Azul marinho");
        swatch.onClick!();
        await add();
        expect(send.mock.calls[1][1]().cart.items[0].properties).toEqual({ Cor: "Azul marinho" });
    });

    it("synchronizes the SDK text control and swatches with identical colors by option name", async () => {
        await bootColors({ required: true, showColorNames: false });
        const select = () => field(currentTree())!;
        expect(select()).toMatchObject({ type: "select", label: "Cor *", value: "", options: [
            { label: "Selecione uma opção", value: "", disabled: true },
            { label: "Azul marinho", value: "Azul marinho" },
            { label: "Azul imperial", value: "Azul imperial" },
        ] });
        expect(JSON.stringify(colorSwatch("Azul marinho")!.children)).toContain("#123ABC");
        expect(JSON.stringify(colorSwatch("Azul imperial")!.children)).toContain("#123ABC");
        expect(JSON.stringify(colorSwatch("Azul marinho")!.children)).not.toContain("Azul marinho");
        await add("empty-required");
        expect(send.mock.calls[0][1]().eventPayload).toMatchObject({ proceed: false, reason: "validation_failed" });
        colorSwatch("Azul marinho")!.onClick!();
        expect(select().value).toBe("Azul marinho");
        expect(colorSwatch("Azul marinho")!.ariaLabel).toBe("Cor *: Azul marinho ✓");
        select().onChange!({ value: "Azul imperial" });
        expect(select().value).toBe("Azul imperial");
        expect(colorSwatch("Azul marinho")!.ariaLabel).toBe("Cor *: Azul marinho");
        expect(colorSwatch("Azul imperial")!.ariaLabel).toBe("Cor *: Azul imperial ✓");
        select().onChange!({ value: "" });
        expect(select().value).toBe("Azul imperial");
        send.mockClear();
        await add("named-option");
        expect(send.mock.calls.find(([event]) => event === "cart:add")![1]().cart.items[0].properties)
            .toEqual({ Cor: "Azul imperial" });
    });

    it("clears an optional SDK color selection through the Spanish text control", async () => {
        await bootColors({ required: false, showColorNames: false, locale: "es-AR" });
        const select = () => field(currentTree())!;
        expect(select()).toMatchObject({ label: "Cor", options: [
            { label: "Seleccioná una opción", value: "", disabled: false },
            { label: "Azul marinho", value: "Azul marinho" },
            { label: "Azul imperial", value: "Azul imperial" },
        ] });
        colorSwatch("Azul marinho")!.onClick!();
        expect(select().value).toBe("Azul marinho");
        select().onChange!({ value: "" });
        expect(select().value).toBe("");
        expect(colorSwatch("Azul marinho")!.ariaLabel).toBe("Cor: Azul marinho");
        await add("empty-optional");
        expect(send.mock.calls[0][1]().eventPayload).toMatchObject({ proceed: true });
        expect(send.mock.calls.some(([event]) => event === "cart:add")).toBe(false);
    });

    it("updates cart thumbnails without changing native cart properties", async () => {
        await boot();
        vi.mocked(fetch).mockResolvedValue({ok:true,json:async()=>({...DISABLED,enabled:true,
            fields:[{label:"Capa",propertyName:"Capa",fieldType:"IMAGE_SELECT",required:true,maxLength:100,
                placeholder:null,validationPattern:null,options:["Floral"],imageOptions:[{label:"Floral",thumbnailUrl:"/public/thumb",imageUrl:"/public/large"}]}],
        })} as Response);
        const cartState={...state,cart:{items:[{id:101,product_id:341531127,properties:{Capa:"Floral"}}]}} as unknown as NubeSDKState;
        listeners.get("cart:update")!(cartState);
        await vi.waitFor(()=>expect(render.mock.calls.some(([slot])=>slot==="before_line_item")).toBe(true));
        const nodes=render.mock.calls.find(([slot])=>slot==="before_line_item")![1];
        expect(nodes[0].key).toBe(101);
        expect(JSON.stringify(nodes)).toContain("https://app.test/public/thumb");
        expect(send).not.toHaveBeenCalled();
        listeners.get("cart:update")!({...state,cart:{items:[]}} as unknown as NubeSDKState);
        expect(nube.clearSlot).toHaveBeenCalledWith("before_line_item");
    });

    it("sends 1 En Grano and 1 Molido from quick buy, then 5 Molido from the PDP", async()=>{
        await boot();
        const product={id:341531127,canonical_url:'/produtos/cafe/',variants:[{id:101}]};
        state={...state,location:{url:'https://store.test/',page:{type:'home',data:{sections:[]}}}} as unknown as NubeSDKState;
        listeners.get('location:updated')!(state);
        const quickTree=()=>render.mock.calls.filter(([slot])=>slot==='before_quick_buy_add_to_cart').slice(-1)[0]?.[1];
        listeners.get('quickbuy:open')!({...state,eventPayload:product} as unknown as NubeSDKState);
        await vi.waitFor(()=>expect(quickTree()).toBeDefined());
        const first={id:11,product_id:341531127,variant_id:101,quantity:1,name:'Café',properties:{Nome:'En Grano'}};
        field(quickTree())!.onChange!({value:'En Grano'});await action(quickTree())!.onClick!();
        const sentAdds = () => send.mock.calls.filter(([event]) => event === "cart:add");
        await vi.waitFor(() => expect(sentAdds()).toHaveLength(1));
        // The SDK can omit the variant on the echo outside the product page.
        listeners.get('cart:before_update')!({...state,eventPayload:{request_id:'echo-grano',action:'ADD',item:{product_id:341531127,variant_id:null,previous_quantity:0,new_quantity:1}}} as unknown as NubeSDKState);
        state={...state,cart:{items:[first]}} as unknown as NubeSDKState;
        listeners.get('cart:add:success')!({...state,eventPayload:first} as unknown as NubeSDKState);
        const second={...first,id:22,properties:{Nome:'Molido'}};
        field(quickTree())!.onChange!({value:'Molido'});await action(quickTree())!.onClick!();
        await vi.waitFor(() => expect(sentAdds()).toHaveLength(2));
        listeners.get('cart:before_update')!({...state,eventPayload:{request_id:'echo-molido',action:'ADD',item:{product_id:341531127,variant_id:null,previous_quantity:1,new_quantity:2}}} as unknown as NubeSDKState);
        state={...state,cart:{items:[first,second]}} as unknown as NubeSDKState;
        listeners.get('cart:add:success')!({...state,eventPayload:second} as unknown as NubeSDKState);
        const count=render.mock.calls.filter(([slot])=>slot==='before_product_detail_add_to_cart').length;
        state={...state,location:{url:'https://store.test/produtos/cafe/',page:{type:'product',data:{product}}}} as unknown as NubeSDKState;
        listeners.get('location:updated')!(state);
        await vi.waitFor(()=>expect(render.mock.calls.filter(([slot])=>slot==='before_product_detail_add_to_cart').length).toBeGreaterThan(count));
        const pdpTree=()=>render.mock.calls.filter(([slot])=>slot==='before_product_detail_add_to_cart').slice(-1)[0][1];
        field(pdpTree())!.onChange!({value:'Molido'});quantity(pdpTree())!.onChange!({value:'5'});await action(pdpTree())!.onClick!();
        const items=sentAdds().map(([,fn])=>fn().cart.items[0]);
        expect(items).toEqual([
            {product_id:341531127,variant_id:101,quantity:1,properties:{Nome:'En Grano'}},
            {product_id:341531127,variant_id:101,quantity:1,properties:{Nome:'Molido'}},
            {product_id:341531127,variant_id:101,quantity:5,properties:{Nome:'Molido'}},
        ]);
        expect(state.cart.items[0]).toEqual(first);
    });


    it("shows cart conflict message on simple variant instead of clearing slot silently", async () => {
        const restricted = {
            ...{ ...DISABLED, enabled: true, fields: [{ label: "Nome", propertyName: "Nome", fieldType: "TEXT" as const, required: true, maxLength: 30, placeholder: null, validationPattern: null, options: [] }] },
            variantRestricted: true,
            variantIds: [102],
        };
        vi.mocked(fetch).mockResolvedValue({ ok: true, json: async () => restricted } as Response);
        state = {
            ...state,
            store: { id: 7606340, language: "pt", theme: "idea" },
            location: {
                url: "https://store.test/produtos/caneca/?variant=101",
                page: { type: "product", data: { product: { id: 341531127, variants: [{ id: 101 }, { id: 102 }] } } },
            },
            cart: { items: [{ id: 1, product_id: 341531127, variant_id: 101, properties: { Nome: "Ana" } }] },
        } as unknown as NubeSDKState;
        await boot();
        render.mockClear();
        (nube.clearSlot as ReturnType<typeof vi.fn>).mockClear();
        send.mockClear();

        await listeners.get("cart:before_update")!({
            ...state,
            eventPayload: { request_id: "req-conflict-simple", action: "ADD", item: { product_id: 341531127, variant_id: 101, previous_quantity: 1, new_quantity: 2 } },
        } as unknown as NubeSDKState);

        expect(send).toHaveBeenCalledWith("cart:before_update:result", expect.any(Function));
        const reply = send.mock.calls.find(([event]) => event === "cart:before_update:result")![1]();
        expect(reply.eventPayload).toEqual({ request_id: "req-conflict-simple", proceed: false, reason: "personalization_cart_conflict" });
        expect(nube.clearSlot).not.toHaveBeenCalledWith("before_product_detail_add_to_cart");
        const rendered = render.mock.calls.filter(([slot]) => slot === "before_product_detail_add_to_cart").slice(-1)[0]?.[1];
        expect(JSON.stringify(rendered)).toContain("já está no carrinho com outros dados");
    });

    it.each([false, true])("Patagonia scopes drafts when independent variants are %s", async independent => {
        const restricted = {
            ...{ ...DISABLED, enabled: true, fields: [{ label: "Nome", propertyName: "Nome", fieldType: "TEXT" as const, required: true, maxLength: 30, placeholder: null, validationPattern: null, options: [] }] },
            variantRestricted: true,
            variantIds: [101, 103],
        };
        vi.mocked(fetch).mockResolvedValue({ ok: true, json: async () => independent ? { ...restricted, fields: [], variantFields: { 101: restricted.fields, 103: restricted.fields } } : restricted } as Response);
        state = {
            ...state,
            store: { id: 7606340, language: "pt", theme: "patagonia" },
            location: {
                url: "https://store.test/produtos/caneca/",
                page: {
                    type: "product",
                    data: {
                        product: {
                            id: 341531127,
                            variants: [
                                { id: 101, values: ["Azul"] },
                                { id: 103, values: ["Verde"] },
                                { id: 102, values: ["Simples"] },
                            ],
                        },
                    },
                },
            },
        } as unknown as NubeSDKState;
        await boot();
        const latestTree = () => render.mock.calls.filter(([slot]) => slot === "before_product_detail_add_to_cart").slice(-1)[0]?.[1];
        const findNode = (node: any, pred: (n: any) => boolean): any => {
            if (!node || typeof node !== "object") return null;
            if (pred(node)) return node;
            const kids = Array.isArray(node.children) ? node.children : node.children ? [node.children] : [];
            for (const kid of kids) {
                const hit = findNode(kid, pred);
                if (hit) return hit;
            }
            return null;
        };

        const nameField = () => findNode(latestTree(), n => n.name === "Nome");
        // Enter draft on initial personalized variant 101 (no ?variant= in URL!)
        nameField()!.onChange!({ value: "Rascunho" });
        // Switching between configured variants keeps the draft only for shared fields.
        findNode(latestTree(), n => n.name === "ncf-variant-0")!.onChange!({ value: "Verde" });
        expect(nameField()?.value ?? "").toBe(independent ? "" : "Rascunho");

        // Switch from personalized 103 -> simple 102: fields disappear and draft is cleared!
        findNode(latestTree(), n => n.name === "ncf-variant-0")!.onChange!({ value: "Simples" });
        expect(nameField()).toBeNull();

        // Returning to personalized 101 must start clean (draft was cleared when leaving to simple)
        findNode(latestTree(), n => n.name === "ncf-variant-0")!.onChange!({ value: "Azul" });
        expect(nameField()?.value ?? "").toBe("");
    });

    it("does not discard complements when variant changes while fetchComplements is in flight", async () => {
        let resolveComplements!: (value: Response) => void;
        const complementsPromise = new Promise<Response>(r => { resolveComplements = r; });
        const restrictedWithComplements = {
            ...{ ...DISABLED, enabled: true, fields: [{ label: "Nome", propertyName: "Nome", fieldType: "TEXT" as const, required: true, maxLength: 30, placeholder: null, validationPattern: null, options: [] }] },
            variantRestricted: true,
            variantIds: [102],
            complements: true,
        };
        vi.mocked(fetch).mockImplementation(((url: string) => {
            if (String(url).includes("/complements")) return complementsPromise;
            return Promise.resolve({ ok: true, json: async () => restrictedWithComplements } as Response);
        }) as typeof fetch);
        state = {
            ...state,
            store: { id: 7606340, language: "pt", theme: "idea" },
            location: {
                url: "https://store.test/produtos/caneca/?variant=102",
                page: { type: "product", data: { product: { id: 341531127, variants: [{ id: 101 }, { id: 102 }] } } },
            },
        } as unknown as NubeSDKState;
        await boot();

        // Switch variant from personalized 102 -> simple 101 while fetchComplements is still pending
        listeners.get("product:variant_selected")!({
            ...state,
            eventPayload: { product_id: 341531127, variant_id: 101 },
        } as unknown as NubeSDKState);

        // Now resolve complements
        resolveComplements({
            ok: true,
            json: async () => ({
                locale: "pt-BR",
                currency: "BRL",
                items: [{ productId: 900, variantId: 901, label: "Caixa Presente", price: "15.00", singleVariant: true }],
            }),
        } as Response);

        await vi.waitFor(() => {
            const latest = render.mock.calls.filter(([slot]) => slot === "before_product_detail_add_to_cart").slice(-1)[0]?.[1];
            expect(JSON.stringify(latest)).toContain("Caixa Presente");
        });
    });
});
