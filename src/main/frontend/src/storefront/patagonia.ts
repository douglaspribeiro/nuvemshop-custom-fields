import { colorChoices } from './color-options';
import { changesFieldScope, personalizationAllowed, eventVariant, conflictsWithCart, fieldsForVariant } from "../shared/variants";
import { imageChoices } from "./image-options";
import { buyerUploadControl } from "./buyer-upload-dom";
import { createBuyerUploads } from "./buyer-uploads";
import type { NubeSDKState } from "@tiendanube/nube-sdk-types";
import { fetchConfigRequired, type PersonalizationConfig, type PersonalizationField } from "../shared/config";
import { messages } from "../shared/i18n";
import { langOf } from "../shared/i18n";
import { normalizedColor } from "../shared/properties";
import { configureTemporalInput, isTemporal, temporalRestrictionsHint } from "./temporal-fields";
import { type ValueMap, keyOf, toCartProperties, validate } from "./values";
import { conditionalPurchaseUnavailable, hasCartFieldConditions, visibleFields } from "./field-visibility";

type Listener = (state: NubeSDKState) => void;
type UploadControl = {field: PersonalizationField; control: ReturnType<typeof buyerUploadControl>};
/** Interface do barramento na página; diferente do NubeSDK recebido pelo Worker. */
export interface StorefrontRuntime {
	getState(): NubeSDKState;
	on(event: string, listener: Listener): void;
	off(event: string, listener: Listener): void;
	send(source: string, event: string, update: () => unknown): void;
}

import { quantityOptionsControl } from "./quantity-options-dom";

const SOURCE = "campos-personalizados-patagonia";
const SLOT = '[data-nubesdk-slot="before_product_detail_add_to_cart"]';
const ADD_TO_CART = '[data-component="product.add-to-cart"]';
const BUY = `${ADD_TO_CART}, [data-component="wallet.buy-now"]`;

/** Transição DOM para o Patagonia, que ainda não emite cart:before_update. */
export function startPatagonia(runtime: StorefrontRuntime, load = fetchConfigRequired,
	report: (reason: string, product: number | null) => void = () => {}) {
	let identity = "";
	let generation = 0;
    let refreshedGeneration = -1;
	let config: PersonalizationConfig | null = null;
	let productId: number | null = null;
	let variantId: number | null = null;
    let draftGeneration = 0;
	let container: HTMLDivElement | null = null;
	let scope: Element | null = null;
	let cartConflict: HTMLParagraphElement | null = null;
	let pending: { product: number; variant: number; button: HTMLButtonElement; disabled: boolean } | null = null;
	let timer: ReturnType<typeof setTimeout> | undefined;
	let disposed = false;
    let verifyingUploads=false;
    let checkingPolicy = false;
    const replaying = new WeakSet<HTMLButtonElement>();
	const controls = new Map<string, HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement>();
    let uploadControls = new Map<string, UploadControl>();
    const conditionalLabels = new Map<string, HTMLElement>();
    const checkboxGroups = new Map<string, HTMLInputElement[]>();
    const quantityGroups = new Map<string, ReturnType<typeof quantityOptionsControl>>();
    function syncFieldVisibility() {
        if (!config || conditionalLabels.size === 0) return;
        const active = visibleFields(config.fields, readValues());
        const activeKeys = new Set(active.map(keyOf));
        for (const [key, label] of conditionalLabels) {
            const input = controls.get(key)!;
            const visible = activeKeys.has(key);
            label.hidden = !visible;
            label.style.display = visible ? "flex" : "none";
            input.disabled = !visible;
            if (!visible) {
                input.value = "";
                input.setCustomValidity("");
            }
        }
    }

    function readValues(): ValueMap {
        return Object.fromEntries([...controls].map(([key, input]) => {
            const group = checkboxGroups.get(key);
            const quantities = quantityGroups.get(key);
            return [key, quantities ? quantities.read() : group ? group.filter(box => box.checked).map(box => box.value)
                : input instanceof HTMLInputElement && input.type === "checkbox" ? (input.checked ? input.value : "") : input.value];
        }));
    }
	const strings = () => langOf(config?.locale) === "pt" ? {
		variant: "Selecione a variação do produto antes de adicionar.",
		quantity: "Informe uma quantidade inteira maior que zero.",
		conflict: "Esta variante já está no carrinho com outros dados. Revise o carrinho antes de continuar.",
		pending: "Adicionando ao carrinho…",
		success: "Produto adicionado ao carrinho com a personalização.",
		failure: "Não foi possível adicionar o produto. Revise a disponibilidade e tente novamente.",
		timeout: "Não foi possível confirmar a inclusão. Confira o carrinho antes de tentar novamente.",
	} : {
		variant: "Seleccioná la variante del producto antes de agregarlo.",
		quantity: "Ingresá una cantidad entera mayor que cero.",
		conflict: "Esta variante ya está en el carrito con otros datos. Revisá el carrito antes de continuar.",
		pending: "Agregando al carrito…",
		success: "Producto agregado al carrito con la personalización.",
		failure: "No se pudo agregar el producto. Revisá la disponibilidad e intentá nuevamente.",
		timeout: "No se pudo confirmar la operación. Revisá el carrito antes de intentarlo nuevamente.",
	};
	function status(message: string) {
		const element = container?.querySelector<HTMLElement>('[role="status"]');
		if (element) element.textContent = message;
	}
	function release() {
		clearTimeout(timer);
		if (pending) pending.button.disabled = pending.disabled;
		pending = null;
	}
	function clearCartConflict() {
		cartConflict?.remove();
		cartConflict = null;
	}
	function reset() {
		release();
		clearCartConflict();
		scope?.removeAttribute("data-ncf-patagonia");
		container?.remove();
		container = null;
		scope = null;
		controls.clear();
        uploadControls.clear();
        conditionalLabels.clear();
        checkboxGroups.clear();
        quantityGroups.clear();
		config = null;
		variantId = null;
	}
    function updateVariant(next: number | null) {
        const changed = config && changesFieldScope(config, variantId, next);
        const changedUploadVariant = config?.variantRestricted && next !== variantId && uploadControls.size > 0;
        if (next !== variantId) clearCartConflict();
        variantId = next;
        const allowed = config && personalizationAllowed(config, variantId);
        if (changed || changedUploadVariant) {
            draftGeneration++;
            for (const {control} of uploadControls.values()) control.wrapper.dispatchEvent(new Event("ncf-upload-consumed"));
            uploadControls.clear();
            container?.remove();
            container = null;
            if (changed) {
                controls.clear();
                conditionalLabels.clear();
                checkboxGroups.clear();
                quantityGroups.clear();
            }
            if (!allowed) scope?.removeAttribute("data-ncf-patagonia");
        }
        render();
    }
    function selected(state: NubeSDKState) { if (state.eventPayload) updateVariant(eventVariant(state)); }
	function purchaseRoot() {
		return document.querySelector(SLOT)?.parentElement ?? document.querySelector(ADD_TO_CART)?.closest("section");
	}
	function variantFromControls(state: NubeSDKState, root = purchaseRoot()): number | null | undefined {
		const page = state.location?.page;
		if (page?.type !== "product") return null;
		// A seleção inicial pode ter sido emitida antes do carregamento do app.
		// Lê a seleção explícita do tema; não escolhe a primeira variante do catálogo.
		const controls = root?.querySelectorAll<HTMLButtonElement>("button.btn-variant[aria-pressed]");
		if (!controls?.length) return undefined;
		const buttons = [...controls].filter(button => button.getAttribute("aria-pressed") === "true");
		if (!buttons.length) return null;
		const selectedValues = buttons.map((button) => {
			const attribute = button.closest("dl")?.querySelector("dt")?.textContent?.trim();
			const prefix = attribute ? `${attribute} ` : "";
			return prefix && button.title.startsWith(prefix) ? button.title.slice(prefix.length) : null;
		});
		const matches = (page.data?.product?.variants ?? []).filter((variant) =>
			variant.values?.length === selectedValues.length && variant.values.every((value, index) =>
				selectedValues[index] != null && (typeof value === "string" ? value === selectedValues[index]
					: Object.values(value).includes(selectedValues[index]!))));
		return matches.length === 1 ? matches[0].id : null;
	}
	function render(previousUploads = uploadControls) {
		if (!config || (!config.paused && (!config.enabled || !config.fields.length))) return;
        if (variantId == null) variantId = variantFromControls(runtime.getState()) ?? null;
        if (!personalizationAllowed(config, variantId)) return;
        const activeFields = fieldsForVariant(config, variantId);
		const slot = document.querySelector(SLOT);
        if (config.paused && slot?.textContent?.includes(messages(config.locale).personalizationPaused)) {
            container?.remove(); container = null; return;
        }
        if (container?.isConnected) return;
		const buy = document.querySelector(ADD_TO_CART);
		const root = slot?.parentElement ?? buy?.closest("section");
		if (!root?.querySelector(BUY)) return;
		// Patagonia não cria o elemento do slot enquanto nenhum app SDK renderiza nele.
		let anchor = slot ?? buy;
		while (anchor?.parentElement && anchor.parentElement !== root) anchor = anchor.parentElement;
		if (!anchor || anchor.parentElement !== root) return;
		// O slot pertence ao React/SDK. Nosso nó fica adjacente, para clearSlot não apagá-lo.
		const previous = readValues();
		controls.clear();
        uploadControls = new Map();
        conditionalLabels.clear();
        checkboxGroups.clear();
        quantityGroups.clear();
		container = document.createElement("div");
		container.id = "ncf-patagonia-fields";
		container.className = "ncf-personalization";
		container.style.cssText = "display:flex;flex-direction:column;gap:12px;margin:12px 0";
        if (config.paused) {
            container.classList.add("ncf-paused-notice");
            container.setAttribute("role", "status");
            container.textContent = messages(config.locale).personalizationPaused;
            root.insertBefore(container, anchor);
            return;
        }
		// Comprar agora adiciona outro item sem properties. O fluxo personalizado passa pelo carrinho.
		const style = document.createElement("style");
		style.textContent = '[data-ncf-patagonia] [data-component="wallet.buy-now"]{display:none!important}';
		container.append(style);
		const color = normalizedColor(config.style?.productTextColor);
		if (color) container.style.color = color;
		if (activeFields.length > 1) {
            const heading = document.createElement("h3");
            heading.style.cssText = "margin:0;color:inherit;font-family:inherit;font-size:1.125em;line-height:1.35;font-weight:600";
            heading.textContent = messages(config.locale).personalizeProduct;
            container.append(heading);
        }
		if (activeFields.some(field => field.required)) {
            const legend = document.createElement("p");
            legend.style.cssText = "margin:0;font-size:13px;opacity:.8";
            legend.textContent = messages(config.locale).requiredLegend;
            container.append(legend);
        }
		activeFields.forEach((field, index) => {
            const key = keyOf(field);
            if (field.fieldType === "FILE_UPLOAD") {
                const previous = previousUploads.get(key);
                const control = previous && JSON.stringify(previous.field) === JSON.stringify(field) ? previous.control
                    : buyerUploadControl(runtime.getState().store.id, productId!, field, !config?.variantRestricted);
                uploadControls.set(key, {field, control});
                controls.set(key, control.value);
                container!.append(control.wrapper);
                return;
            }
            if (field.fieldType === "QUANTITY_SELECT") {
                const control = quantityOptionsControl(field, config?.locale, previous[key]);
                quantityGroups.set(key, control);
                if (control.validation) controls.set(key, control.validation);
                container!.append(control.wrapper); return;
            }
            if (field.fieldType === "CHECKBOX" && field.options.length) {
                const group = document.createElement("fieldset");
                group.style.cssText = "border:0;margin:0;padding:0;display:flex;flex-direction:column;gap:8px;min-width:0;color:inherit";
                const legend = document.createElement("legend");
                legend.textContent = field.label + (field.required ? " *" : ""); group.append(legend);
                const selected = previous[key];
                const boxes = [...new Set(field.options)].map(option => {
                    const label = document.createElement("label");
                    label.style.cssText = "display:flex;align-items:center;gap:8px;cursor:pointer";
                    const box = document.createElement("input"); box.type = "checkbox"; box.value = option;
                    box.checked = Array.isArray(selected) && selected.includes(option);
                    box.style.cssText = "width:20px;height:20px;min-height:20px;flex-shrink:0;accent-color:currentColor";
                    box.addEventListener("change", () => { controls.get(key)?.setCustomValidity(""); syncChoices(); });
                    const text = document.createElement("span"); text.textContent = option;
                    label.append(box, text); group.append(label); return box;
                });
                const counter = document.createElement("small"); counter.setAttribute("aria-live", "polite");
                if (field.minSelections != null || field.maxSelections != null) group.append(counter);
                function syncChoices() {
                    const count = boxes.filter(box => box.checked).length;
                    counter.textContent = messages(config?.locale).selectionCount(count, field.maxSelections)
                        + (field.minSelections ? " · " + messages(config?.locale).minSelections(field.minSelections) : "");
                    boxes.forEach(box => { box.disabled = !box.checked && field.maxSelections != null && count >= field.maxSelections; });
                }
                syncChoices();
                checkboxGroups.set(key, boxes); controls.set(key, boxes[0]);
                container!.append(group); return;
            }
			const label = document.createElement((field.fieldType === "IMAGE_SELECT" || field.fieldType === "COLOR_SELECT") ? "div" : "label");
			label.textContent = field.label + (field.required ? " *" : "");
			label.style.cssText = "display:flex;flex-direction:column;gap:4px";
			const input = document.createElement((field.fieldType === "SELECT" || field.fieldType === "IMAGE_SELECT" || field.fieldType === "COLOR_SELECT") ? "select"
				: field.fieldType === "TEXTAREA" ? "textarea" : "input");
			input.id = `ncf-patagonia-${index}`;
			input.name = `properties[${keyOf(field)}]`;
			input.className = "form-control";
			input.required = field.required;
			if (input instanceof HTMLSelectElement) {
				input.append(new Option(field.placeholder?.trim() || (langOf(config?.locale) === "pt" ? "Selecione uma opção" : "Seleccioná una opción"), ""));
				for (const option of field.options) input.append(new Option(option, option));
			} else {
				input.placeholder = field.placeholder ?? "";
				if (field.maxLength != null && field.maxLength >= 0) input.maxLength = field.maxLength;
			}
            if (input instanceof HTMLInputElement) configureTemporalInput(input, field);
			input.value = typeof previous[key] === "string" ? previous[key] : "";
            if (field.fieldType === "CHECKBOX" && input instanceof HTMLInputElement) {
                input.type = "checkbox";
                input.checked = Boolean(previous[key]);
                input.value = langOf(config?.locale) === "pt" ? "Sim" : "Sí";
                input.className = "ncf-checkbox";
                input.style.cssText = "width:20px;height:20px;min-height:20px;flex-shrink:0;accent-color:currentColor";
                label.style.cssText = "display:flex;flex-direction:row;align-items:center;gap:8px;cursor:pointer";
            }
			input.addEventListener("input", () => input.setCustomValidity(""));
			input.addEventListener("change", () => input.setCustomValidity(""));
			controls.set(keyOf(field), input);
            if (field.fieldType === "COLOR_SELECT" && input instanceof HTMLSelectElement) {
                input.setAttribute('aria-label',field.label);label.append(colorChoices(field,input));
            }
            if (field.fieldType === "IMAGE_SELECT" && input instanceof HTMLSelectElement) {
                input.setAttribute("aria-label",field.label);
                label.append(imageChoices(field,input,config?.locale));
            }
			if (field.fieldType === "CHECKBOX") label.prepend(input); else label.append(input);
            if (isTemporal(field.fieldType)) {
                const hintText = temporalRestrictionsHint(field, config?.locale);
                if (hintText) {
                    const hint = document.createElement("small");
                    hint.className = "ncf-temporal-help";
                    hint.textContent = hintText;
                    label.append(hint);
                }
            }
            if (field.visibilityCondition) conditionalLabels.set(key, label);
			container!.append(label);
		});
        container.addEventListener("change", syncFieldVisibility);
        syncFieldVisibility();
		const feedback = document.createElement("p");
		feedback.setAttribute("role", "status");
		feedback.setAttribute("aria-live", "polite");
		container.append(feedback);
		root.insertBefore(container, anchor);
		root.setAttribute("data-ncf-patagonia", "true");
		scope = root;
		report("patagonia_transition_rendered", productId);
	}
	async function sync() {
		if (disposed) return;
		const state = runtime.getState();
		const page = state.location?.page;
		const product = page?.type === "product" ? page.data?.product : null;
		const active = String(state.store?.theme ?? "").toLowerCase() === "patagonia";
		const next = active && product?.id && state.store?.id ? `${state.store.id}:${product.id}` : "";
		if (next === identity) { render(); return; }
		identity = next;
		const request = ++generation;
		reset();
		productId = product?.id ?? null;
		if (!next || !product) return;
		const variants = product.variants ?? [];
		const queryVariant = Number(new URL(window.location.href).searchParams.get("variant"));
		variantId = variants.length === 1 ? variants[0].id
			: variants.find((variant) => variant.id === queryVariant)?.id ?? null;
		selected(state);
		const loaded = await load(state.store.id, product.id).catch(() => null);
		if (disposed || request !== generation || refreshedGeneration === request) return;
		config = loaded;
		if (!config?.enabled || !config.fields.length) report("patagonia_transition_disabled", productId);
		render();
	}
	async function click(event: MouseEvent) {
		const button = event.target instanceof Element ? event.target.closest<HTMLButtonElement>(BUY) : null;
		if (!button || button.disabled || replaying.has(button)) return;
		const state = runtime.getState();
		const page = state.location?.page;
        if (page?.type !== "product" || state.store.theme?.trim().toLowerCase() !== "patagonia") return;
		const root = purchaseRoot();
        if (!root?.contains(button)) return;
        event.preventDefault();
        event.stopImmediatePropagation();
        if (`${state.store.id}:${page.data?.product?.id}` !== identity) {
            void sync();
            return;
        }
        if (checkingPolicy || pending || verifyingUploads) return;
        const request = generation, selected = variantId, shop = state.store.id;
        const requested = variantFromControls(state, root);
        const sameContext = () => {
            const latest = runtime.getState(), latestPage = latest.location?.page;
            return !disposed && generation === request && latest.store.id === shop && latestPage?.type === "product"
                && latestPage.data.product.id === page.data.product.id && (requested ?? variantId) === (requested ?? selected)
                && latest.store.theme?.trim().toLowerCase() === "patagonia"
                && button.isConnected && purchaseRoot() === root && variantFromControls(latest, root) === requested;
        };
        checkingPolicy = true;
        let policy: PersonalizationConfig;
        try {
            policy = await load(shop, page.data.product.id, 3500);
        } catch {
            if (sameContext()) showPurchaseNotice(root, button, strings().failure);
            return;
        } finally {
            checkingPolicy = false;
        }
        if (!sameContext()) return;
        refreshedGeneration = request;
        const replayNative = () => {
            clearCartConflict();
            replaying.add(button);
            try { button.click(); } finally { replaying.delete(button); }
        };
        const chosen = requested ?? variantId;
        const confirmed = requested !== null && page.data.product.variants?.some(variant => variant.id === chosen);
        let previousUploads = uploadControls;
        if (JSON.stringify(config) !== JSON.stringify(policy)) {
            if (chosen !== variantId || config?.variantRestricted !== policy.variantRestricted
                    || config?.independentVariants !== policy.independentVariants) previousUploads = new Map();
            uploadControls = new Map();
            config = policy;
            draftGeneration++;
            container?.remove();
            scope?.removeAttribute("data-ncf-patagonia");
            container = null;
        }
        if (chosen !== variantId) updateVariant(chosen);
        else render(previousUploads);
        if (!config?.enabled || !config.fields.length) {
            replayNative();
            return;
        }
        if (hasCartFieldConditions(config, confirmed ? chosen : null)) {
            showPurchaseNotice(root, button, conditionalPurchaseUnavailable(config.locale));
            return;
        }
		if (!personalizationAllowed(config, chosen)) {
			if (!conflictsWithCart(runtime.getState(), productId, chosen, {})) replayNative();
			else showPurchaseNotice(root, button, strings().conflict);
			return;
		}
        if (scope !== root || !container?.isConnected) return;
        clearCartConflict();
        const checkedVariant = variantId, checkedDraft = draftGeneration;
        const activeFields = fieldsForVariant(config, checkedVariant);
        const values = readValues();
		for (const input of controls.values()) input.setCustomValidity("");
		const errors = validate(activeFields, values, config.locale);
		for (const error of errors) controls.get(error.propertyName)?.setCustomValidity(error.message);
		if (errors.length) {
			const input = controls.get(errors[0].propertyName);
			input?.focus();
			input?.reportValidity();
			return;
		}
        if(activeFields.some(field=>field.fieldType === "FILE_UPLOAD")) {
            verifyingUploads=true;
            const checkedProduct=productId;
            try {
                const client=createBuyerUploads(state.store.id,productId!);
                await Promise.all(activeFields.filter(field=>field.fieldType === "FILE_UPLOAD").map(field=>client.ensure(String(values[keyOf(field)] || ""))));
            } catch(error) {status(error instanceof Error?error.message:"Reenvie o arquivo para continuar.");return;}
            finally{verifyingUploads=false;}
            if (!sameContext() || productId !== checkedProduct || variantId !== checkedVariant || draftGeneration !== checkedDraft) return;
        }
        const currentSelection = variantFromControls(state);
        if ((currentSelection ?? variantId) !== checkedVariant
                || (currentSelection === null && hasCartFieldConditions(config, null))) return;
		if (!variantId || !page.data.product.variants?.some((variant) => variant.id === variantId)) {
			status(strings().variant); return;
		}
		const quantityInput = root.querySelector<HTMLInputElement>('input[name="quantity"]');
		const quantity = quantityInput ? Number(quantityInput.value) : 1;
		if (!Number.isSafeInteger(quantity) || quantity < 1) { status(strings().quantity); return; }
		const item = { product_id: productId, variant_id: variantId, quantity, properties: toCartProperties(activeFields, values, variantId) };
        if (config.variantRestricted && conflictsWithCart(state, productId, variantId, item.properties)) {
            status(strings().conflict);
            return;
        }
		pending = { product: productId!, variant: variantId, button, disabled: button.disabled };
		button.disabled = true;
		status(strings().pending);
		timer = setTimeout(() => { release(); status(strings().timeout); }, 15000);
		try {
			report("patagonia_transition_add", productId);
			runtime.send(SOURCE, "cart:add", () => ({ cart: { items: [item] } }));
		} catch {
			release(); status(strings().failure);
		}
	}
    function showPurchaseNotice(root: Element, button: HTMLButtonElement, message: string) {
        if (container?.querySelector('[role="status"]')) {
            status(message);
            return;
        }
        clearCartConflict();
        cartConflict = document.createElement("p");
        cartConflict.className = "ncf-cart-conflict";
        cartConflict.setAttribute("role", "alert");
        cartConflict.textContent = message;
        let anchor: Element = button;
        while (anchor.parentElement && anchor.parentElement !== root) anchor = anchor.parentElement;
        root.insertBefore(cartConflict, anchor);
    }
	function finished(state: NubeSDKState, success: boolean) {
		const item = state.eventPayload as { product_id?: number; variant_id?: number } | undefined;
		if (!pending || item?.product_id !== pending.product || item.variant_id !== pending.variant) return;
		release();
        if(success) for(const element of container?.querySelectorAll(".ncf-field") ?? []) element.dispatchEvent(new Event("ncf-upload-consumed"));
		status(success ? strings().success : strings().failure);
		report(success ? "patagonia_transition_success" : "patagonia_transition_failed", productId);
	}
	const listeners: [string, Listener][] = [
		["location:updated", () => { void sync(); }],
		["page:loaded", () => { void sync(); }],
		["product:variant_selected", selected],
		["cart:add:success", (state) => finished(state, true)],
		["cart:add:fail", (state) => finished(state, false)],
	];
	for (const [event, listener] of listeners) runtime.on(event, listener);
	document.addEventListener("click", click, true);
	const observer = new MutationObserver(() => { void sync(); });
	observer.observe(document.documentElement, { childList: true, subtree: true });
	void sync();
	return () => {
		disposed = true;
		generation++;
		observer.disconnect();
		document.removeEventListener("click", click, true);
		for (const [event, listener] of listeners) runtime.off(event, listener);
		reset();
	};
}
