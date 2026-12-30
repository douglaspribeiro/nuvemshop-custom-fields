declare const __APP_ORIGIN__: string;

type EventKind = "IMPRESSION" | "CLICK" | "CONFIRMED_ADD";

export function reportEvent(page: string, campaignId: number, kind: EventKind, eventId?: string) {
    if (!/^\d+:\d+$/.test(page)) return;
    try {
        const [store, product] = page.split(":");
        void fetch(`${__APP_ORIGIN__}/public/stores/${store}/conversion/products/${product}/events`, {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            credentials: "omit",
            keepalive: true,
            body: JSON.stringify({campaignId, kind, eventId: eventId ?? crypto.randomUUID()}),
        }).catch(() => {});
    } catch {
        // Measurement is optional and must not interrupt the storefront action.
    }
}

export function pageEvents(page: string) {
    const sent = new Set<string>();
    return (campaignId: number, kind: "IMPRESSION" | "CLICK") => {
        const key = `${campaignId}:${kind}`;
        if (sent.has(key)) return;
        sent.add(key);
        reportEvent(page, campaignId, kind);
    };
}

export function bannerLink(page: string, campaignId: number, eventId: string, original: string) {
    if (!/^\d+:\d+$/.test(page) || !eventId) return original;
    try {
        const [store, product] = page.split(":");
        return new URL(
            `/public/stores/${store}/conversion/products/${product}/banner-links/${campaignId}/${eventId}`, __APP_ORIGIN__,
        ).href;
    } catch {
        return original;
    }
}
