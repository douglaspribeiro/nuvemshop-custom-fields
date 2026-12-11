import { Button, Checkbox, Image, NumberField, Text } from "@tiendanube/nube-sdk-jsx";
import type { NubeComponent, NubeSDK, NubeSDKState } from "@tiendanube/nube-sdk-types";
import { available, type Catalog, copy, formattedPrice, GROUP_PROPERTY, loadCatalog, SDK_MARKER } from "./catalog";

const SLOT = "before_product_detail_add_to_cart";
type Item = {product_id: number; variant_id: number; quantity: number; properties: Record<string, string>};
type Mutation = {request_id?: string; action?: string; item?: {
    product_id?: number | null; variant_id?: number | null; previous_quantity?: number; new_quantity?: number;
}};
type Confirmation = {product_id?: number; variant_id?: number; quantity?: number; properties?: unknown};

export function App(nube: NubeSDK) {
    let catalog: Catalog | null = null;
    let pageKey = "";
    let generation = 0;
    let product = 0;
    let status = "";
    let review = false;
    let pending: Item[] = [];
    let timer: ReturnType<typeof setTimeout> | undefined;
    let ownGate = false;
    const selected = new Map<number, number>();

    function render() {
        if (!catalog) {
            nube.clearSlot(SLOT);
            return;
        }
        const current = catalog;
        const label = copy(current.locale);
        const locked = pending.length > 0 || review;
        const rows = current.items.map(offer => {
            const quantity = selected.get(offer.variantId);
            const name = `complemento-${offer.variantId}`;
            const title = `${offer.label} · ${formattedPrice(current, offer)}`;
            const children: NubeComponent[] = [locked ? <Text>{title}</Text> :
                <Checkbox name={name} checked={quantity != null} label={title} onChange={() => {
                    if (catalog !== current || pending.length || review) return;
                    if (selected.has(offer.variantId)) selected.delete(offer.variantId);
                    else selected.set(offer.variantId, 1);
                    render();
                }} />];
            if (offer.imageUrl) children.unshift(<Image src={offer.imageUrl} alt="" width={64} height={64} />);
            if (offer.subtitle) children.push(<Text>{offer.subtitle}</Text>);
            if (quantity != null) {
                children.push(<NumberField name={`quantidade-${offer.variantId}`} label={label.quantity}
                    value={quantity} min={1} max={offer.stock ?? undefined} disabled={locked}
                    onChange={({value}) => {
                        if (catalog !== current || pending.length || review) return;
                        selected.set(offer.variantId, Number(value));
                        render();
                    }} />);
            }
            return {type: "col", key: name, gap: 4, children} satisfies NubeComponent;
        });
        const children: NubeComponent[] = [<Text>{label.optional}</Text>, ...rows];
        if (status) children.push(<Text>{status}</Text>);
        if (review) children.push(<Button onClick={() => {
            review = false;
            status = "";
            selected.clear();
            render();
        }}>{label.reviewed}</Button>);
        nube.render(SLOT, {type: "col", id: SDK_MARKER, gap: 8, children});
    }

    async function sync(state: NubeSDKState) {
        const page = state.location?.page;
        const next = page?.type === "product" ? page.data?.product?.id ?? 0 : 0;
        const store = state.store?.id ?? 0;
        const key = next && store ? `${store}:${next}` : "";
        if (key === pageKey) return;
        const request = ++generation;
        pageKey = key;
        product = next;
        catalog = null;
        status = "";
        review = false;
        selected.clear();
        render();
        if (!key) return;
        const loaded = await loadCatalog(store, next);
        if (generation !== request) return;
        catalog = loaded;
        render();
    }

    function stop() {
        clearTimeout(timer);
        pending = [];
        ownGate = false;
        review = true;
        status = copy(catalog?.locale ?? "pt-BR").review;
        render();
    }

    function sendNext() {
        if (!pending.length) {
            status = "";
            selected.clear();
            render();
            nube.send("cart:open");
            return;
        }
        const item = pending[0];
        ownGate = true;
        timer = setTimeout(stop, 10000);
        nube.send("cart:add", () => ({cart: {items: [item]}}));
    }

    function matches(added: Confirmation | null | undefined, expected: Item) {
        if (added?.product_id !== expected.product_id || added.variant_id !== expected.variant_id
                || added.quantity !== expected.quantity) return false;
        const group = expected.properties[GROUP_PROPERTY];
        const properties = added.properties;
        if (Array.isArray(properties)) return properties.some(property =>
            (property?.name ?? property?.key ?? property?.label) === GROUP_PROPERTY
                && (property?.value ?? property?.text) === group);
        return typeof properties === "object" && properties !== null
            && (properties as Record<string, unknown>)[GROUP_PROPERTY] === group;
    }

    function confirm(state: NubeSDKState, event?: Confirmation) {
        const expected = pending[0];
        if (!expected || (!matches(event, expected)
                && !state.cart?.items?.some(item => item.id > 0 && matches(item, expected)))) return;
        clearTimeout(timer);
        ownGate = false;
        pending.shift();
        if (pending.length) timer = setTimeout(sendNext, 0);
        else sendNext();
    }

    nube.on("cart:before_update", state => {
        const {request_id, action, item} = (state.eventPayload ?? {}) as Mutation;
        if (!request_id) return;
        const respond = (proceed: boolean) => nube.send("cart:before_update:result",
            () => ({eventPayload: {request_id, proceed}}));
        const quantity = (item?.new_quantity ?? 0) - (item?.previous_quantity ?? 0);
        const expected = pending[0];
        if (action === "ADD" && ownGate && expected && item?.product_id === expected.product_id
                && (item.variant_id == null || item.variant_id === expected.variant_id) && quantity === expected.quantity) {
            ownGate = false;
            respond(true);
            return;
        }
        if (action !== "ADD" || item?.product_id !== product || !catalog || !selected.size) {
            respond(true);
            return;
        }
        respond(false);
        if (pending.length || review) return;
        const offers = catalog.items.filter(offer => selected.has(offer.variantId));
        if (!item.variant_id || quantity < 1 || offers.some(offer => !available(offer, selected.get(offer.variantId)!))) {
            status = copy(catalog.locale).unavailable;
            render();
            return;
        }
        const properties = {[GROUP_PROPERTY]: crypto.randomUUID()};
        pending = [{product_id: product, variant_id: item.variant_id, quantity, properties},
            ...offers.map(offer => ({product_id: offer.productId, variant_id: offer.variantId,
                quantity: selected.get(offer.variantId)!, properties}))];
        status = copy(catalog.locale).adding;
        render();
        sendNext();
    });
    nube.on("cart:update", state => confirm(state));
    nube.on("cart:add:success", state => confirm(state, state.eventPayload as Confirmation));
    nube.on("cart:add:fail", state => {
        const failed = state.eventPayload as Confirmation | undefined;
        const expected = pending[0];
        if (expected && (!failed?.product_id || failed.product_id === expected.product_id
                && (!failed.variant_id || failed.variant_id === expected.variant_id))) stop();
    });
    nube.send("config:set", () => ({config: {handle_cart_before_update: true}}));
    nube.on("page:loaded", state => { void sync(state); });
    nube.on("location:updated", state => { void sync(state); });
    void sync(nube.getState());
}
