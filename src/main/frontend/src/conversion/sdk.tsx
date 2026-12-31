import { Button, Image, Link, Select, Text } from "@tiendanube/nube-sdk-jsx";
import type { NubeComponent, NubeSDK, NubeSDKState } from "@tiendanube/nube-sdk-types";

import {createBanner} from "./banner";
import {readableForeground} from "./contrast";
import {pageEvents, reportEvent} from "./telemetry";

declare const __APP_ORIGIN__: string;

const SLOT = "before_product_detail_add_to_cart";
const OFFER_PROPERTY = "_wzhub_conversion_offer";
const WAIT_MS = 10000;
const REFRESH_MS = 15_000;
const ACCESS_REMAINING = "X-Conversion-Access-Ms";

type Variant = { id: number; name: string; price: string; stock: number | null };
type Offer = {
    campaignId: number; productId: number; name: string; image: string | null; productPath: string;
    title: string; message: string; background: string; foreground: string; locale: string; currency: string;
    chooseVariant: boolean; nativeSelection: boolean; variants: Variant[];
};
type Attempt = { page: string; offer: Offer; variant: Variant; token: string; row: string; timer: ReturnType<typeof setTimeout> };
type CartItem = { id?: number; product_id?: number; variant_id?: number; quantity?: number; properties?: unknown };

function copy(locale: string) {
    return locale.startsWith("es") ? {
        from: "Desde", variant: "Variante", choose: "Seleccionar", native: "Ver opciones del producto", add: "Agregar complemento",
        adding: "Agregando…", added: "Complemento agregado", review: "Revisa el carrito para confirmar la inclusión.",
        cart: "Ver carrito", chooseFirst: "Selecciona una variante para agregar el complemento.",
        unavailable: "Complemento no disponible en este momento.",
    } : {
        from: "A partir de", variant: "Variante", choose: "Selecionar", native: "Ver opções do produto", add: "Adicionar complemento",
        adding: "Adicionando…", added: "Complemento adicionado", review: "Confira a sacola para confirmar a inclusão.",
        cart: "Ver sacola", chooseFirst: "Selecione uma variante para adicionar o complemento.",
        unavailable: "Complemento indisponível no momento.",
    };
}

function hasAttempt(item: CartItem, attempt: Attempt) {
    if (!(Number(item.id) > 0) || item.product_id !== attempt.offer.productId ||
        item.variant_id !== attempt.variant.id || item.quantity !== 1) return false;
    const properties = item.properties;
    if (Array.isArray(properties)) {
        return properties.some(property => (property?.name ?? property?.key ?? property?.label) === OFFER_PROPERTY
            && (property?.value ?? property?.text) === attempt.token);
    }
    return (properties as Record<string, unknown> | null)?.[OFFER_PROPERTY] === attempt.token;
}

function pageKey(state: NubeSDKState) {
    const page = state.location?.page;
    const product = page?.type === "product" ? page.data?.product?.id : undefined;
    return product && state.store?.id ? `${state.store.id}:${product}` : "";
}

export function App(nube: NubeSDK) {
    const syncBanner = createBanner(nube);
    let key = "";
    let measure = pageEvents(key);
    let generation = 0;
    let offers: Offer[] = [];
    let accessUntil = Infinity;
    let refreshTimer: ReturnType<typeof setTimeout> | undefined;
    let expiryTimer: ReturnType<typeof setTimeout> | undefined;
    let pending: Attempt | undefined;
    const chosen = new Map<number, number>();
    const outcomes = new Map<string, "added" | "review">();
    const outcomeKey = (offer: Offer) => `${key}:${offer.campaignId}:${offer.productId}`;

    function hasAccess() {
        if (performance.now() < accessUntil) return true;
        if (offers.length) {
            offers = [];
            nube.clearSlot(SLOT);
        }
        return false;
    }

    function render() {
        if (!offers.length) {
            nube.clearSlot(SLOT);
            return;
        }
        if (!hasAccess()) return;
        const report = measure;
        nube.render(SLOT, {
            type: "col", id: "wzhub-conversion-offers", gap: 8, children: offers.map(offer => {
                const label = copy(offer.locale);
                const variant = offer.chooseVariant ? offer.variants.find(item => item.id === chosen.get(offer.campaignId))
                    : offer.variants[0];
                const format = new Intl.NumberFormat(offer.locale, { style: "currency", currency: offer.currency });
                const prices = offer.variants.map(item => Number(item.price)).filter(Number.isFinite);
                const price = variant && Number.isFinite(Number(variant.price)) ? format.format(Number(variant.price)) :
                    prices.length ? `${label.from} ${format.format(Math.min(...prices))}` : undefined;
                const foreground = readableForeground(offer.background, offer.foreground);
                const outcome = outcomes.get(outcomeKey(offer));
                const children: NubeComponent[] = [
                    <Text heading={3} color={foreground}>{offer.title}</Text>,
                    <Text color={foreground}>{offer.message}</Text>,
                    <Text color={foreground}>{offer.name}</Text>,
                ];
                if (offer.image) children.push(<Image src={new URL(offer.image, __APP_ORIGIN__).href} alt="" width={64} height={64} />);
                children.push(<Text color={foreground}>{price ?? label.unavailable}</Text>);
                if (offer.nativeSelection) {
                    if (/^\/(?![/\\])/.test(offer.productPath)) {
                        const path = offer.productPath as `/${string}`;
                        if (typeof nube.getBrowserAPIs === "function") {
                            children.push(<Button id={`vc-native-${offer.campaignId}`} variant="link" style={{minHeight: "44px"}} onClick={() => {
                                if (!hasAccess() || !offers.includes(offer) || pageKey(nube.getState()) !== key) return;
                                report(offer.campaignId, "CLICK");
                                nube.getBrowserAPIs().navigate(path);
                            }}>{label.native}</Button>);
                        } else {
                            children.push(<Link href={path}>{label.native}</Link>);
                        }
                    }
                } else {
                    if (offer.chooseVariant) children.push(<Select name={`vc-variant-${offer.campaignId}`} label={label.variant}
                        value={variant ? String(variant.id) : ""} disabled={!!pending || !!outcome}
                        options={[{label: label.choose, value: ""}, ...offer.variants.map(item => ({
                            label: `${item.name} · ${format.format(Number(item.price))}`, value: String(item.id),
                        }))]}
                        onChange={({value}) => {
                            if (!hasAccess() || pending || outcome || !offers.includes(offer)) return;
                            chosen.set(offer.campaignId, Number(value));
                            render();
                        }} />);
                    if (outcome) {
                        children.push(<Text color={foreground}>{label[outcome]}</Text>,
                            <Button style={{minHeight: "44px"}} onClick={() => nube.send("cart:open")}>{label.cart}</Button>);
                    } else {
                        if (offer.chooseVariant && !variant && price) {
                            children.push(<Text color={foreground}>{label.chooseFirst}</Text>);
                        }
                        children.push(<Button style={{minHeight: "44px"}} disabled={!variant || !!pending} onClick={() => add(offer, variant)}>
                            {pending?.offer === offer ? label.adding : label.add}
                        </Button>);
                    }
                }
                return {type: "col", key: String(offer.campaignId), gap: 8,
                    style: {backgroundColor: offer.background, padding: "12px", borderRadius: "8px", overflowWrap: "anywhere"},
                    children};
            }),
        });
        offers.forEach(offer => measure(offer.campaignId, "IMPRESSION"));
    }

    function add(offer: Offer, variant?: Variant) {
        if (!hasAccess() || pending || !variant || !offers.includes(offer) || pageKey(nube.getState()) !== key ||
            outcomes.has(outcomeKey(offer)) || (offer.chooseVariant && chosen.get(offer.campaignId) !== variant.id)) return;
        measure(offer.campaignId, "CLICK");
        const row = outcomeKey(offer);
        const token = crypto.randomUUID();
        const timer = setTimeout(() => {
            if (pending?.token !== token) return;
            pending = undefined;
            outcomes.set(row, "review");
            render();
        }, WAIT_MS);
        pending = {page: key, offer, variant, token, row, timer};
        render();
        nube.send("cart:add", () => ({cart: {items: [{
            product_id: offer.productId, variant_id: variant.id, quantity: 1, properties: {[OFFER_PROPERTY]: token},
        }]}}));
    }

    function confirm(state: NubeSDKState) {
        const attempt = pending;
        if (!attempt) return;
        const event = state.eventPayload as CartItem | null;
        if (!(event && hasAttempt(event, attempt)) && !state.cart?.items?.some(item => hasAttempt(item, attempt))) return;
        clearTimeout(attempt.timer);
        pending = undefined;
        outcomes.set(attempt.row, "added");
        reportEvent(attempt.page, attempt.offer.campaignId, "CONFIRMED_ADD", attempt.token);
        render();
    }

    function replaceOffers(next: Offer[], deadline: number) {
        clearTimeout(expiryTimer);
        accessUntil = deadline;
        const remaining = deadline - performance.now();
        if (remaining <= 0) next = [];
        if (JSON.stringify(offers) !== JSON.stringify(next)) {
            offers = next;
            render();
        }
        if (offers.length && Number.isFinite(remaining)) {
            expiryTimer = setTimeout(() => { hasAccess(); }, Math.max(1, Math.ceil(remaining)));
        }
    }

    async function refresh(page: string) {
        clearTimeout(refreshTimer);
        const request = ++generation;
        try {
            const [store, product] = page.split(":");
            const startedAt = performance.now();
            const response = await fetch(`${__APP_ORIGIN__}/public/stores/${store}/conversion/products/${product}/offers`,
                {credentials: "omit", signal: AbortSignal.timeout(5000)});
            const loaded = response.ok ? await response.json() as Offer[] : [];
            const header = response.headers?.get(ACCESS_REMAINING);
            const remaining = header == null ? Infinity : Number(header);
            if (request !== generation) return;
            // Use the request start to account for elapsed time before the response is processed.
            replaceOffers(loaded, Number.isNaN(remaining) ? 0 : startedAt + remaining);
        } catch {
            if (request !== generation) return;
            replaceOffers([], Infinity);
        }
        refreshTimer = setTimeout(() => { void refresh(page); }, REFRESH_MS);
    }

    async function sync(state: NubeSDKState, recheck = false) {
        const next = pageKey(state);
        void syncBanner(next, state);
        if (next === key && !recheck) return;
        const request = ++generation;
        clearTimeout(refreshTimer);
        if (next !== key) {
            key = next;
            measure = pageEvents(key);
            chosen.clear();
            replaceOffers([], Infinity);
        }
        if (!next) return;
        try {
            const slots = await nube.api.getAvailableSlots().getStatic();
            if (request !== generation) return;
            if (slots.some(slot => slot.slotId === SLOT)) {
                await refresh(next);
            } else {
                replaceOffers([], Infinity);
            }
        } catch {
            if (request === generation) replaceOffers([], Infinity);
        }
    }

    nube.on("cart:add:success", confirm);
    nube.on("cart:update", confirm);
    // Failure events have no request identifier. An unrelated failure must not release this attempt.
    nube.on("page:loaded", state => { void sync(state, true); });
    nube.on("location:updated", state => { void sync(state); });
    void sync(nube.getState());
}
