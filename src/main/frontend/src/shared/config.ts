import type { NubeSDK, NubeSDKState } from "@tiendanube/nube-sdk-types";

export type FieldType = "TEXT" | "NUMBER" | "SELECT" | "TEXTAREA" | "IMAGE_SELECT" | "COLOR_SELECT" | "CHECKBOX" | "QUANTITY_SELECT" | "FILE_UPLOAD" | "DATE" | "TIME" | "DATE_TIME";

/** Espelha br.com.nuvemcustomfields.dto.FieldResponse. */
export type PersonalizationField = {
    variantId?: number;
    id?: number;
    visibilityCondition?: { sourceId: number; option: string };
    maxFiles?: number;
    temporalMin?: string | null;
    temporalMax?: string | null;
    temporalDays?: string | null;
    temporalZone?: string | null;
    quantityColumns?: 1 | 2 | 3 | null;
    minSelections?: number | null;
    maxSelections?: number | null;
    locale?: string;
    maxFileBytes?: number;
	label: string;
	fieldType: FieldType;
	required: boolean;
	maxLength: number | null;
	placeholder: string | null;
	validationPattern: string | null;
	propertyName: string;
	options: string[];
	colorOptions?: {label: string; color: string}[];
	imageOptions?: { label: string; thumbnailUrl: string; imageUrl: string; productionRef?: string; productionVariantRefs?: Record<string, string> }[];
	showImageZoom?: boolean;
	showColorNames?: boolean;
	mobileImageColumns?: 2 | 3 | null;
};

/** Espelha br.com.nuvemcustomfields.dto.PersonalizationStyleResponse. */
export type PersonalizationStyle = {
	productTextColor: string | null;
	checkoutTextColor: string | null;
	cartTextColor: string | null;
	locale: string;
};

/** Espelha br.com.nuvemcustomfields.dto.PersonalizationResponse. */
export type LivePreviewArea = {
    fieldId: number;
    left: number;
    top: number;
    width: number;
    height: number;
};

export type LivePreviewConfig = LivePreviewArea & {imageUrl: string};

export type StyledPreviewArea = LivePreviewArea & {
    font: "SANS" | "SERIF" | "MONO";
    color: string;
    size: number;
    alignment: "START" | "CENTER" | "END";
    rotation: number;
    curve: number;
    photo?: {position: boolean; scale: boolean; crop: boolean; rotate: boolean; optionImage?: boolean};
};

type PreviewVariantImage = {variantId: number; imageUrl: string};

export type LivePreviewFace = {
    name: string; imageUrl: string; areas: StyledPreviewArea[]; variantImages?: PreviewVariantImage[];
};

export type PersonalizationConfig = {
    variantRestricted?: boolean;
    independentVariants?: boolean;
    variantFields?: Record<string, PersonalizationField[]>;
    variantIds?: number[];
	enabled: boolean;
    paused?: boolean;
    complements?: boolean;
    livePreview?: LivePreviewConfig;
    livePreviewFaces?: LivePreviewFace[];
    livePreviewRevision?: string;
	fields: PersonalizationField[];
	style: PersonalizationStyle;
	locale: string;
};

export const DISABLED: PersonalizationConfig = {
	enabled: false,
	fields: [],
	style: { productTextColor: null, checkoutTextColor: null, cartTextColor: null, locale: "pt-BR" },
	locale: "pt-BR",
};

export function appOrigin(): string {
	return __APP_ORIGIN__;
}

export function safeState(nube: NubeSDK): NubeSDKState | null {
	try {
		return nube.getState();
	} catch {
		return null;
	}
}

export function storeId(state: NubeSDKState | null): number | null {
	const id = state?.store?.id;
	return typeof id === "number" && id > 0 ? id : null;
}

/**
 * O productId nao vem no state em nivel "minimal" de forma garantida, entao o
 * chamador resolve e passa; aqui so buscamos a config.
 */
export async function fetchConfig(
	store: number,
	productId: number,
): Promise<PersonalizationConfig> {
	try {
		return await fetchConfigRequired(store, productId);
	} catch {
		return DISABLED;
	}
}

/** Checkout must distinguish an unconfigured product from a failed policy lookup. */
export async function fetchConfigRequired(store: number, productId: number, timeoutMs = 15000): Promise<PersonalizationConfig> {
    const response = await fetch(`${appOrigin()}/public/stores/${store}/personalization?productId=${productId}`,
        { headers: { Accept: "application/json" }, cache: "no-store", signal: AbortSignal.timeout(timeoutMs) });
    if (!response.ok) throw new Error("personalization_policy_unavailable");
    const body = await response.json() as PersonalizationConfig;
    if (typeof body?.enabled !== "boolean" || (body.enabled && !Array.isArray(body.fields)))
        throw new Error("personalization_policy_invalid");
    return body.enabled ? normalize(body) : body.paused === true
        ? {...DISABLED, paused: true, complements: body.complements === true,
            locale: body.locale || DISABLED.locale, style: body.style || DISABLED.style}
        : body.complements === true ? {...DISABLED, complements: true} : DISABLED;
}

function validPreviewArea(preview: LivePreviewArea | undefined): boolean {
    if (!preview || !Number.isSafeInteger(preview.fieldId) || preview.fieldId <= 0) return false;
    const {left, top, width, height} = preview;
    return [left, top, width, height].every(Number.isInteger) && left >= 0 && top >= 0 && width >= 10 && height >= 10
        && left + width <= 100 && top + height <= 100;
}

function validPreviewImage(imageUrl: string): boolean {
    if (typeof imageUrl !== "string") return false;
    try {
        const url = new URL(imageUrl);
        return url.protocol === "https:" && !url.username && !url.password && !url.hash;
    } catch {
        return false;
    }
}

function normalizePreviewFaces(faces: LivePreviewFace[] | undefined): LivePreviewFace[] | undefined {
    if (!Array.isArray(faces) || faces.length > 4) return undefined;
    const within = (value: number, min: number, max: number) => Number.isInteger(value) && value >= min && value <= max;
    return faces.filter(face => face && typeof face.name === "string" && face.name.trim() && face.name.length <= 40
        && validPreviewImage(face.imageUrl) && Array.isArray(face.areas) && face.areas.length >= 1 && face.areas.length <= 4
        && face.areas.every(area => validPreviewArea(area) && (area.photo != null
            ? [area.photo.position, area.photo.scale, area.photo.crop, area.photo.rotate].every(flag => typeof flag === "boolean")
                && (area.photo.optionImage === undefined || area.photo.optionImage === true)
            : ["SANS", "SERIF", "MONO"].includes(area.font)
            && typeof area.color === "string" && /^#[a-f0-9]{6}$/i.test(area.color) && within(area.size, 2, 15)
            && ["START", "CENTER", "END"].includes(area.alignment) && within(area.rotation, -90, 90)
            && within(area.curve, -60, 60))))
        .map(({variantImages, ...face}) => ({
            ...face,
            variantImages: Array.isArray(variantImages) ? variantImages
                .filter(image => image && Number.isSafeInteger(image.variantId) && image.variantId > 0
                    && validPreviewImage(image.imageUrl)) : [],
        }));
}

function normalize(config: PersonalizationConfig): PersonalizationConfig {
    const fieldList = config.variantFields ? Object.entries(config.variantFields).flatMap(([id, fields]) =>
        fields.map(field => ({ ...field, variantId: Number(id) }))) : config.fields;
	return {
		enabled: true,
        complements: config.complements === true,
        variantRestricted: config.variantRestricted === true,
        independentVariants: config.variantFields != null,
        variantIds: (config.variantIds ?? []).filter(id => Number.isSafeInteger(id) && id > 0),
        ...(config.livePreview && validPreviewArea(config.livePreview) && validPreviewImage(config.livePreview.imageUrl)
            ? {livePreview: config.livePreview} : {}),
        ...(config.livePreviewFaces ? {livePreviewFaces: normalizePreviewFaces(config.livePreviewFaces)} : {}),
        ...(typeof config.livePreviewRevision === "string" && /^[a-f0-9]{64}$/.test(config.livePreviewRevision)
            ? {livePreviewRevision: config.livePreviewRevision} : {}),
		fields: (fieldList ?? []).filter((field) => !!field?.label).map(field => ({
            ...field,
            locale: config.locale,
            imageOptions: (field.imageOptions ?? []).map(option => ({...option,
                thumbnailUrl: new URL(option.thumbnailUrl, appOrigin()).href,
                imageUrl: new URL(option.imageUrl, appOrigin()).href,
            })),
        })),
		style: config.style ?? DISABLED.style,
		locale: config.locale ?? DISABLED.locale,
	};
}

/** Nome do input tal como o carrinho/pedido da Nuvemshop espera. */
export function propertyInputName(field: PersonalizationField): string {
	return `properties[${field.propertyName || field.label}]`;
}
