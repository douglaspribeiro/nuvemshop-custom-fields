declare const __APP_ORIGIN__: string;

export const SDK_MARKER = "complementos-produto-sdk";
export const GROUP_PROPERTY = "Grupo de complementos";

export type Offer = {
    productId: number;
    variantId: number;
    label: string;
    subtitle?: string | null;
    price: string;
    imageUrl: string | null;
    stock: number | null;
    productUrl: string | null;
    singleVariant: boolean;
};

export type Catalog = { locale: string; currency: string | null; items: Offer[] };

export async function loadCatalog(store: number, product: number): Promise<Catalog | null> {
    try {
        const response = await fetch(`${__APP_ORIGIN__}/public/complementos/stores/${store}/products/${product}`,
            { credentials: "omit", signal: AbortSignal.timeout(5000) });
        if (!response.ok) return null;
        const catalog = await response.json() as Catalog;
        return catalog?.items?.length ? catalog : null;
    } catch {
        return null;
    }
}

export function copy(locale: string) {
    return locale.startsWith("es") ? {
        optional: "Complementos opcionales", reviewed: "Ya revisé el carrito", quantity: "Cantidad", adding: "Agregando al carrito…",
        review: "Revisa qué productos quedaron en el carrito antes de volver a intentar.",
        unavailable: "El complemento no está disponible en la cantidad seleccionada.",
    } : {
        optional: "Complementos opcionais", reviewed: "Já conferi o carrinho", quantity: "Quantidade", adding: "Adicionando ao carrinho…",
        review: "Confira quais produtos entraram no carrinho antes de tentar novamente.",
        unavailable: "O complemento não está disponível na quantidade selecionada.",
    };
}

export function formattedPrice(catalog: Catalog, offer: Offer) {
    return catalog.currency
        ? new Intl.NumberFormat(catalog.locale, { style: "currency", currency: catalog.currency }).format(Number(offer.price))
        : offer.price;
}

export function available(offer: Offer, quantity: number) {
    return Number.isSafeInteger(quantity) && quantity > 0 && (offer.stock == null || quantity <= offer.stock);
}
