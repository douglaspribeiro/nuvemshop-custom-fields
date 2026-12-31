import {Link, Text} from "@tiendanube/nube-sdk-jsx";
import type {NubeComponent, NubeSDK, NubeSDKState} from "@tiendanube/nube-sdk-types";

import {readableForeground} from "./contrast";
import {bannerLink, pageEvents} from "./telemetry";

declare const __APP_ORIGIN__: string;

const SLOT = "after_product_detail_add_to_cart";
const REFRESH_MS = 15_000;
const MINUTE_MS = 60_000;

type Banner = {
    id: number; title: string; message: string; background: string; foreground: string; endsAt: string;
    linkUrl: string | null; linkLabel: string | null; countdown: boolean; shippingCondition: string | null;
};
type BannerWindow = {serverNow: string; nextStartsAt: string | null; zone: string | null; active: Banner | null};

function safeLink(value: string | null) {
    if (!value) return undefined;
    try {
        const url = new URL(value);
        if (url.protocol === "https:" && !url.username && !url.password) return url.href;
    } catch {
        return undefined;
    }
}

function countdownText(remaining: number, endsAt: number, zone: string, locale: string) {
    const spanish = locale.startsWith("es");
    const minutes = Math.ceil(remaining / MINUTE_MS);
    const days = Math.floor(minutes / 1440);
    const hours = Math.floor(minutes % 1440 / 60);
    const units = [
        [days, "day"], [hours, "hour"], [minutes % 60, "minute"],
    ] as const;
    const duration = units.filter(([count]) => count > 0).map(([count, unit]) =>
        new Intl.NumberFormat(locale, {style: "unit", unit, unitDisplay: "long"}).format(count));
    const ends = new Intl.DateTimeFormat(locale, {
        timeZone: zone, dateStyle: "medium", timeStyle: "short",
    }).format(endsAt);
    return `${spanish ? "Termina en" : "Termina em"} ${duration.join(", ")} · ${ends} (${zone})`;
}

export function createBanner(nube: NubeSDK) {
    let page = "";
    let measure = pageEvents(page);
    const clickIds = new Map<number, string>();
    let snapshot: string | undefined;
    let refresh: ReturnType<typeof setTimeout> | undefined;
    let tick: ReturnType<typeof setTimeout> | undefined;
    let request: AbortController | undefined;

    function clear() {
        if (snapshot !== undefined) nube.clearSlot(SLOT);
        snapshot = undefined;
    }

    function paint(window: BannerWindow, locale: string, now: () => number) {
        clearTimeout(tick);
        const active = window.active;
        const endsAt = active ? Date.parse(active.endsAt) : NaN;
        const remaining = endsAt - now();
        if (!active || !Number.isFinite(remaining) || remaining <= 0) {
            clear();
            return;
        }

        const countdown = active.countdown && window.zone ? countdownText(remaining, endsAt, window.zone, locale) : "";
        const next = JSON.stringify([active, countdown, locale]);
        if (snapshot !== next) {
            const spanish = locale.startsWith("es");
            const foreground = readableForeground(active.background, active.foreground);
            const children: NubeComponent[] = [
                <Text heading={3} color={foreground}>{active.title}</Text>,
                <Text color={foreground}>{active.message}</Text>,
            ];
            if (active.shippingCondition) {
                children.push(<Text color={foreground}>
                    {`${spanish ? "Envío gratis" : "Frete grátis"} · ${active.shippingCondition}`}
                </Text>);
            }
            const href = safeLink(active.linkUrl);
            if (href && active.linkLabel) {
                if (!clickIds.has(active.id) && typeof globalThis.crypto?.randomUUID === "function") {
                    clickIds.set(active.id, crypto.randomUUID());
                }
                const destination = bannerLink(page, active.id, clickIds.get(active.id) ?? "", href);
                children.push(<Link href={destination} style={{
                    color: foreground, textDecoration: "underline", minHeight: "44px",
                }}>{active.linkLabel}</Link>);
            }
            // No live announcements on each countdown update.
            if (countdown) children.push(<Text color={foreground}>{countdown}</Text>);
            nube.render(SLOT, {
                type: "col", id: "wzhub-conversion-banner", gap: 8,
                style: {backgroundColor: active.background, padding: "12px", borderRadius: "8px",
                    width: "100%", boxSizing: "border-box", minWidth: 0, overflowWrap: "anywhere"},
                children,
            });
            snapshot = next;
            measure(active.id, "IMPRESSION");
        }

        const nextTick = countdown ? remaining % MINUTE_MS || MINUTE_MS : remaining;
        tick = setTimeout(() => paint(window, locale, now), Math.max(1, Math.ceil(nextTick)));
    }

    async function sample(url: string, signal: AbortSignal) {
        const startedAt = performance.now();
        const response = await fetch(url, {
            credentials: "omit", signal: AbortSignal.any([signal, AbortSignal.timeout(5000)]),
        });
        const receivedAt = performance.now();
        if (!response.ok) throw new Error("Banner unavailable");
        const window: BannerWindow = await response.json();
        const serverNow = Date.parse(window.serverNow);
        if (!Number.isFinite(serverNow)) throw new Error("Invalid campaign time");

        // The server sampled its clock between these two local readings. The return delay is unknown.
        const earliestTime = () => serverNow + performance.now() - receivedAt;
        const latestTime = () => serverNow + performance.now() - startedAt;
        return {window, earliestTime, latestTime};
    }

    async function load(key: string, locale: string, pageRequest: AbortController) {
        let delay = REFRESH_MS;
        try {
            const [shop, product] = key.split(":");
            const url = `${__APP_ORIGIN__}/public/stores/${shop}/conversion/products/${product}/banner`;
            let reading = await sample(url, pageRequest.signal);
            if (pageRequest.signal.aborted) return;

            const endsAt = reading.window.active ? Date.parse(reading.window.active.endsAt) : NaN;
            if (reading.earliestTime() < endsAt && endsAt <= reading.latestTime()) {
                // A slow request can straddle expiry. Recheck once before showing an uncertain banner.
                reading = await sample(url, pageRequest.signal);
                if (pageRequest.signal.aborted) return;
            }
            paint(reading.window, locale, reading.latestTime);
            const nextStart = reading.window.nextStartsAt ?
                Date.parse(reading.window.nextStartsAt) - reading.earliestTime() : NaN;
            if (Number.isFinite(nextStart)) delay = Math.min(delay, Math.max(250, Math.ceil(nextStart)));
        } catch {
            if (pageRequest.signal.aborted) return;
            clearTimeout(tick);
            clear();
        }
        refresh = setTimeout(() => { void load(key, locale, pageRequest); }, delay);
    }

    return async (key: string, state: NubeSDKState) => {
        if (key === page) return;
        page = key;
        measure = pageEvents(page);
        clickIds.clear();
        request?.abort();
        clearTimeout(refresh);
        clearTimeout(tick);
        clear();
        if (!key) return;

        const pageRequest = new AbortController();
        request = pageRequest;
        try {
            const slots = await nube.api.getAvailableSlots().getStatic();
            if (!pageRequest.signal.aborted && slots.some(slot => slot.slotId === SLOT)) {
                const locale = state.store?.language?.startsWith("es") ? "es" : "pt-BR";
                await load(key, locale, pageRequest);
            }
        } catch {
            // An unavailable slot leaves the native product page alone.
        }
    };
}
