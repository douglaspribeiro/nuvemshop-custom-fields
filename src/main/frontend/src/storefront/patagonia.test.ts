// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { NubeSDKState } from "@tiendanube/nube-sdk-types";
import { DISABLED, type PersonalizationConfig } from "../shared/config";
import { startPatagonia, type StorefrontRuntime } from "./patagonia";

const configuration: PersonalizationConfig = {
	...DISABLED, enabled: true, locale: "es-AR",
	fields: [{ label: "Nombre", propertyName: "Nombre", fieldType: "TEXT", required: true,
		maxLength: 20, placeholder: null, validationPattern: null, options: [] }],
};
const productState = (id = 341531127, theme = "patagonia",
	variants: { id: number; values?: Record<string, string>[] }[] = [{ id: 101 }]) => ({
	store: { id: 7278258, theme }, location: { page: { type: "product", data: { product: { id, variants } } } },
}) as unknown as NubeSDKState;

describe("Patagonia transition", () => {
	let state: NubeSDKState;
	let runtime: StorefrontRuntime;
	let listeners: Map<string, (state: NubeSDKState) => void>;
	let dispose: (() => void) | undefined;
	const markup = () => {
		document.body.innerHTML = `<section>
			<div data-nubesdk-slot="before_product_detail_add_to_cart"></div>
			<input name="quantity" type="number" value="2">
			<button data-component="product.add-to-cart"><span>Agregar al carrito</span></button>
			<button data-component="wallet.buy-now">Comprar ahora</button>
		</section><form><input name="zipcode"></form>`;
	};
	const field = () => document.querySelector<HTMLInputElement>('[name="properties[Nombre]"]')!;
	const button = () => document.querySelector<HTMLButtonElement>('[data-component="product.add-to-cart"]')!;
	const click = async () => {
        const proceeded = button().querySelector("span")!.dispatchEvent(new MouseEvent("click", { bubbles: true, cancelable: true }));
        await Promise.resolve();
        return proceeded;
    };
	const ready = async () => { await vi.waitFor(() => expect(field()).not.toBeNull()); };
    it("shows a Spanish paused notice and preserves both native purchase buttons", async () => {
        dispose=startPatagonia(runtime,vi.fn().mockResolvedValue({...DISABLED,paused:true,locale:"es-AR"}));
        await vi.waitFor(()=>expect(document.querySelector(".ncf-paused-notice")?.textContent).toContain("directamente a la tienda"));
        expect(document.querySelector("input[name^='properties']")).toBeNull();
        expect(button().disabled).toBe(false);
        expect(document.querySelector("[data-component='wallet.buy-now']")).not.toBeNull();
        await click(); expect(runtime.send).not.toHaveBeenCalled();
    });

	beforeEach(() => {
		markup();
		state = productState();
		listeners = new Map();
		runtime = { getState: () => state, on: (event, fn) => { listeners.set(event, fn); },
			off: (event) => { listeners.delete(event); }, send: vi.fn() };
	});
	afterEach(() => { dispose?.(); dispose = undefined; vi.useRealTimers(); vi.unstubAllGlobals(); });

    it("validates the native date control and sends civil and display values to the cart", async () => {
        dispose = startPatagonia(runtime, vi.fn().mockResolvedValue({ ...configuration, fields: [{
            ...configuration.fields[0], id: 41, fieldType: "DATE", temporalMin: "2028-02-29", temporalDays: "2",
        }] }));
        await ready();
        expect(field().type).toBe("date");
        expect(field().min).toBe("2028-02-29");
        field().value = "2028-03-01";
        await click();
        expect(runtime.send).not.toHaveBeenCalled();
        field().value = "2028-02-29";
        field().dispatchEvent(new Event("input"));
        await click();
        expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({ cart: { items: [{
            properties: { Nombre: "29/02/2028", _ncf_temporal_41: "2028-02-29" },
        }] } });
    });

    it("clears conditional text and blocks uncorrelated Patagonia purchases", async () => {
        dispose = startPatagonia(runtime, vi.fn().mockResolvedValue({...configuration, fields: [
            {id: 40, label: "Personalizar", propertyName: "Personalizar", fieldType: "SELECT", options: ["Sí", "No"]},
            {...configuration.fields[0], visibilityCondition: {sourceId: 40, option: "Sí"}},
        ]}));
        await ready();
        expect(field().disabled).toBe(true);
        const select = document.querySelector<HTMLSelectElement>('[name="properties[Personalizar]"]')!;
        function choose(value: string) {
            select.value = value;
            select.dispatchEvent(new Event("change", {bubbles: true}));
        }
        choose("Sí");
        expect(field().disabled).toBe(false);
        await click();
        expect(runtime.send).not.toHaveBeenCalled();
        field().value = "Ana";
        choose("No");
        expect(field().value).toBe("");
        expect(field().disabled).toBe(true);
        expect(await click()).toBe(false);
        expect(runtime.send).not.toHaveBeenCalled();
        expect(document.querySelector('[role="status"]')?.textContent)
            .toContain("La compra con condiciones no está disponible");
    });

    it("permits the native purchase of a plain variant beside a conditional variant", async () => {
        state = productState(341531127, "patagonia", [
            {id: 101, values: [{es: "Rojo"}, {es: "Grande"}]},
            {id: 102, values: [{es: "Rojo"}, {es: "Chico"}]},
        ]);
        dispose = startPatagonia(runtime, vi.fn().mockResolvedValue({
            ...configuration, variantRestricted: true, independentVariants: true, variantIds: [101], fields: [
                {id: 40, variantId: 101, label: "Personalizar", fieldType: "SELECT", options: ["Sí", "No"]},
                {...configuration.fields[0], variantId: 101, visibilityCondition: {sourceId: 40, option: "Sí"}},
            ],
        }));
        const selectVariant = (variant_id: number) => listeners.get("product:variant_selected")!({
            ...state, eventPayload: {product_id: 341531127, variant_id},
        });

        await Promise.resolve();
        selectVariant(101);
        await ready();
        const nativeAdd = vi.fn();
        button().addEventListener("click", nativeAdd);
        expect(await click()).toBe(false);
        expect(nativeAdd).not.toHaveBeenCalled();
        selectVariant(102);
        await click();
        expect(nativeAdd).toHaveBeenCalledTimes(1);

        document.querySelector("section")!.insertAdjacentHTML("afterbegin", `
            <dl><dt>Color</dt><dd><button class="btn-variant" aria-pressed="true" title="Color Rojo">Rojo</button></dd></dl>
            <dl><dt>Talle</dt><dd><button class="btn-variant" aria-pressed="false" title="Talle Chico">Chico</button></dd></dl>
        `);
        expect(await click()).toBe(false);
        expect(nativeAdd).toHaveBeenCalledTimes(1);
        document.querySelector('[title="Talle Chico"]')!.setAttribute("aria-pressed", "true");
        await click();
        expect(nativeAdd).toHaveBeenCalledTimes(2);
        expect(runtime.send).not.toHaveBeenCalled();
    });

    it.each(["product.add-to-cart", "wallet.buy-now"])("refreshes the open product before the native %s purchase", async component => {
        const load = vi.fn().mockResolvedValue(DISABLED);
        dispose = startPatagonia(runtime, load);
        const control = document.querySelector<HTMLButtonElement>(`[data-component="${component}"]`)!;
        const nativePurchase = vi.fn();
        control.addEventListener("click", nativePurchase);
        control.click();
        await vi.waitFor(() => expect(nativePurchase).toHaveBeenCalledTimes(1));

        load.mockResolvedValue({...configuration, fields: [
            {id: 40, label: "Personalizar", fieldType: "SELECT", options: ["Sí", "No"]},
            {...configuration.fields[0], visibilityCondition: {sourceId: 40, option: "Sí"}},
        ]});
        control.click();
        await vi.waitFor(() => expect(document.querySelector('[role="status"]')?.textContent)
            .toContain("La compra con condiciones no está disponible"));
        expect(nativePurchase).toHaveBeenCalledTimes(1);
        expect(runtime.send).not.toHaveBeenCalled();
    });

    it("keeps a completed PNG in the same variant when conditions are disabled, without sharing it with another variant", async () => {
        state = productState(341531127, "patagonia", [{id: 101}, {id: 102}]);
        const upload = {...configuration.fields[0], id: 41, label: "Arte",
            propertyName: "_ncf_file_41", fieldType: "FILE_UPLOAD" as const, options: ["PNG"]};
        const target = {...configuration.fields[0], id: 42, required: false};
        const policy = {...configuration, variantRestricted: true, variantIds: [101, 102],
            fields: [upload, {...configuration.fields[0], id: 40, label: "Personalizar",
                propertyName: "Personalizar", fieldType: "SELECT" as const, options: ["Sí"], required: false},
                {...target, visibilityCondition: {sourceId: 40, option: "Sí"}}]};
        const load = vi.fn().mockResolvedValue(policy);
        const id = "00000000-0000-4000-8000-000000000041";
        const reference = `NCF-FILE:${id}`;
        vi.stubGlobal("XMLHttpRequest", undefined);
        const fetchUpload = vi.fn(async (url: string) => ({
            ok: true, json: async () => url.endsWith("/session") ? {token: "upload-session"}
                : url.endsWith("/buyer-uploads") ? {id, reference, name: "arte.png", size: 3} : {},
        }));
        vi.stubGlobal("fetch", fetchUpload);
        dispose = startPatagonia(runtime, load);
        const selectVariant = (variant_id: number) => listeners.get("product:variant_selected")!({
            ...state, eventPayload: {product_id: 341531127, variant_id},
        });
        const uploadValue = () => document.querySelector<HTMLInputElement>('[name="properties[_ncf_file_41]"]')!;
        selectVariant(101);
        await vi.waitFor(() => expect(uploadValue()).not.toBeNull());
        const picker = document.querySelector<HTMLInputElement>('input[type="file"]')!;
        Object.defineProperty(picker, "files", {value: [new File(["png"], "arte.png", {type: "image/png"})]});
        picker.dispatchEvent(new Event("change"));
        await vi.waitFor(() => expect(uploadValue().value).toBe(reference));

        document.querySelector<HTMLSelectElement>('[name="properties[Personalizar]"]')!.value = "Sí";
        load.mockResolvedValue({...policy, fields: [...policy.fields.slice(0, 2), target]});
        await click();
        expect(uploadValue().value).toBe(reference);
        await vi.waitFor(() => expect(runtime.send).toHaveBeenCalledOnce());
        expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({cart: {items: [{
            variant_id: 101, properties: {_ncf_file_41: reference},
        }]}});
        expect(fetchUpload.mock.calls.filter(([url]) => url.endsWith("/buyer-uploads"))).toHaveLength(1);

        listeners.get("cart:add:fail")!({...state, eventPayload: {product_id: 341531127, variant_id: 101}});
        expect(uploadValue().value).toBe(reference);
        selectVariant(102);
        expect(uploadValue().value).toBe("");
        await click();
        expect(runtime.send).toHaveBeenCalledOnce();
        selectVariant(101);
        expect(uploadValue().value).toBe("");
    });

    it("uses configured IDs across variant switches and never submits the previous draft", async () => {
        state=productState(341531127,"patagonia",[{id:101},{id:102}]);
        dispose=startPatagonia(runtime,vi.fn().mockResolvedValue({...configuration,variantRestricted:true,variantIds:[102]}));
        await vi.waitFor(()=>expect(listeners.has("product:variant_selected")).toBe(true));
        await Promise.resolve();
        expect(field()).toBeNull();
        listeners.get("product:variant_selected")!({...state,eventPayload:{product_id:341531127,variant_id:102}});
        await ready();field().value="Ana";
        listeners.get("product:variant_selected")!({...state,eventPayload:{product_id:341531127,variant_id:101}});
        expect(field()).toBeNull();
        expect(document.querySelector('[data-ncf-patagonia]')).toBeNull();
        await click();expect(runtime.send).not.toHaveBeenCalled();
        listeners.get("product:variant_selected")!({...state,eventPayload:{product_id:341531127,variant_id:102}});
        await ready();expect(field().value).toBe("");await click();expect(runtime.send).not.toHaveBeenCalled();
        field().value="Bia";await click();
        expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({cart:{items:[{variant_id:102,quantity:2,properties:{Nombre:"Bia"}}]}});
    });

    it.each([
        ["pt-BR", "product.add-to-cart", "Esta variante já está no carrinho com outros dados."],
        ["es-AR", "wallet.buy-now", "Esta variante ya está en el carrito con otros datos."],
    ])("guards the %s native %s button on a simple variant", async (locale, component, message) => {
        const productId = 341531127;
        const item = { product_id: productId, variant_id: 101, properties: { Nombre: "Ana" } };
        const product = productState(productId, "patagonia", [
            { id: 101, values: [{ es: "Rojo" }] }, { id: 102, values: [{ es: "Azul" }] },
        ]);
        if (component === "wallet.buy-now") {
            document.querySelector("[data-nubesdk-slot]")!.remove();
            document.querySelector("section")!.insertAdjacentHTML("afterbegin",
                '<dl><dt>Color</dt><dd><button class="btn-variant" aria-pressed="true" title="Color Rojo">Rojo</button></dd></dl>');
        }
        state = { ...product, cart: { items: [item] } } as unknown as NubeSDKState;
        dispose = startPatagonia(runtime, vi.fn().mockResolvedValue({
            ...configuration, locale, variantRestricted: true, variantIds: [102],
        }));
        const select = (variant_id: number) => listeners.get("product:variant_selected")!({
            ...state, eventPayload: { product_id: productId, variant_id },
        });
        if (component === "product.add-to-cart") {
            select(102);
            await ready();
            field().value = "Rascunho";
            select(101);
        } else {
            await Promise.resolve();
        }
        expect(field()).toBeNull();

        const nativeButton = document.querySelector<HTMLButtonElement>(`[data-component="${component}"]`)!;
        nativeButton.dataset.price = "50.00";
        const nativePurchase = vi.fn(() => nativeButton.dataset.price);
        nativeButton.addEventListener("click", nativePurchase);

        nativeButton.click(); await Promise.resolve();
        expect(nativePurchase).not.toHaveBeenCalled();
        expect(runtime.send).not.toHaveBeenCalled();
        const notice = nativeButton.closest("section")!.querySelector<HTMLElement>('[role="alert"]');
        expect(notice?.textContent).toContain(message);
        expect(notice?.hidden).toBe(false);
        expect(field()).toBeNull();

        state = { ...product, cart: { items: [{ ...item, properties: {} }] } } as unknown as NubeSDKState;
        nativeButton.click(); await Promise.resolve();
        expect(nativePurchase).toHaveBeenCalledTimes(1);
        expect(nativePurchase).toHaveReturnedWith("50.00");
        expect(runtime.send).not.toHaveBeenCalled();
        expect(notice?.isConnected).toBe(false);
    });

	it("shows a custom select prompt and requires a choice even for previously optional lists", async () => {
        dispose = startPatagonia(runtime, vi.fn().mockResolvedValue({ ...configuration, fields: [{
            ...configuration.fields[0], fieldType: "SELECT", required: false,
            placeholder: "Elegí la molienda", options: ["Grano", "Molido"] }]}));
        await ready();
        const select = field() as unknown as HTMLSelectElement;
        expect(select.options[0].textContent).toBe("Elegí la molienda");
        expect(select.value).toBe("");
        await click();
        expect(runtime.send).not.toHaveBeenCalled();
        select.value = "Molido";
        await click();
        expect(runtime.send).toHaveBeenCalledTimes(1);
        expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({ cart: { items: [{ properties: { Nombre: "Molido" } }] } });
    });

    it.each([true, false])('submits checkbox state with required=%s', async (required) => {
        dispose = startPatagonia(runtime, vi.fn().mockResolvedValue({...configuration, fields: [{
            ...configuration.fields[0], fieldType: 'CHECKBOX', required }]}));
        await ready();
        expect(field().type).toBe('checkbox');
        expect(field().checked).toBe(false);
        if (required) { await click(); expect(runtime.send).not.toHaveBeenCalled(); }
        field().click();
        await click();
        expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({cart: {items: [{properties: {Nombre: 'Sí'}}]}});
        listeners.get('cart:add:fail')!({...state, eventPayload: {product_id: 341531127, variant_id: 101}});
        field().click();
        vi.mocked(runtime.send).mockClear(); await click();
        if (required) expect(runtime.send).not.toHaveBeenCalled();
        else expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({cart: {items: [{properties: {}}]}});
    });

    it.each([true,false])('supports multiple DOM choices with required=%s',async(required)=>{
        dispose=startPatagonia(runtime,vi.fn().mockResolvedValue({...configuration,fields:[{
            ...configuration.fields[0],fieldType:'CHECKBOX',required,options:['Laço','Cartão','Embalagem']}]}));
        const boxes=()=>[...document.querySelectorAll<HTMLInputElement>('#ncf-patagonia-fields input[type=checkbox]')];
        await vi.waitFor(()=>expect(boxes()).toHaveLength(3));
        if(required){await click();expect(runtime.send).not.toHaveBeenCalled();}
        boxes()[0].click();boxes()[2].click();await click();
        expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({cart:{items:[{properties:{Nombre:'Laço, Embalagem'}}]}});
        listeners.get('cart:add:fail')!({...state,eventPayload:{product_id:341531127,variant_id:101}});
        boxes()[0].click();vi.mocked(runtime.send).mockClear();await click();
        expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({cart:{items:[{properties:{Nombre:'Embalagem'}}]}});
        listeners.get('cart:add:fail')!({...state,eventPayload:{product_id:341531127,variant_id:101}});
        boxes()[2].click();vi.mocked(runtime.send).mockClear();await click();
        if(required) expect(runtime.send).not.toHaveBeenCalled();
        else expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({cart:{items:[{properties:{}}]}});
    });

    it('validates quantity composition before sending the Patagonia cart item',async()=>{
        dispose=startPatagonia(runtime,vi.fn().mockResolvedValue({...configuration,fields:[{...configuration.fields[0],
            fieldType:'QUANTITY_SELECT',options:['Rosa','Margarida'],required:false,minSelections:7,maxSelections:7}]}));
        const inputs=()=>[...document.querySelectorAll<HTMLInputElement>('#ncf-patagonia-fields input[data-quantity-option]')];
        await vi.waitFor(()=>expect(inputs()).toHaveLength(2));
        const set=(i:number,value:string)=>{inputs()[i].value=value;inputs()[i].dispatchEvent(new Event('input',{bubbles:true}));};
        set(0,'3');set(1,'3');await click();expect(runtime.send).not.toHaveBeenCalled();
        set(1,'4');await click();expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({cart:{items:[{properties:{Nombre:'Rosa × 3; Margarida × 4'}}]}});
    });

    it('requires exactly seven flowers and allows changing choices at the maximum',async()=>{
        dispose=startPatagonia(runtime,vi.fn().mockResolvedValue({...configuration,fields:[{
            ...configuration.fields[0],fieldType:'CHECKBOX',required:false,
            options:Array.from({length:40},(_,i)=>String(i+1)),minSelections:7,maxSelections:7}]}));
        const boxes=()=>[...document.querySelectorAll<HTMLInputElement>('#ncf-patagonia-fields input[type=checkbox]')];
        await vi.waitFor(()=>expect(boxes()).toHaveLength(40));
        for(let i=0;i<6;i++)boxes()[i].click();
        await click();expect(runtime.send).not.toHaveBeenCalled();
        boxes()[6].click();expect(boxes()[7].disabled).toBe(true);
        boxes()[0].click();expect(boxes()[7].disabled).toBe(false);boxes()[7].click();
        await click();expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({cart:{items:[{properties:{Nombre:'2, 3, 4, 5, 6, 7, 8'}}]}});
    });

	it("renders outside the SDK slot and blocks native add when required values are absent", async () => {
		const nativeAdd = vi.fn();
		button().addEventListener("click", nativeAdd);
		dispose = startPatagonia(runtime, vi.fn().mockResolvedValue(configuration));
		await ready();
		expect(document.querySelector('[data-nubesdk-slot]')!.children).toHaveLength(0);
		await click();
		expect(field().validationMessage).toBe("Campo obligatorio.");
		expect(nativeAdd).not.toHaveBeenCalled();
		expect(runtime.send).not.toHaveBeenCalled();
	});

	it("renders on the actual Patagonia markup even when no SDK slot exists", async () => {
		document.querySelector('[data-nubesdk-slot]')!.remove();
		dispose = startPatagonia(runtime, vi.fn().mockResolvedValue(configuration));
		await ready();
		expect(field().closest("section")).toBe(button().closest("section"));
		expect(document.querySelector('form input[name^="properties"]')).toBeNull();
	});

	it("sends the selected variant, native quantity and properties exactly once, preserving values on failure", async () => {
		state = productState(341531127, "patagonia", [{ id: 101 }, { id: 102 }]);
		dispose = startPatagonia(runtime, vi.fn().mockResolvedValue(configuration));
		await ready();
		listeners.get("product:variant_selected")!({ ...state, eventPayload: { id: 102, product_id: 341531127 } });
		field().value = "  Pauli  ";
		await click(); await click();
		expect(runtime.send).toHaveBeenCalledTimes(1);
		const update = vi.mocked(runtime.send).mock.calls[0][2];
		expect(update()).toEqual({ cart: { items: [{ product_id: 341531127, variant_id: 102, quantity: 2, properties: { Nombre: "Pauli" } }] } });
		expect(button().disabled).toBe(true);
		listeners.get("cart:add:success")!({ ...state, eventPayload: { product_id: 99, variant_id: 102 } });
		expect(button().disabled).toBe(true);
		listeners.get("cart:add:fail")!({ ...state, eventPayload: { product_id: 341531127, variant_id: 102 } });
		expect(button().disabled).toBe(false);
		expect(field().value).toBe("  Pauli  ");
		expect(document.body.textContent).toContain("No se pudo agregar");
		await click();
		listeners.get("cart:add:success")!({ ...state, eventPayload: { product_id: 341531127, variant_id: 102 } });
		expect(document.body.textContent).toContain("Producto agregado al carrito con la personalización");
	});

	it("does not let express purchase bypass personalization", async () => {
		dispose = startPatagonia(runtime, vi.fn().mockResolvedValue(configuration));
		await ready();
		const express = document.querySelector<HTMLButtonElement>('[data-component="wallet.buy-now"]')!;
		const nativeBuyNow = vi.fn();
		express.addEventListener("click", nativeBuyNow);
		express.click(); await Promise.resolve();
		expect(nativeBuyNow).not.toHaveBeenCalled();
		expect(runtime.send).not.toHaveBeenCalled();
		field().value = "Pauli";
		express.click(); await Promise.resolve();
		expect(runtime.send).toHaveBeenCalledTimes(1);
	});

	it("rejects invalid quantity and never guesses a variant", async () => {
		state = productState(341531127, "patagonia", [{ id: 101 }, { id: 102 }]);
		dispose = startPatagonia(runtime, vi.fn().mockResolvedValue(configuration));
		await ready(); field().value = "Pauli";
		await click();
		expect(document.body.textContent).toContain("Seleccioná la variante");
		listeners.get("product:variant_selected")!({ ...state, eventPayload: { id: 101, product_id: 341531127 } });
		document.querySelector<HTMLInputElement>('[name="quantity"]')!.value = "0";
		await click();
		expect(document.body.textContent).toContain("cantidad entera");
		expect(runtime.send).not.toHaveBeenCalled();
	});

	it("recognizes the explicitly selected default variant when its initial event was missed", async () => {
		state = productState(341531127, "patagonia", [
			{ id: 101, values: [{ es: "Rojo" }] }, { id: 102, values: [{ es: "Azul" }] },
		]);
		document.querySelector("section")!.insertAdjacentHTML("afterbegin", '<dl><dt>Color</dt><dd><button class="btn-variant" aria-pressed="true" title="Color Azul">Azul</button></dd></dl>');
		dispose = startPatagonia(runtime, vi.fn().mockResolvedValue(configuration));
		await ready(); field().value = "Pauli"; await click();
		expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({ cart: { items: [{ variant_id: 102 }] } });
	});

	it("ignores stale configuration after navigating to an unconfigured product", async () => {
		let resolve!: (config: PersonalizationConfig) => void;
		const load = vi.fn().mockImplementationOnce(() => new Promise<PersonalizationConfig>((done) => { resolve = done; }))
			.mockResolvedValue(DISABLED);
		dispose = startPatagonia(runtime, load);
		state = productState(42);
		listeners.get("location:updated")!(state);
		resolve(configuration);
		await vi.waitFor(() => expect(load).toHaveBeenCalledTimes(2));
		expect(field()).toBeNull();
		expect(runtime.send).not.toHaveBeenCalled();
	});

	it("preserves entered values when React remounts the purchase section, then cleans up on navigation", async () => {
		dispose = startPatagonia(runtime, vi.fn().mockResolvedValue(configuration));
		await ready(); field().value = "Pauli";
		markup(); await ready();
		expect(field().value).toBe("Pauli");
		state = { ...state, location: { page: { type: "home" } } } as NubeSDKState;
		listeners.get("location:updated")!(state);
		expect(field()).toBeNull();
		const nativeAdd = vi.fn(); button().addEventListener("click", nativeAdd);
		await click(); expect(nativeAdd).toHaveBeenCalledOnce();
	});

	it("does not interfere with other themes or products without fields", async () => {
		state = productState(1, "nuvem");
		const load = vi.fn().mockResolvedValue(DISABLED);
		dispose = startPatagonia(runtime, load);
		expect(load).not.toHaveBeenCalled();
		state = productState(); listeners.get("location:updated")!(state);
		await vi.waitFor(() => expect(load).toHaveBeenCalledOnce());
		expect(field()).toBeNull();
	});

	it("releases the button after timeout without retrying a possibly successful purchase", async () => {
		dispose = startPatagonia(runtime, vi.fn().mockResolvedValue(configuration));
		await ready(); vi.useFakeTimers(); field().value = "Pauli";
		await click(); vi.advanceTimersByTime(15000);
		expect(button().disabled).toBe(false);
		expect(document.body.textContent).toContain("Revisá el carrito");
		expect(runtime.send).toHaveBeenCalledTimes(1);
	});
    it("selects a named color and preserves it in the Patagonia cart",async()=>{
        dispose=startPatagonia(runtime,vi.fn().mockResolvedValue({...configuration,fields:[{
            ...configuration.fields[0],fieldType:'COLOR_SELECT',options:['Azul marinho','Branco'],colorOptions:[{label:'Azul marinho',color:'#123ABC'},{label:'Branco',color:'#FFFFFF'}]}]}));
        await ready();await click();expect(runtime.send).not.toHaveBeenCalled();
        document.querySelector<HTMLButtonElement>('.ncf-color-options button')!.click();await click();
        expect(vi.mocked(runtime.send).mock.calls[0][2]()).toMatchObject({cart:{items:[{properties:{Nombre:'Azul marinho'}}]}});
    });
    it("carries the correct variant image reference through the Patagonia cart", async () => {
        const images = {...configuration,fields:[{id:41,label:"Capa",propertyName:"Capa",fieldType:"IMAGE_SELECT" as const,required:true,
            maxLength:100,placeholder:null,validationPattern:null,options:["Floral"],
            imageOptions:[{label:"Floral",thumbnailUrl:"https://assets.test/thumb",imageUrl:"https://assets.test/large",productionVariantRefs:{"101":"signed-101","102":"signed-102"}}]}]};
        dispose=startPatagonia(runtime,vi.fn().mockResolvedValue(images));await vi.waitFor(()=>expect(document.querySelector("#ncf-patagonia-fields select")).not.toBeNull());
        await click();expect(runtime.send).not.toHaveBeenCalled();
        document.querySelector<HTMLButtonElement>("#ncf-patagonia-fields button[data-value='Floral']")!.click();await click();
        const update=vi.mocked(runtime.send).mock.calls[0][2];
        expect(update()).toMatchObject({cart:{items:[{properties:{Capa:"Floral",_ncf_image_41:"signed-101"}}]}});
    });

});
