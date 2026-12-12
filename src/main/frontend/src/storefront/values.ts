import type { PersonalizationField } from "../shared/config";
import { isTemporal, temporalValue } from "./temporal-fields";
import { messages } from "../shared/i18n";
import { uploadReferences, uploadValues, uploadDisplay } from "./buyer-uploads";

import { type QuantityMap, quantityError, quantityText } from "./quantity-options";
export type FieldValue = string | string[] | QuantityMap;
export type ValueMap = Record<string, FieldValue>;

export type FieldError = { propertyName: string; label: string; message: string };

/** Chave usada tanto no `name` do componente quanto no `properties[...]` enviado. */
export function keyOf(field: PersonalizationField): string {
	return field.propertyName || field.label;
}

export function validate(
	fields: PersonalizationField[],
	values: ValueMap,
	locale?: string | null,
): FieldError[] {
	const text = messages(locale);
	const errors: FieldError[] = [];
	for (const field of fields) {
		const key = keyOf(field);
		const raw = values[key];
		const value = typeof raw === "string" ? raw.trim() : "";
        if (field.fieldType === "FILE_UPLOAD") {
            if ((field.required && !value) || (value && (uploadValues(value).length !== value.split("\n").length || uploadValues(value).length > (field.maxFiles ?? 1))))
                errors.push({ propertyName: key, label: field.label, message: "Conclua o envio do arquivo antes de adicionar o produto." });
            continue;
        }

        if (field.fieldType === "QUANTITY_SELECT") {
            const error = quantityError(field, raw, locale);
            if (error) errors.push({ propertyName: key, label: field.label, message: error });
            continue;
        }
        if (field.fieldType === "CHECKBOX" && field.options.length) {
            const choices = Array.isArray(raw) ? raw : [];
            if ((raw != null && raw !== "" && !Array.isArray(raw)) || choices.some(choice => !field.options.includes(choice))) {
                errors.push({ propertyName: key, label: field.label, message: text.select });
            } else {
                const count = new Set(choices).size;
                const minimum = Math.max(field.required ? 1 : 0, field.minSelections ?? 0);
                if (count < minimum) errors.push({ propertyName: key, label: field.label,
                    message: field.minSelections ? text.minSelections(minimum) : text.required });
                else if (field.maxSelections != null && count > field.maxSelections)
                    errors.push({ propertyName: key, label: field.label, message: text.maxSelections(field.maxSelections) });
            }
            continue;
        }
		if ((field.required || field.fieldType === "SELECT") && !value) {
			errors.push({ propertyName: key, label: field.label, message: text.required });
			continue;
		}
		// Checkboxes have no text length or format constraints.
		if (field.fieldType === "CHECKBOX") {
			if (value && !["Sim", "Sí"].includes(value)) errors.push({ propertyName: key, label: field.label, message: text.select });
			continue;
		}
		if (!value) {
			continue;
		}
        if (isTemporal(field.fieldType)) {
            const result = temporalValue(field, value);
            if ("error" in result) {
                errors.push({ propertyName: key, label: field.label, message: text.temporal[result.error] });
            }
            continue;
        }
		if (field.maxLength != null && value.length > field.maxLength) {
			errors.push({
				propertyName: key,
				label: field.label,
				message: text.maxLength(field.maxLength),
			});
			continue;
		}
		if (field.fieldType === "NUMBER" && !/^-?\d+([.,]\d+)?$/.test(value)) {
			errors.push({ propertyName: key, label: field.label, message: text.number });
			continue;
		}
		if ((field.fieldType === "SELECT" || field.fieldType === "IMAGE_SELECT" || field.fieldType === "COLOR_SELECT") && !field.options.includes(value)) {
			errors.push({ propertyName: key, label: field.label, message: text.select });
			continue;
		}
		if (field.validationPattern) {
			const error = patternError(field, value, locale);
			if (error) {
				errors.push(error);
			}
		}
	}
	return errors;
}

/**
 * Regex vem do banco e e editada pelo lojista, entao um padrao invalido nao pode
 * derrubar o script nem bloquear a compra: tratamos como "sem validacao".
 */
function patternError(
	field: PersonalizationField,
	value: string,
	locale?: string | null,
): FieldError | null {
	let pattern: RegExp;
	try {
		pattern = new RegExp(field.validationPattern as string);
	} catch {
		return null;
	}
	if (pattern.test(value)) {
		return null;
	}
	return {
		propertyName: keyOf(field),
		label: field.label,
		message: messages(locale).pattern,
	};
}

/**
 * Monta o payload de `properties` do `cart:add`. Precisa ser objeto, nunca array:
 * o bridge da loja faz `Object.entries(...)` para gerar `properties[chave]`.
 */
export function toCartProperties(
	fields: PersonalizationField[],
	values: ValueMap,
    variant?: number | null,
): Record<string, string> {
	const properties: Record<string, string> = {};
	for (const field of fields) {
		const key = keyOf(field);
		const raw = values[key];
		const value = typeof raw === "string" ? raw.trim() : "";
        if (field.fieldType === "QUANTITY_SELECT") {
            const answer = quantityText(field, raw);
            if (answer) properties[key] = answer;
        } else if (field.fieldType === "CHECKBOX" && field.options.length) {
            const choices = Array.isArray(raw) ? raw : [];
            const selected = [...new Set(field.options)].filter(option => choices.includes(option));
            if (selected.length) properties[key] = selected.join(", ");
        } else if (value && isTemporal(field.fieldType)) {
            const result = temporalValue(field, value);
            if ("display" in result) {
                properties[key] = result.display;
                if (field.id != null) properties[`_ncf_temporal_${field.id}`] = result.canonical;
            }
        } else if (value && field.fieldType === "FILE_UPLOAD") {
            properties[key] = uploadReferences(value);
            properties[field.label.replace(/\[/g,"(").replace(/\]/g,")").trim()] = uploadDisplay(value).slice(0,500);
        } else if (value) {
			properties[key] = value;
            if (field.fieldType === "IMAGE_SELECT" && field.id != null) {
                const option = field.imageOptions?.find(image => image.label === value);
                const reference = option?.productionVariantRefs?.[String(variant)] ?? option?.productionRef;
                if (reference) properties[`_ncf_image_${field.id}`] = reference;
            }
		}
	}
	return properties;
}

export function hasAnyValue(properties: Record<string, string>): boolean {
	return Object.keys(properties).length > 0;
}
