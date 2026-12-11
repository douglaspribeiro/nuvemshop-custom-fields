import { messages } from "../shared/i18n";

type Pose = {x: number; y: number; zoom: number; crop: boolean; rotation: number};
type Source = {store: number; product: number; variant: number; field: number; references: string[];
    token: string; locale: string; label: string; pose: Pose};
type Option = Pick<Source, "locale" | "label" | "pose"> & {path: string};
const image = document.querySelector<HTMLImageElement>("img")!;
let pose: Pose = {x: 0, y: 0, zoom: 100, crop: false, rotation: 0};
let current: AbortController | undefined;
let objectUrl: string | undefined;

function paint() {
    if (!image.naturalWidth) return;
    const x = innerWidth / image.naturalWidth;
    const y = innerHeight / image.naturalHeight;
    const scale = (pose.crop ? Math.max(x, y) : Math.min(x, y)) * pose.zoom / 100;
    image.style.width = `${image.naturalWidth * scale}px`;
    image.style.height = `${image.naturalHeight * scale}px`;
    image.style.left = `${50 + pose.x}%`;
    image.style.top = `${50 + pose.y}%`;
    image.style.transform = `translate(-50%, -50%) rotate(${pose.rotation}deg)`;
}

function report(status: "image" | "pdf" | "error") {
    parent.postMessage({type: "ncf-photo-status", status}, "*");
}

function clear() {
    if (objectUrl) URL.revokeObjectURL(objectUrl);
    objectUrl = undefined;
    image.hidden = true;
    image.removeAttribute("src");
}

function start(source: Pick<Source, "locale" | "label" | "pose">) {
    current?.abort();
    const request = new AbortController();
    current = request;
    clear();
    pose = source.pose;
    document.documentElement.lang = source.locale || "pt-BR";
    image.alt = source.label;
    document.title = messages(source.locale).livePreviewTitle;
    return request;
}

async function show(url: string, request: AbortController) {
    image.src = url;
    await image.decode();
    if (current !== request) return;
    image.hidden = false;
    paint();
    report("image");
}

async function load(source: Source) {
    const request = start(source);
    const timeout = setTimeout(() => request.abort(), 8000);
    try {
        const response = await fetch(`/public/stores/${source.store}/buyer-uploads/preview-image`, {
            method: "POST", cache: "no-store", credentials: "omit", signal: request.signal,
            headers: {"Content-Type": "application/json", "X-Upload-Session": source.token},
            body: JSON.stringify({productId: source.product, variantId: source.variant, fieldId: source.field,
                references: source.references}),
        });
        if (current !== request) return;
        if (response.status === 204) { report("pdf"); return; }
        if (!response.ok || response.headers.get("Content-Type") !== "image/png") throw new Error("image_unavailable");
        const blob = await response.blob();
        if (current !== request) return;
        objectUrl = URL.createObjectURL(blob);
        await show(objectUrl, request);
    } catch {
        if (current === request) { clear(); report("error"); }
    } finally {
        clearTimeout(timeout);
    }
}

function loadOption(option: Option) {
    const request = start(option);
    // Use the existing public image route and its storage redirect without sending upload credentials.
    void show(option.path, request).catch(() => {
        if (current === request) { clear(); report("error"); }
    });
}

window.addEventListener("message", event => {
    if (event.source !== parent) return;
    if (event.data?.type === "ncf-photo-source" && /^[a-f0-9]{64}$/.test(event.data.token || "")
            && [event.data.store, event.data.product, event.data.field].every(id => Number.isSafeInteger(id) && id > 0)
            && event.data.pose && Array.isArray(event.data.references)) void load(event.data);
    if (event.data?.type === "ncf-option-source" && event.data.pose
            && /^\/public\/stores\/\d+\/images\/[a-f0-9-]{36}$/.test(event.data.path || "")) loadOption(event.data);
    if (event.data?.type === "ncf-photo-pose" && event.data.pose) {
        pose = event.data.pose;
        paint();
    }
});
window.addEventListener("resize", paint);
window.addEventListener("pagehide", () => { current?.abort(); clear(); });
parent.postMessage({type: "ncf-photo-ready"}, "*");
