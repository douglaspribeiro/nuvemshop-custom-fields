import { changesFieldScope, conflictsWithCart, eventVariant, fieldsForVariant, personalizationAllowed } from "../shared/variants";
import { Button, Column, NumberField, Select, Text } from "@tiendanube/nube-sdk-jsx";
import type { NubeComponent, NubeSDK, NubeSDKState } from "@tiendanube/nube-sdk-types";
import {
	DISABLED,
	type PersonalizationConfig,
	appOrigin,
	fetchConfig,
	fetchConfigRequired,
	safeState,
	storeId,
} from "../shared/config";
import { normalizedColor, normalizeProperties } from "../shared/properties";
import { messages } from "../shared/i18n";
import { createCartImageRenderer } from "./cart-images";
import { PersonalizationFields, SDK_MARKER_ID } from "./PersonalizationFields";
import { LIVE_PREVIEW_SLOT, livePreview, previewImages, previewUsesField } from "./LivePreview";
import { createBuyerPhotoPreview, verifyUnseenImages } from "./BuyerPhotoPreview";
import { buyerUploadField, resetBuyerUploadFields } from "./BuyerUploadField";
import { createBuyerUploads } from "./buyer-uploads";
import { type FieldError, type ValueMap, hasAnyValue, keyOf, toCartProperties, validate } from "./values";
import { clearHiddenAnswers, conditionalPurchaseUnavailable, hasCartFieldConditions, hasFieldConditions, visibleFields } from "./field-visibility";
import { installQuickBuy } from "./quick-buy";
import { createCartAdder } from "./cart-add";
import { createComplements, fetchComplements } from "./complements";
import { reportScriptExecution } from "../shared/script-telemetry";

const SLOT = "before_product_detail_add_to_cart";
const COMPOSITION_PROPERTY = "_ncf_composition_v1";

type BeforeUpdatePayload = {
	request_id?: string;
	action?: "ADD" | "REMOVE";
	item?: {
		product_id?: number | null;
		variant_id?: number | null;
		previous_quantity?: number;
		new_quantity?: number;
	};
};

let config: PersonalizationConfig = DISABLED;
let store: number | null = null;
let productId: number | null = null;
let variantId: number | null = null;
/** Variant controlled by our Patagonia action. The theme does not expose its initial choice to the SDK. */
let directVariantId: number | null = null;
let values: ValueMap = {};
let errors: FieldError[] = [];
let textColor: string | undefined;

let verifyingUploads = false;
let cartAdder: ReturnType<typeof createCartAdder>;
let complements: ReturnType<typeof createComplements>;
let reportedNativeGate = false;
let draftGeneration = 0;
let conditionRevision = 0;
let productGeneration = 0;
let purchasePolicyRequest = 0;
let appliedPurchasePolicyRequest = 0;
let directPending = false;
let directPolicyPending = false;
let directQuantity = 1;
let directMessage = "";
let submitted: { product: number; variant: number | undefined; generation: number;
    values: string; properties: Record<string, string> } | null = null;



let inFlightProduct: number | null = null;
let previewRendered = false;
let previewFace = 0;
let photoPreview: ReturnType<typeof createBuyerPhotoPreview>;

function draftFingerprint() {
    return JSON.stringify([values, photoPreview.adjustments()]);
}

/** Ultimo desfecho do syncProduct, enviado no beacon de diagnostico. */
let outcome = "boot";

export function App(nube: NubeSDK) {
	reportScriptExecution("storefront-sdk");
	// Sem este opt-in a plataforma nunca dispara cart:before_update.
	nube.send("config:set", () => ({ config: { handle_cart_before_update: true } }));
    cartAdder = createCartAdder(nube);
    photoPreview = createBuyerPhotoPreview(nube);
    complements = createComplements(nube, cartAdder, () => render(nube));
    const quickBuy = installQuickBuy(nube, cartAdder);

	startDiagnostics(nube);
    const renderCartImages = createCartImageRenderer(nube);
    void renderCartImages(safeState(nube));
    void quickBuy.syncCatalog(safeState(nube));

	// Tres gatilhos de proposito. O script roda com event=onfirstinteraction, entao sobe
	// depois da pagina montada: `location:updated` pode nunca disparar (nada navegou) e o
	// getState() imediato pode ainda nao estar hidratado. `page:loaded` e o sinal oficial
	// de "SDK pronto". syncProduct e idempotente, then chamar de varios lugares e seguro.
	void syncProduct(nube, safeState(nube));
	nube.on("page:loaded", (state) => { void syncProduct(nube, state); void renderCartImages(state); void quickBuy.syncCatalog(state); });
	nube.on("location:updated", (state) => { quickBuy.locationChanged(); void syncProduct(nube, state); void renderCartImages(state); void quickBuy.syncCatalog(state); });
    nube.on("cart:update", state => {
        complements.cartUpdated(state);
        void renderCartImages(state);
    });
	nube.on("product:variant_selected", (state) => {
		const selected = eventVariant(state);
        if (selected != null) {
            setVariant(nube, selected);
        }
	});
    nube.on("cart:before_update", (state) => {
        const payload = state.eventPayload as BeforeUpdatePayload | undefined;
        const itemProduct = payload?.item?.product_id;
        const page = state.location?.page;
        if (payload?.action === "ADD" && page?.type === "product"
            && (itemProduct == null || itemProduct === page.data.product.id)) {
            return refreshPurchasePolicy(nube, state);
        }
        if (!quickBuy.intercept(state)) gate(nube, state);
    });
	nube.on("cart:add:success", (state) => {
        void renderCartImages(state);
        if (complements.finished(state, true)) return;
        quickBuy.finished(state, true);
        const added = state.eventPayload as {product_id?: number; variant_id?: number; properties?: unknown} | undefined;
        const sent = submitted;
        // Native additions and late acknowledgements must never erase an unsent draft.
        if (!sent || added?.product_id !== sent.product || added?.variant_id !== sent.variant
            || sent.product !== productId || sent.variant !== selectedVariantId(nube) || sent.generation !== draftGeneration) return;
        submitted = null;
        directPending = false;
        const matches = (raw: unknown) => {
            const properties = new Map(normalizeProperties(raw, {includeInternal: true}).map(property => [property.name, property.value]));
            return Object.entries(sent.properties).every(([key, value]) => properties.get(key) === value);
        };
        const confirmed = matches(added.properties) || (!!sent.properties[COMPOSITION_PROPERTY]
            && (state.cart?.items ?? []).filter(item => item.product_id === sent.product && item.variant_id === sent.variant
                && matches(item.properties)).length === 1);
        if (!confirmed || sent.values !== draftFingerprint()) {
            directMessage = config.locale.startsWith("es")
                ? "Revisá la personalización en el carrito. Conservamos los datos ingresados."
                : "Confira a personalização no carrinho. Mantivemos os dados preenchidos.";
            render(nube);
            return;
        }
        clearPurchasedValues(nube);
        directMessage = config.locale.startsWith("es") ? "Revisá la personalización en el carrito." : "Confira a personalização no carrinho.";
        void renderCartImages(state);
        render(nube);
	});
	nube.on("cart:add:fail", (state) => {
        if (complements.finished(state, false)) return;
        const failed=state.eventPayload as {product_id?:number;variant_id?:number}|undefined;
        cartAdder.settle(failed?.product_id,failed?.variant_id);
        quickBuy.finished(state, false);
        submitted = null;
        directPending = false;
        directMessage = config.locale.startsWith("es") ? "No pudimos agregar el producto. Revisá el carrito antes de intentar nuevamente." : "Não foi possível adicionar o produto. Confira o carrinho antes de tentar novamente.";
        render(nube);
	});
}

function clearPurchasedValues(nube: NubeSDK) {
    if (store && productId && config.fields.some(field => field.fieldType === "FILE_UPLOAD")) {
        resetBuyerUploadFields(nube, store, productId, config.variantRestricted);
        if (!config.variantRestricted) {
            const uploads = createBuyerUploads(store, productId, nube.getBrowserAPIs().asyncSessionStorage);
            for (const field of config.fields.filter(field => field.fieldType === "FILE_UPLOAD")) void uploads.forget(field);
        }
    }
    values = {};
    photoPreview.clear();
    errors = [];
}

async function syncProduct(nube: NubeSDK, state: NubeSDKState | null) {
	const page = state?.location?.page;
	if (!state || page?.type !== "product") {
		outcome = state ? `page_type_${page?.type ?? "unknown"}` : "no_state";
		clear(nube);
		return;
	}

	const nextStore = storeId(state);
	const nextProduct = page.data?.product?.id ?? null;
	if (!nextStore || !nextProduct) {
		outcome = !nextStore ? "no_store_id" : "no_product_id";
		clear(nube);
		return;
	}

	if (nextStore === store && nextProduct === productId && inFlightProduct !== nextProduct) {
		render(nube);
		outcome = "rendered";
		return;
	}

	// Tres gatilhos podem chamar isto quase juntos; sem o guard sao dois fetch e o
	// segundo zera os valores que o cliente ja digitou.
	if (inFlightProduct === nextProduct && store === nextStore) {
		return;
	}

	complements.reset();
	config = DISABLED;
	textColor = undefined;
	store = nextStore;
	productId = nextProduct;
	variantId = readVariantId(state);
	directVariantId = variantId ?? initialVariantId(state);
	values = {};
	errors = [];
    draftGeneration++; productGeneration++; submitted = null;
    directPending = false; directPolicyPending = false; directQuantity = 1; directMessage = "";

    const loadProductGeneration = productGeneration;
    inFlightProduct = nextProduct;
    nube.clearSlot(SLOT);
    clearLivePreview(nube);
    const nextConfig = await fetchConfig(nextStore, nextProduct);
    if (loadProductGeneration !== productGeneration) return;
    inFlightProduct = null;
    config = nextConfig;
	textColor = normalizedColor(config.style?.productTextColor);
	render(nube);
    outcome = config.paused ? "config_paused" : config.enabled ? "rendered" : "config_disabled";
    if (!config.complements) return;
    const catalog = await fetchComplements(nextStore, nextProduct);
    if (catalog && loadProductGeneration === productGeneration) {
        complements.reset(catalog);
        render(nube);
    }
}

function setVariant(nube: NubeSDK, next: number | null) {
    const previous = selectedVariantId(nube);
    variantId = next;
    if (isPatagonia(nube)) directVariantId = next;
    directMessage = "";
    errors = [];
    if (changesFieldScope(config, previous, next)) {
        draftGeneration++;
        submitted = null;
        directPending = false;
        clearPurchasedValues(nube);
    }
    render(nube);
}

function clearLivePreview(nube: NubeSDK) {
    previewFace = 0;
    photoPreview.clear();
    if (!previewRendered) return;
    previewRendered = false;
    nube.clearSlot(LIVE_PREVIEW_SLOT);
}

function renderLivePreview(nube: NubeSDK) {
    if (!personalizationAllowed(config, selectedVariantId(nube))) {
        clearLivePreview(nube);
        return;
    }
    const generation = draftGeneration;
    const selected = selectedVariantId(nube);
    const photoContext = store && productId ? {store, product: productId, variant: selected,
        locale: config.locale, refresh: () => renderLivePreview(nube)} : undefined;
    const component = livePreview(config, values, previewFace, next => {
        if (generation !== draftGeneration || previewFace === next) return;
        previewFace = next;
        renderLivePreview(nube);
    }, selected, photoContext ? (face, index, area, label, value, optionUrl) =>
        photoPreview.render(photoContext, face, index, area, label, value, optionUrl) : undefined);
    if (!component) {
        clearLivePreview(nube);
        return;
    }
    // The preview has its own slot because replacing the form during input would lose focus.
    nube.render(LIVE_PREVIEW_SLOT, component);
    previewRendered = true;
}

function render(nube: NubeSDK) {
    renderLivePreview(nube);
    const extraFields = complements.fields();
    if (!config.enabled && !config.paused && !extraFields) { nube.clearSlot(SLOT); return; }
    const renderProduct = productId;
    const renderGeneration = draftGeneration;
    const allowed = personalizationAllowed(config, selectedVariantId(nube));
    if (!allowed && !isPatagonia(nube) && !extraFields && !directMessage) { nube.clearSlot(SLOT); return; }
    const scopedFields = fieldsForVariant(config, selectedVariantId(nube));
    const activeFields = allowed ? visibleFields(scopedFields, values) : [];
    const revision = conditionRevision;
    clearHiddenAnswers(scopedFields, activeFields, values);
    const fields = config.enabled && allowed ? <PersonalizationFields
			fields={activeFields}
			errors={errors}
			color={textColor}
            values={values}
            locale={config.locale}
            upload={field => buyerUploadField(nube,store!,productId!,field,String(values[field.propertyName || field.label] || ""),value => {
                if(productId!==renderProduct || draftGeneration!==renderGeneration) return;
                const key = field.propertyName || field.label;
                if (value !== values[key]) {
                    photoPreview.clear(field.id);
                    values[key] = value;
                    if (previewUsesField(config, previewFace, key)) renderLivePreview(nube);
                }
                errors = errors.filter(error => error.propertyName !== key);
            }, () => render(nube), !config.variantRestricted)}
			onValueChange={(key, value, refresh = true) => {
                if (productId !== renderProduct || draftGeneration !== renderGeneration) return;
                const optionField = activeFields.find(field => field.fieldType === "IMAGE_SELECT"
                    && (field.propertyName || field.label) === key);
                if (optionField) {
                    if (!optionField.imageOptions?.some(option => option.label === value)) value = "";
                    if (optionField.id != null && values[key] !== value) photoPreview.clear(optionField.id);
                }
                if (hasFieldConditions(scopedFields)) {
                    const field = activeFields.find(candidate => keyOf(candidate) === key);
                    if (!field || (field.visibilityCondition && revision !== conditionRevision)) return;
                    values[key] = value;
                    const next = visibleFields(scopedFields, values);
                    clearHiddenAnswers(scopedFields, next, values);
                    const nextKeys = new Set(next.map(keyOf));
                    errors = errors.filter(error => error.propertyName !== key && nextKeys.has(error.propertyName));
                    if (next.length !== activeFields.length || next.some((item, index) => item !== activeFields[index])) {
                        conditionRevision++;
                        render(nube);
                        return;
                    }
                } else {
                    values[key] = value;
                    errors = errors.filter(error => error.propertyName !== key);
                }
                if (refresh) render(nube);
                else if (previewUsesField(config, previewFace, key)) renderLivePreview(nube);
			}}
        /> : config.paused ? <Text>{messages(config.locale).personalizationPaused}</Text> : <Column gap={0} />;
    const content = <Column id={config.enabled ? undefined : SDK_MARKER_ID} gap={8}>{fields}{extraFields ?? <Column gap={0} />}
        {!isPatagonia(nube) && directMessage ? <Text>{directMessage}</Text> : <Column gap={0} />}
    </Column>;
    if (!isPatagonia(nube) || (!config.enabled && !extraFields)) {
        nube.render(SLOT, extraFields || config.paused || directMessage ? content : fields);
        return;
    }
    const locale = complements.locale() ?? config.locale;
    const es = locale.startsWith("es");
    const addLabel = extraFields || !allowed ? (es ? "Agregar al carrito" : "Adicionar ao carrinho")
        : (es ? "Agregar con personalización" : "Adicionar com personalização");
    const state = safeState(nube);
    const variants = productVariants(state);
    const selected = variants.find(variant => variant.id === directVariantId) ?? variants[0];
    const selectedValues = selected?.values?.map(value => localized(value, locale)) ?? [];
    const attributes = productAttributeLabels(state, selectedValues.length, locale);
    const variantSelectors = selected && variants.length > 1 ? attributes.map((label, index) => {
            const choices = [...new Set(variants.filter(variant => variant.values.every((value, valueIndex) =>
                valueIndex === index || localized(value, locale) === selectedValues[valueIndex]))
                .map(variant => localized(variant.values[index], locale)).filter(Boolean))];
            return <Select name={`ncf-variant-${index}`} label={label} value={selectedValues[index] ?? ""}
                options={choices.map(value => ({label: value, value}))}
                disabled={directPending} onChange={event => {
                    const matched = variants.find(variant => variant.values.every((value, valueIndex) =>
                        localized(value, locale) === (valueIndex === index ? event.value : selectedValues[valueIndex])));
                    if (matched) { setVariant(nube, matched.id); }
                }} />;
        }) : [];
    // The SDK renderer does not flatten a dynamic JSX array. Build the children array explicitly.
    const variantControls: NubeComponent = selected && variants.length > 1
        ? {type: "col", gap: 8, children: [<Text>{es ? "Variante del producto" : "Variação do produto"}</Text>, ...variantSelectors]}
        : {type: "col", gap: 0, children: []};
    nube.render(SLOT, <Column gap={8}>{content}
        {variantControls}
        {!extraFields && allowed ? <Text>{es ? "Completá los datos y usá este botón para agregar tu producto personalizado." : "Preencha os dados e use este botão para adicionar seu produto personalizado."}</Text> : <Column gap={0} />}
        <NumberField name="ncf-personalized-quantity" label={extraFields ? (es ? "Cantidad del producto" : "Quantidade do produto") : (es ? "Cantidad personalizada" : "Quantidade personalizada")}
            min={1} step={1} value={directQuantity} disabled={directPending}
            onChange={event => { directQuantity = Number(event.value); }} />
        <Button ariaLabel={addLabel} disabled={directPending || complements.pending() || complements.review()} onClick={() => {
            if (productId !== renderProduct || draftGeneration !== renderGeneration || directPending || directPolicyPending) return;
            const selectedId = selectedVariantId(nube);
            if (!Number.isSafeInteger(directQuantity) || directQuantity < 1 || selectedId == null) {
                directMessage = es ? "Seleccioná una variante y una cantidad entera mayor que cero." : "Selecione uma variação e uma quantidade inteira maior que zero.";
                render(nube); return;
            }
            const state = safeState(nube);
            if (!state) return;
            directMessage = "";
            return refreshPurchasePolicy(nube, {...state, eventPayload: {action: "ADD", item: {product_id: productId, variant_id: selectedId,
                previous_quantity: 0, new_quantity: directQuantity}}} as NubeSDKState, true);
        }}>{directPending ? (es ? "Agregando…" : "Adicionando…") : addLabel}</Button>
        <Text>{directMessage}</Text>
    </Column>);
}

function isPatagonia(nube: NubeSDK): boolean {
    return safeState(nube)?.store?.theme?.trim().toLowerCase() === "patagonia";
}

function clear(nube: NubeSDK) {
    complements.reset();
    inFlightProduct = null;
	config = DISABLED;
	productId = null;
	variantId = null;
	directVariantId = null;
	values = {};
	errors = [];
    draftGeneration++; productGeneration++; submitted = null;
    directPending = false; directPolicyPending = false; directQuantity = 1; directMessage = "";
	nube.clearSlot(SLOT);
    clearLivePreview(nube);
}

function cartRequestHasConditions(state: NubeSDKState | null, variant: number | null | undefined): boolean {
    const page = state?.location?.page;
    const variants = page?.type === "product" && page.data.product.id === productId
        ? page.data.product.variants ?? [] : [];
    const requested = variant ?? (variants.length === 1 ? variants[0].id : null);
    return hasCartFieldConditions(config, variants.some(item => item.id === requested) ? requested : null);
}

async function refreshPurchasePolicy(nube: NubeSDK, state: NubeSDKState, direct = false) {
    const payload = state.eventPayload as BeforeUpdatePayload;
    if (!direct && !payload.request_id) return;
    const shop = storeId(state), page = state.location?.page;
    const product = page?.type === "product" ? page.data.product.id : null;
    if (!shop || !product || store !== shop || productId !== product || inFlightProduct != null) {
        respond(nube, payload.request_id, false, "personalization_fields_loading");
        return;
    }
    const generation = productGeneration, selected = selectedVariantId(nube);
    const request = ++purchasePolicyRequest;
    const current = () => {
        const latest = safeState(nube), currentPage = latest?.location?.page;
        return productGeneration === generation && storeId(latest) === shop
            && currentPage?.type === "product" && currentPage.data.product.id === product
            && selectedVariantId(nube) === selected;
    };
    if (direct) directPolicyPending = true;
    let policy: PersonalizationConfig;
    try {
        policy = await fetchConfigRequired(shop, product, 3500);
    } catch {
        if (current()) {
            directMessage = config.locale.startsWith("es")
                ? "No pudimos verificar la personalización. Intentá nuevamente."
                : "Não foi possível conferir a personalização. Tente novamente.";
            render(nube);
        }
        respond(nube, payload.request_id, false, "personalization_policy_unavailable");
        return;
    } finally {
        if (direct && generation === productGeneration) directPolicyPending = false;
    }
    if (!current() || request < appliedPurchasePolicyRequest) {
        respond(nube, payload.request_id, false, "personalization_context_changed");
        return;
    }
    appliedPurchasePolicyRequest = request;
    if (JSON.stringify(config) !== JSON.stringify(policy)) {
        config = policy;
        textColor = normalizedColor(config.style?.productTextColor);
        const active = new Set(fieldsForVariant(config, selected).map(keyOf));
        for (const key of Object.keys(values)) if (!active.has(key)) delete values[key];
        errors = errors.filter(error => active.has(error.propertyName));
        draftGeneration++;
        render(nube);
    }
    // The conditional guard stays ahead of the product/variant/delta matcher (#32).
    if (!direct && !cartRequestHasConditions(state, payload.item?.variant_id) && cartAdder.claim(payload)) {
        respond(nube, payload.request_id, true);
        return;
    }
    gate(nube, state, direct);
}

/**
 * Intercepta a adicao nativa ao carrinho. `properties` nao pode ser anexada ao
 * evento nativo, entao cancelamos e reemitimos via `cart:add`, que aceita properties.
 * As propriedades persistidas identificam as diferentes personalizações da mesma variante.
 */
function gate(nube: NubeSDK, state: NubeSDKState | null, direct = false) {
	const payload = (state?.eventPayload ?? null) as BeforeUpdatePayload | null;
	const requestId = payload?.request_id;
	if (!requestId && !direct) {
		return;
	}
	if (!direct && !reportedNativeGate) {
		reportedNativeGate = true;
		report(store, productId, "cart_before_update_received");
	}

	if (payload?.action !== "ADD") {
		respond(nube, requestId, true);
		return;
	}

	const itemProductId = payload.item?.product_id ?? null;
	if (itemProductId != null && productId != null && itemProductId !== productId) {
		respond(nube, requestId, true);
		return;
	}

    if (cartRequestHasConditions(state, payload.item?.variant_id ?? (direct ? directVariantId : null))) {
        directMessage = conditionalPurchaseUnavailable(config.locale);
        respond(nube, requestId, false, "conditional_cart_requires_supported_path");
        render(nube);
        return;
    }

    if (complements.pending() || complements.review()) {
        respond(nube, requestId, false, "complements_cart_review");
        return;
    }
    if (inFlightProduct != null) {
        respond(nube, requestId, false, "personalization_fields_loading");
        return;
    }
    if (!direct && !config.enabled && !complements.hasSelection()) {
        respond(nube, requestId, true);
        return;
    }

    const requestedVariant = payload.item?.variant_id ?? (direct ? directVariantId : variantId);
    const eligibleVariant = config.variantRestricted && !productVariants(state).some(variant => variant.id === requestedVariant)
        ? null : requestedVariant;
    if (config.variantRestricted && !direct && variantId !== eligibleVariant) setVariant(nube, eligibleVariant);
    const activeFields = fieldsForVariant(config, eligibleVariant);
    const found = validate(activeFields, values, config.locale);
	if (found.length > 0) {
		errors = found;
		render(nube);
		respond(nube, requestId, false, "validation_failed");
		return;
	}

	const properties = toCartProperties(activeFields, values, eligibleVariant);
    const revision = personalizationAllowed(config, eligibleVariant) && state?.location?.page?.type === "product" ? config.livePreviewRevision : undefined;
    const photoContext = revision && store && productId ? {
        store, product: productId, variant: payload.item?.variant_id ?? selectedVariantId(nube),
    } : undefined;
    const photoUploads = photoContext ? previewImages(config, values) : [];
    const photoReadiness = () => photoContext ? photoPreview.readiness(photoContext, photoUploads) : undefined;
    const showPhotoError = () => {
        directMessage = messages(config.locale).livePreviewPhoto.wait;
        render(nube);
    };
    if (photoReadiness()?.blocked) {
        showPhotoError();
        respond(nube, requestId, false, "preview_image_unavailable");
        return;
    }
    if (!revision && config.variantRestricted && config.fields.length && conflictsWithCart(state, productId, requestedVariant ?? variantId, properties)) {
        const conflictMessage = config.locale.startsWith("es")
            ? "Esta variante ya está en el carrito con otros datos. Revisá el carrito antes de continuar."
            : "Esta variante já está no carrinho com outros dados. Revise o carrinho antes de continuar.";
        directMessage = conflictMessage;
        errors = activeFields.length ? [{ propertyName: activeFields[0].propertyName || activeFields[0].label, label: activeFields[0].label,
            message: conflictMessage }] : [];
        render(nube); respond(nube, requestId, false, "personalization_cart_conflict"); return;
    }

    const uploads = activeFields.filter(field => field.fieldType === "FILE_UPLOAD" && values[field.propertyName || field.label]);
    if (uploads.length || revision) {
        respond(nube, requestId, false, revision ? "confirming_composition" : "validating_uploads");
        if (verifyingUploads || !store || !productId) return;
        verifyingUploads = true;
        const checkedStore = store;
        const checkedProduct = productId;
        const checkedGeneration = draftGeneration;
        const checkedVariant = selectedVariantId(nube);
        const variant = payload.item?.variant_id ?? checkedVariant;
        const checkedValues = draftFingerprint();
        const adjustments = photoPreview.adjustments();
        const current = () => store === checkedStore && productId === checkedProduct
            && draftGeneration === checkedGeneration && selectedVariantId(nube) === checkedVariant
            && draftFingerprint() === checkedValues;
        const client = uploads.length
            ? createBuyerUploads(checkedStore, checkedProduct, nube.getBrowserAPIs().asyncSessionStorage) : null;
        void Promise.all(activeFields.filter(field => field.fieldType === "FILE_UPLOAD")
            .map(field => client?.ensure(String(values[field.propertyName || field.label] || ""))))
            .then(async () => {
                if (!current()) return;
                if (revision) {
                    if (!variant) throw new Error();
                    const headers: Record<string, string> = {"Content-Type": "application/json"};
                    const token = client ? await client.sessionToken() : undefined;
                    if (token) headers["X-Upload-Session"] = token;
                    if (!current()) return;
                    const readiness = photoReadiness();
                    if (readiness?.blocked) { showPhotoError(); return; }
                    if (readiness?.unchecked.length) {
                        const verified = await verifyUnseenImages(checkedStore, readiness.unchecked, token).catch(() => false);
                        if (!current()) return;
                        if (!verified || photoReadiness()?.blocked) { showPhotoError(); return; }
                    }
                    const response = await fetch(`${appOrigin()}/public/stores/${checkedStore}/buyer-uploads/composition`, {
                        method: "POST", credentials: "omit", headers,
                        body: JSON.stringify({productId: checkedProduct, variantId: variant, revision, properties, ...(adjustments.length ? {adjustments} : {})}),
                    });
                    if (!response.ok) throw new Error();
                    const {reference} = await response.json();
                    if (typeof reference !== "string" || !/^NCF-FILE:[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(reference)) {
                        throw new Error();
                    }
                    properties[COMPOSITION_PROPERTY] = reference;
                }
                if (current()) {
                    if (photoReadiness()?.blocked) { showPhotoError(); return; }
                    errors = [];
                    directMessage = "";
                    reissue(nube, payload, properties);
                }
            })
            .catch(error => {
                if (!current()) return;
                if (revision) {
                    directMessage = config.locale.startsWith("es")
                        ? "No pudimos confirmar la vista previa. Actualizá la página o volvé a intentarlo."
                        : "Não foi possível confirmar a prévia. Atualize a página ou tente novamente.";
                } else {
                    errors = activeFields.filter(field => field.fieldType === "FILE_UPLOAD").map(field => ({propertyName: field.propertyName || field.label, label: field.label,
                        message: error instanceof Error ? error.message : "Reenvie o arquivo para continuar."}));
                }
                render(nube);
            })
            .finally(() => { verifyingUploads = false; });
        return;
    }

	if (!direct && !hasAnyValue(properties) && !complements.hasSelection()) {
		respond(nube, requestId, true);
		return;
	}

	errors = [];
	directMessage = "";
	respond(nube, requestId, false, "reissued_with_properties");
	reissue(nube, payload, properties);
}

function respond(nube: NubeSDK, requestId: string | undefined, proceed: boolean, reason?: string) {
    if (!requestId) return;
	nube.send("cart:before_update:result", () => ({
		eventPayload: { request_id: requestId, proceed, reason },
	}));
}

function reissue(
	nube: NubeSDK,
	payload: BeforeUpdatePayload,
	properties: Record<string, string>,
) {
	const product_id = payload.item?.product_id ?? productId;
	if (product_id == null) {
		return;
	}
	const previous = payload.item?.previous_quantity ?? 0;
	const next = payload.item?.new_quantity ?? previous + 1;
	const quantity = Math.max(1, next - previous);
	const variant_id = payload.item?.variant_id ?? selectedVariantId(nube) ?? undefined;

    if (!variant_id) {
        directMessage = (complements.locale() ?? config.locale).startsWith("es")
            ? "Selecciona una variante para continuar." : "Selecione uma variação para continuar.";
        render(nube);
        return;
    }
    const sentValues = draftFingerprint();
    if (complements.add({product_id, variant_id, quantity, properties}, () => {
        if (sentValues === draftFingerprint()) clearPurchasedValues(nube);
    })) return;
    submitted = {product: product_id, variant: variant_id, generation: draftGeneration,
        values: sentValues, properties: {...properties}};
    if (!payload.request_id && isPatagonia(nube)) { directPending = true; render(nube); }
    cartAdder.add({product_id, variant_id, quantity, properties});
}

function readVariantId(state: NubeSDKState | null): number | null {
	const selected = eventVariant(state);
    if (selected != null) return selected;
	const page = state?.location?.page;
	if (page?.type === "product") {
		const variants = page.data?.product?.variants ?? [];
        try {
            const selected = Number(new URL(state!.location.url).searchParams.get("variant"));
            if (variants.some(v => v.id === selected)) return selected;
        } catch { /* The SDK may not provide a URL before hydration. */ }

		if (variants.length === 1) {
			return variants[0]?.id ?? null;
		}
	}
	return null;
}

function productVariants(state: NubeSDKState | null) {
    const page = state?.location?.page;
    return page?.type === "product" ? [...(page.data.product.variants ?? [])]
        .sort((left, right) => left.position - right.position) : [];
}

function initialVariantId(state: NubeSDKState | null): number | null {
    return productVariants(state)[0]?.id ?? null;
}

function selectedVariantId(nube: NubeSDK): number | undefined {
    return isPatagonia(nube) ? directVariantId ?? undefined : variantId ?? undefined;
}

function localized(value: unknown, locale: string): string {
    if (typeof value === "string") return value;
    if (!value || typeof value !== "object") return "";
    const labels = value as Record<string, unknown>;
    const preferred = labels[locale] ?? labels[locale.split("-")[0]] ?? Object.values(labels).find(label => typeof label === "string");
    return typeof preferred === "string" ? preferred : "";
}

function productAttributeLabels(state: NubeSDKState | null, count: number, locale: string): string[] {
    const page = state?.location?.page;
    const attributes = page?.type === "product" ? page.data.product.attributes ?? [] : [];
    return Array.from({length: count}, (_, index) => localized(attributes[index], locale)
        || (locale.startsWith("es") ? `Opción ${index + 1}` : `Opção ${index + 1}`));
}

/**
 * Instrumento temporario de rollout. Escuta tudo, acumula os nomes dos eventos e manda
 * UM beacon com o desfecho do syncProduct. Serve para responder, pelos logs do app, se o
 * App subiu e quais eventos a plataforma entregou — sem isso o debug e cego.
 * Remover quando o storefront estiver estavel.
 */
function startDiagnostics(nube: NubeSDK) {
	const seen = new Set<string>();
	// O nome do evento vem no SEGUNDO parametro do listener, nao no state.
	nube.on("*", (_state, event) => {
		seen.add(String(event));
	});
	if (typeof setTimeout !== "function") {
		return;
	}
	setTimeout(() => {
		report(store, productId, outcome, Array.from(seen).sort().join("|"));
	}, 5000);
}

/** Telemetria best-effort no endpoint que o script legado ja usa. */
function report(
	storeIdValue: number | null,
	product: number | null,
	reason: string,
	detail?: string,
) {
	if (typeof fetch !== "function") {
		return;
	}
	const url = new URL(`${appOrigin()}/public/script-events`);
	url.searchParams.set("event", "storefront_sdk");
	url.searchParams.set("reason", reason);
	// storeId ausente e informacao relevante (foi um dos desfechos possiveis), nao motivo
	// para engolir o beacon.
	if (storeIdValue) {
		url.searchParams.set("storeId", String(storeIdValue));
	}
	if (product) {
		url.searchParams.set("productId", String(product));
	}
	if (detail) {
		url.searchParams.set("path", detail);
	}
	void fetch(url.toString(), { credentials: "omit" }).catch(() => undefined);
}
