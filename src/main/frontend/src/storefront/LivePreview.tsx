import { Column, Image, Text } from "@tiendanube/nube-sdk-jsx";
import type { PersonalizationConfig } from "../shared/config";
import { messages } from "../shared/i18n";
import { keyOf, type ValueMap } from "./values";

export const LIVE_PREVIEW_SLOT = "after_product_detail_price";

export function livePreviewField(config: PersonalizationConfig) {
    if (!config.enabled || !config.livePreview) return undefined;
    return config.fields.find(field => field.id === config.livePreview?.fieldId && field.fieldType === "TEXT");
}

export function livePreview(config: PersonalizationConfig, values: ValueMap) {
    const preview = config.livePreview;
    const field = livePreviewField(config);
    if (!preview || !field) return undefined;
    const copy = messages(config.locale);
    const input = values[keyOf(field)];
    const text = typeof input === "string" ? input.slice(0, field.maxLength ?? undefined).trim() : "";
    const fontSize = Math.min(7, preview.width / Math.max(2, Array.from(text).length) * 1.35, preview.height / 2);
    return <Column gap={6} style={{ margin: "12px 0", maxWidth: "360px", color: "var(--main-foreground, #303030)" }}>
        <Text style={{ fontWeight: "600", fontSize: "14px", margin: "0" }}>{copy.livePreviewTitle}</Text>
        <Column gap={0} style={{ position: "relative", overflow: "hidden", width: "100%", containerType: "inline-size",
            backgroundColor: "color-mix(in srgb, var(--main-foreground, #303030) 5%, transparent)" }}>
            <Image src={preview.imageUrl} alt={copy.livePreviewImage} width="100%"
                style={{display: "block", height: "auto", margin: "0"}} />
            {text ? <Text color="#ffffff" style={{ position: "absolute", display: "grid", placeItems: "center",
                top: `${preview.top}%`, left: `${preview.left}%`, width: `${preview.width}%`,
                height: `${preview.height}%`, margin: "0", padding: "0", overflow: "hidden",
                overflowWrap: "anywhere", textAlign: "center", lineHeight: "1", fontWeight: "700",
                fontSize: `clamp(8px, ${fontSize}cqw, 26px)`, textShadow: "0 1px 3px #151515, 0 0 3px #151515",
                pointerEvents: "none" }}>{text}</Text> : <Column gap={0} />}
        </Column>
        <Text style={{ fontSize: "13px", margin: "0" }}>{text ? copy.livePreviewGuide : copy.livePreviewEmpty(field.label)}</Text>
    </Column>;
}
