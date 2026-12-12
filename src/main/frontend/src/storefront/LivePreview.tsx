import { Column, Image, Select, Text } from "@tiendanube/nube-sdk-jsx";
import type { NubeComponent, NubeComponentStyle } from "@tiendanube/nube-sdk-types";
import type { LivePreviewFace, PersonalizationConfig, PersonalizationField, StyledPreviewArea } from "../shared/config";
import { messages } from "../shared/i18n";
import { keyOf, type ValueMap } from "./values";
import type { createBuyerPhotoPreview } from "./BuyerPhotoPreview";

export const LIVE_PREVIEW_SLOT = "after_product_detail_price";

const fontFamilies = { SANS: "sans-serif", SERIF: "serif", MONO: "monospace" } as const;
const textAlignments = { START: "left", CENTER: "center", END: "right" } as const;
const graphemeSegmenter = typeof Intl.Segmenter === "function"
    ? new Intl.Segmenter(undefined, {granularity: "grapheme"}) : undefined;

function facesOf(config: PersonalizationConfig): LivePreviewFace[] {
    if (config.livePreviewFaces) return config.livePreviewFaces;
    const legacy = config.livePreview;
    return legacy ? [{name: "", imageUrl: legacy.imageUrl, areas: [{
        ...legacy, font: "SANS", color: "#ffffff", size: 7, alignment: "CENTER", rotation: 0, curve: 0,
    } satisfies StyledPreviewArea]}] : [];
}

function fieldsFor(config: PersonalizationConfig, index: number) {
    const faces = config.enabled ? facesOf(config) : [];
    const face = faces[index] ?? faces[0];
    const areas = (face?.areas ?? []).flatMap((area, key) => {
        const type = area.photo?.optionImage ? "IMAGE_SELECT" : area.photo ? "FILE_UPLOAD" : "TEXT";
        const field = config.fields.find(item => item.id === area.fieldId && item.fieldType === type);
        return field ? [{area, field, key}] : [];
    });
    return {faces, face, areas};
}

export function previewUsesField(config: PersonalizationConfig, index: number, key: string) {
    return fieldsFor(config, index).areas.some(({field}) => keyOf(field) === key);
}

function optionUrl(field: PersonalizationField, value: string) {
    return field.fieldType === "IMAGE_SELECT" ? field.imageOptions?.find(option => option.label === value)?.imageUrl : undefined;
}

export function previewImages(config: PersonalizationConfig, values: ValueMap) {
    const linked = new Set(facesOf(config).flatMap(face => face.areas.filter(area => area.photo).map(area => area.fieldId)));
    return config.fields.flatMap(field => {
        const value = values[keyOf(field)];
        if (field.id == null || !linked.has(field.id) || typeof value !== "string") return [];
        return [{fieldId: field.id, value, optionUrl: optionUrl(field, value)}];
    });
}

function curvedText(graphemes: string[], area: StyledPreviewArea, style: NubeComponentStyle): NubeComponent {
    // Keep rendering proportional to the visible arc. The input and cart retain the entire value.
    const capacity = Math.max(2, Math.min(72, Math.floor(area.width / area.size * 1.7)));
    const glyphs = graphemes.length <= capacity ? graphemes : [...graphemes.slice(0, capacity - 1), "…"];
    const width = Math.min(100, glyphs.length * area.size / area.width * 65);
    const start = area.alignment === "START" ? 0 : area.alignment === "END" ? 100 - width : (100 - width) / 2;
    const step = width / glyphs.length;
    return {type: "col", style: {position: "absolute", inset: "0", transform: `rotate(${area.rotation}deg)`},
        children: glyphs.map((glyph, index) => {
            const t = (index + 0.5) / glyphs.length;
            const y = 50 + area.curve * (0.5 - 4 * t * (1 - t));
            const slope = (8 * t - 4) * area.curve * area.height / (area.width * width);
            const angle = Math.atan(slope) * 180 / Math.PI;
            return <Text key={index} color={area.color} style={{...style, position: "absolute",
                left: `${start + step * (index + 0.5)}%`, top: `${y}%`, whiteSpace: "pre",
                transform: `translate(-50%, -50%) rotate(${angle.toFixed(2)}deg)`}}>{glyph}</Text>;
        })};
}

function positionedText(text: string, area: StyledPreviewArea, key: number): NubeComponent {
    // Older engines render the whole string as straight text rather than split a cluster.
    const graphemes = area.curve && graphemeSegmenter
        ? Array.from(graphemeSegmenter.segment(text), ({segment}) => segment) : undefined;
    const size = graphemes ? area.size
        : Math.min(area.size, area.width / Math.max(2, Array.from(text).length) * 1.35, area.height / 2);
    const style: NubeComponentStyle = {margin: "0", padding: "0", fontFamily: fontFamilies[area.font],
        fontWeight: "700", fontSize: `clamp(8px, ${size}cqw, 54px)`, lineHeight: "1",
        textShadow: "0 1px 3px #151515, 0 0 3px #151515"};
    return <Column key={key} gap={0} style={{position: "absolute", display: "grid", alignItems: "center",
        top: `${area.top}%`, left: `${area.left}%`, width: `${area.width}%`, height: `${area.height}%`,
        overflow: "hidden", pointerEvents: "none"}}>
        {graphemes ? curvedText(graphemes, area, style) :
            <Text color={area.color} style={{...style, overflowWrap: "anywhere", textAlign: textAlignments[area.alignment],
                transform: `rotate(${area.rotation}deg)`}}>{text}</Text>}
    </Column>;
}

type PhotoRender = (face: number, area: number, config: StyledPreviewArea, label: string, value: string, optionUrl?: string) =>
    ReturnType<ReturnType<typeof createBuyerPhotoPreview>["render"]>;

export function livePreview(config: PersonalizationConfig, values: ValueMap, index: number,
                            onFaceChange: (index: number) => void, variantId?: number, renderPhoto?: PhotoRender) {
    const {faces, face, areas} = fieldsFor(config, index);
    if (!face || !areas.length) return undefined;
    const imageUrl = face.variantImages?.find(image => image.variantId === variantId)?.imageUrl ?? face.imageUrl;
    const copy = messages(config.locale);
    const faceIndex = faces.indexOf(face);
    const content: {overlay?: NubeComponent; controls?: NubeComponent}[] = areas.map(({area, field, key}) => {
        const input = values[keyOf(field)];
        const value = typeof input === "string" ? input : "";
        if (area.photo) return renderPhoto?.(faceIndex, key, area, field.label, value, optionUrl(field, value)) ?? {};
        const text = value.trim();
        return text ? {overlay: positionedText(text, area, key)} : {};
    });
    const photo: NubeComponent = {type: "col", gap: 0, style: {position: "relative", overflow: "hidden", width: "100%",
        containerType: "inline-size", backgroundColor: "color-mix(in srgb, var(--main-foreground, #303030) 5%, transparent)"},
        children: [
            <Image src={imageUrl} alt={copy.livePreviewImage} width="100%" style={{display: "block", height: "auto", margin: "0"}}/>,
            ...content.flatMap(({overlay}) => overlay ? [overlay] : []),
        ]};
    const instruction = content.some(area => area.overlay) || areas.some(({area}) => area.photo) ? copy.livePreviewGuide
        : areas.length === 1 ? copy.livePreviewEmpty(areas[0].field.label) : copy.livePreviewEmptyFace;
    return Column({gap: 6, style: {margin: "12px 0", maxWidth: "360px", color: "var(--main-foreground, #303030)"},
        children: [<Text style={{fontWeight: "600", fontSize: "14px", margin: "0"}}>{copy.livePreviewTitle}</Text>,
        faces.length > 1 ? <Select name="ncf-preview-face" label={copy.livePreviewFace} value={String(faces.indexOf(face))}
            options={faces.map(({name}, i) => ({label: name, value: String(i)}))}
            onChange={event => {
                const next = Number(event.value);
                if (event.value !== "" && Number.isInteger(next) && faces[next]) onFaceChange(next);
            }}/> : <Column gap={0}/>,
        photo, ...content.flatMap(({controls}) => controls ? [controls] : []),
        <Text style={{fontSize: "13px", margin: "0"}}>{instruction}</Text>],
    });
}
