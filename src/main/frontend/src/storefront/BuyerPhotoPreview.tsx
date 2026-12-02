import { Button, Checkbox, Column, Iframe, NumberField, Text } from "@tiendanube/nube-sdk-jsx";
import type { NubeComponent, NubeSDK } from "@tiendanube/nube-sdk-types";
import { appOrigin, type StyledPreviewArea } from "../shared/config";
import { messages } from "../shared/i18n";
import { createBuyerUploads, uploadReferences } from "./buyer-uploads";

type Pose = {x: number; y: number; zoom: number; crop: boolean; rotation: number};
type Status = "loading" | "image" | "pdf" | "error";
type Frame = {node: NubeComponent; source: string; field: number; status: Status};
type Context = {store: number; product: number; variant?: number};
type ImageScope = {productId: number; variantId: number; fieldId: number};
type ImageCheck = ImageScope & ({references: string[]} | {imageId: string});
type Placement = {face: number; area: number; pose: Pose; field: number; value: string};
const INITIAL: Pose = {x: 0, y: 0, zoom: 100, crop: false, rotation: 0};

const referencesOf = (value: string) => uploadReferences(value).split("\n").filter(Boolean);
const sourceKey = (context: Context, fieldId: number, references: string[], optionPath?: string) =>
    JSON.stringify([context.store, context.product, context.variant ?? 0, fieldId, optionPath ?? references]);

function optionImagePath(url: string | undefined, store: number) {
    if (!url) return undefined;
    try {
        const parsed = new URL(url, appOrigin());
        const path = parsed.pathname;
        const prefix = `/public/stores/${store}/images/`;
        if (parsed.origin === appOrigin() && path.startsWith(prefix)
                && /^[a-f0-9-]{36}$/.test(path.slice(prefix.length))) return path;
    } catch { /* A malformed option URL cannot be displayed. */ }
    return undefined;
}

export async function verifyUnseenImages(store: number, sources: ImageCheck[], token?: string) {
    const signal = AbortSignal.timeout(8000);
    for (const source of sources) {
        const option = "imageId" in source;
        if (!option && !token) return false;
        const endpoint = option ? "preview-option" : "preview-image";
        const headers: Record<string, string> = {"Content-Type": "application/json"};
        if (!option && token) headers["X-Upload-Session"] = token;
        const response = await fetch(`${appOrigin()}/public/stores/${store}/buyer-uploads/${endpoint}`, {
            method: "POST", credentials: "omit", cache: "no-store", signal, headers, body: JSON.stringify(source),
        });
        // The endpoint has already decoded the source when it responds. Only the visible iframe needs its pixels.
        void response.body?.cancel().catch(() => {});
        if (response.status === 204) continue;
        if (option || !response.ok || response.headers.get("Content-Type") !== "image/png") return false;
    }
    return true;
}

export function createBuyerPhotoPreview(nube: NubeSDK) {
    const frames = new Map<string, Frame>();
    const placements = new Map<string, Placement>();
    let sequence = 0;

    return {
        clear(field?: number) {
            for (const entries of [frames, placements]) {
                for (const [key, entry] of entries) {
                    if (field == null || entry.field === field) entries.delete(key);
                }
            }
        },
        readiness(context: Context, uploads: {fieldId: number; value: string; optionUrl?: string}[]) {
            const unchecked: ImageCheck[] = [];
            for (const {fieldId, value, optionUrl} of uploads) {
                const references = referencesOf(value);
                const optionPath = optionImagePath(optionUrl, context.store);
                if (optionUrl && !optionPath) return {blocked: true, unchecked: []};
                if (!references.length && !optionPath) continue;
                const source = sourceKey(context, fieldId, references, optionPath);
                const matching = [...frames.values()].filter(frame => frame.source === source);
                if (matching.some(frame => frame.status === "loading" || frame.status === "error")) {
                    return {blocked: true, unchecked: []};
                }
                if (!matching.length) {
                    const scope = {productId: context.product, variantId: context.variant ?? 0, fieldId};
                    unchecked.push(optionPath
                        ? {...scope, imageId: optionPath.slice(optionPath.lastIndexOf("/") + 1)}
                        : {...scope, references});
                }
            }
            return {blocked: false, unchecked};
        },
        adjustments() {
            return [...placements.values()].map(({face, area, pose}) => ({face, area, pose}));
        },
        render(context: Context & {locale: string; refresh: () => void},
               face: number, index: number, area: StyledPreviewArea, label: string, value: string, optionUrl?: string) {
            const {store, product, variant, locale, refresh} = context;
            const permission = area.photo;
            if (!permission) return {};
            const copy = messages(locale).livePreviewPhoto;
            const references = permission.optionImage ? [] : referencesOf(value);
            const optionPath = optionImagePath(optionUrl, store);
            if (!references.length && !optionPath) {
                const instruction = optionUrl ? copy.error : permission.optionImage ? copy.emptyOption(label) : copy.empty(label);
                return {controls: <Text key={index}>{instruction}</Text>};
            }

            const key = `${face}-${index}`;
            const source = sourceKey(context, area.fieldId, references, optionPath);
            let entry = frames.get(key);
            const pose = () => {
                const saved = placements.get(key);
                return saved?.value === value ? saved.pose : INITIAL;
            };
            if (!entry || entry.source !== source) {
                const target: Frame = {node: null as unknown as NubeComponent, source, field: area.fieldId, status: "loading"};
                const frameId = `ncf-photo-${++sequence}`;
                target.node = <Iframe id={frameId} src={`${appOrigin()}/buyer-photo-preview.html` as `https://${string}`}
                    width="100%" height="100%" sandbox="allow-scripts allow-same-origin"
                    style={{border: "none", display: "block", pointerEvents: "none"}}
                    onMessage={async event => {
                        if (frames.get(key) !== target) return;
                        const data = event.value as {type?: string; status?: Status} | undefined;
                        if (data?.type === "ncf-photo-ready") {
                            target.status = "loading";
                            if (optionPath) {
                                nube.getBrowserAPIs().postMessageToIframe(target.node, {type: "ncf-option-source",
                                    path: optionPath, locale, label, pose: pose()});
                                return;
                            }
                            try {
                                const storage = nube.getBrowserAPIs().asyncSessionStorage;
                                const token = await createBuyerUploads(store, product, storage).sessionToken();
                                if (frames.get(key) !== target) return;
                                nube.getBrowserAPIs().postMessageToIframe(target.node, {type: "ncf-photo-source",
                                    store, product, variant: variant ?? 0, field: area.fieldId, references, token, locale, label, pose: pose()});
                            } catch {
                                if (frames.get(key) === target) {
                                    target.status = "error";
                                    refresh();
                                }
                            }
                        } else if (data?.type === "ncf-photo-status" && (data.status === "image" || data.status === "pdf" || data.status === "error")
                                && target.status !== data.status) {
                            target.status = data.status;
                            refresh();
                        }
                    }} />;
                frames.set(key, target);
                setTimeout(() => {
                    if (frames.get(key) === target && target.status === "loading") {
                        target.status = "error";
                        refresh();
                    }
                }, 12_000);
                entry = target;
            }

            const active = entry;
            const overlay = <Column key={index} gap={0} style={{position: "absolute", top: `${area.top}%`, left: `${area.left}%`,
                width: `${area.width}%`, height: `${area.height}%`, overflow: "hidden", pointerEvents: "none"}}>
                {active.node}
            </Column>;
            const set = (change: Partial<Pose>) => {
                if (frames.get(key) !== active || active.status !== "image") return;
                const next = {...pose(), ...change};
                placements.set(key, {face, area: index, pose: next, field: area.fieldId, value});
                nube.getBrowserAPIs().postMessageToIframe(active.node, {type: "ncf-photo-pose", pose: next});
            };
            const number = (name: "x" | "y" | "zoom" | "rotation", min: number, max: number, step: number) =>
                <NumberField name={`ncf-photo-${key}-${name}`} label={copy[name]} min={min} max={max} step={step} value={pose()[name]}
                    onChange={event => {
                        const value = Number(event.value);
                        if (event.value != null && Number.isInteger(value) && value >= min && value <= max) set({[name]: value});
                    }}/>;
            const controls = active.status === "loading" ? <Text key={index}>{copy.loading}</Text>
                : active.status === "pdf" ? <Text key={index}>{copy.pdf}</Text>
                : active.status === "error" ? <Column key={index} gap={4}>
                    <Text>{copy.error}</Text>
                    <Button variant="transparent" onClick={() => {
                        if (frames.get(key) !== active) return;
                        frames.delete(key);
                        refresh();
                    }}>{copy.retry}</Button>
                </Column> : Object.values(permission).some(Boolean) ? Column({
                    key: index, gap: 6, style: {minWidth: "0"}, children: [
                        <Text style={{fontSize: "14px", fontWeight: "600"}}>{label}</Text>,
                        ...(permission.position ? [number("x", -50, 50, 1), number("y", -50, 50, 1)] : []),
                        ...(permission.scale ? [number("zoom", 100, 200, 1)] : []),
                        ...(permission.rotate ? [number("rotation", -90, 90, 1)] : []),
                        ...(permission.crop ? [<Checkbox name={`ncf-photo-${key}-crop`} label={copy.crop} checked={pose().crop}
                            onChange={event => set({crop: Boolean(event.value)})}/>] : []),
                    ],
                }) : undefined;
            return {overlay, controls};
        },
    };
}
