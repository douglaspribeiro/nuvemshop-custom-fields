import { available, type Catalog, copy, formattedPrice, GROUP_PROPERTY, loadCatalog, type Offer, SDK_MARKER } from "./catalog";

type ClassicWindow = Window & {
    LS?: {
        store?: {id?: number};
        store_id?: number;
        storeId?: number;
        addToCartEnhanced?: (form: unknown, ready: string, adding: string, error: string,
            stayOnPage: boolean, success: () => void, fail: () => void) => void;
    };
    jQueryNuvem?: (form: HTMLFormElement) => unknown;
    TiendaNube?: {store?: {id?: number}};
    Nuvemshop?: {store?: {id?: number}};
};

const classic = window as ClassicWindow;
const panelId = "complementos-produto-legado";

function sdkRendered() {
    return document.getElementById(SDK_MARKER) !== null;
}

async function variationInputs(offer: Offer): Promise<[string, string][]> {
    if (offer.singleVariant) return [];
    if (!offer.productUrl) throw new Error("missing_product_url");
    const url = new URL(offer.productUrl, location.origin);
    if (url.origin !== location.origin) throw new Error("different_store");
    const response = await fetch(url, {mode: "same-origin", signal: AbortSignal.timeout(5000)});
    if (!response.ok) throw new Error("product_unavailable");
    const page = new DOMParser().parseFromString(await response.text(), "text/html");
    const input = Array.from(page.querySelectorAll<HTMLInputElement>("input[name='add_to_cart']"))
        .find(candidate => Number(candidate.value) === offer.productId);
    const variants = JSON.parse(input?.closest("[data-variants]")?.getAttribute("data-variants") ?? "[]") as Record<string, unknown>[];
    const variant = variants.find(candidate => Number(candidate.id) === offer.variantId);
    const fields = Array.from(input?.form?.querySelectorAll<HTMLSelectElement>("select[name^='variation[']") ?? []);
    if (!variant || !fields.length) throw new Error("variant_unavailable");
    return fields.map(field => {
        const position = /^variation\[(\d+)\]$/.exec(field.name)?.[1];
        const value = position && variant[`option${position}`];
        if (value == null || !Array.from(field.options).some(option => option.value === String(value))) {
            throw new Error("variant_option_unavailable");
        }
        return [field.name, String(value)];
    });
}

function addItem(action: string, data: FormData, labels: ReturnType<typeof copy>) {
    return new Promise<void>((resolve, reject) => {
        const form = document.createElement("form");
        form.action = action;
        form.method = "post";
        for (const [name, value] of data) {
            if (typeof value !== "string") continue;
            const input = document.createElement("input");
            input.type = "hidden";
            input.name = name;
            input.value = value;
            form.append(input);
        }
        const timer = setTimeout(reject, 10000);
        const success = () => { clearTimeout(timer); resolve(); };
        const failure = () => { clearTimeout(timer); reject(); };
        try {
            classic.LS!.addToCartEnhanced!(classic.jQueryNuvem!(form), labels.optional, labels.adding,
                labels.unavailable, true, success, failure);
        } catch {
            failure();
        }
    });
}

function mount(form: HTMLFormElement, catalog: Catalog) {
    if (sdkRendered() || document.getElementById(panelId) || !form.isConnected) return;
    const labels = copy(catalog.locale);
    const panel = document.createElement("fieldset");
    panel.id = panelId;
    const title = document.createElement("legend");
    title.textContent = labels.optional;
    panel.append(title);
    const choices = catalog.items.map(offer => {
        const row = document.createElement("div");
        const label = document.createElement("label");
        const check = document.createElement("input");
        check.type = "checkbox";
        label.append(check, ` ${offer.label} · ${formattedPrice(catalog, offer)}`);
        const quantityLabel = document.createElement("label");
        quantityLabel.hidden = true;
        const quantity = document.createElement("input");
        quantity.type = "number";
        quantity.value = "1";
        quantity.min = "1";
        if (offer.stock != null) quantity.max = String(offer.stock);
        quantityLabel.append(labels.quantity, quantity);
        check.addEventListener("change", () => { quantityLabel.hidden = !check.checked; });
        if (offer.imageUrl) {
            const image = document.createElement("img");
            image.src = offer.imageUrl;
            image.alt = "";
            image.width = image.height = 64;
            image.loading = "lazy";
            row.append(image);
        }
        row.append(label, quantityLabel);
        if (offer.subtitle) {
            const description = document.createElement("p");
            description.textContent = offer.subtitle;
            row.append(description);
        }
        panel.append(row);
        return {offer, check, quantity};
    });
    const status = document.createElement("p");
    status.setAttribute("role", "status");
    const reviewed = document.createElement("button");
    reviewed.type = "button";
    reviewed.hidden = true;
    reviewed.textContent = labels.reviewed;
    panel.append(status, reviewed);
    const purchase = form.querySelector("button[type='submit'], input[type='submit'], .js-addtocart");
    if (purchase) purchase.before(panel);
    else form.append(panel);

    let pending = false;
    let needsReview = false;
    reviewed.addEventListener("click", () => {
        needsReview = false;
        reviewed.hidden = true;
        status.textContent = "";
        for (const choice of choices) {
            choice.check.disabled = choice.quantity.disabled = false;
            choice.check.checked = false;
            choice.check.dispatchEvent(new Event("change"));
        }
        if (sdkRendered()) remove();
    });
    const lifecycle = new AbortController();
    function remove() {
        lifecycle.abort();
        observer.disconnect();
        panel.remove();
    }
    const observer = new MutationObserver(() => {
        if (!panel.isConnected || (sdkRendered() && !pending && !needsReview)) remove();
    });
    observer.observe(document.body, {childList: true, subtree: true});

    form.addEventListener("submit", event => {
        if (sdkRendered() && !pending && !needsReview) {
            remove();
            return;
        }
        const selected = choices.filter(choice => choice.check.checked);
        if (!pending && !needsReview && !selected.length) return;
        event.preventDefault();
        event.stopImmediatePropagation();
        if (pending || needsReview) return;
        if (!form.reportValidity()) return;
        if (selected.some(choice => !available(choice.offer, choice.quantity.valueAsNumber))) {
            status.textContent = labels.unavailable;
            return;
        }
        const parent = new FormData(form);
        let key = `properties[${GROUP_PROPERTY}]`;
        while (parent.has(key)) key = key.replace(/\]$/, "+]");
        const group = crypto.randomUUID();
        parent.set(key, group);
        pending = panel.disabled = true;
        status.textContent = labels.adding;

        void (async () => {
            let attempted = false;
            try {
                const extras = await Promise.all(selected.map(async ({offer, quantity}) => {
                    const data = new FormData();
                    data.set("add_to_cart", String(offer.productId));
                    data.set("quantity", quantity.value);
                    data.set(key, group);
                    for (const [field, value] of await variationInputs(offer)) data.set(field, value);
                    return data;
                }));
                if (sdkRendered()) {
                    // The form submission was already stopped. Let the buyer confirm again with SDK.
                    remove();
                    return;
                }
                attempted = true;
                await addItem(form.action, parent, labels);
                for (const extra of extras) await addItem(form.action, extra, labels);
                for (const choice of selected) {
                    choice.check.checked = false;
                    choice.check.dispatchEvent(new Event("change"));
                }
                status.textContent = "";
            } catch {
                needsReview = attempted;
                status.textContent = attempted ? labels.review : labels.unavailable;
            } finally {
                pending = false;
                panel.disabled = false;
                reviewed.hidden = !needsReview;
                for (const choice of choices) {
                    choice.check.disabled = choice.quantity.disabled = needsReview;
                }
                if (sdkRendered() && !needsReview) remove();
            }
        })();
    }, {capture: true, signal: lifecycle.signal});
}

async function start(attempt = 0) {
    const form = document.querySelector<HTMLFormElement>(
        "form#product_form, form.js-product-form, [data-store='product-detail'] form:has(input[name='add_to_cart'])");
    const product = Number(form?.querySelector<HTMLInputElement>("input[name='add_to_cart']")?.value);
    const store = Number(classic.LS?.store?.id ?? classic.LS?.store_id ?? classic.LS?.storeId
        ?? classic.TiendaNube?.store?.id ?? classic.Nuvemshop?.store?.id
        ?? document.querySelector<HTMLMetaElement>("meta[name='nuvemshop:store_id'], meta[property='nuvemshop:store_id']")?.content);
    if (sdkRendered()) return;
    if (!form || !product || !store || !classic.LS?.addToCartEnhanced || !classic.jQueryNuvem) {
        if (attempt < 15 && (form || /\/(produtos|productos|products)\//.test(location.pathname))) {
            setTimeout(() => { void start(attempt + 1); }, 400);
        }
        return;
    }
    if (new URL(form.action).origin !== location.origin) return;
    const catalog = await loadCatalog(store, product);
    if (catalog) setTimeout(() => mount(form, catalog), 2500);
}

if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", () => { void start(); }, {once: true});
else void start();
