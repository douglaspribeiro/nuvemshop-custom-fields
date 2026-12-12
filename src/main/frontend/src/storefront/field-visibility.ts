import type { PersonalizationConfig, PersonalizationField } from "../shared/config";
import { fieldsForVariant } from "../shared/variants";
import { keyOf, type ValueMap } from "./values";

export function hasFieldConditions(fields: PersonalizationField[]): boolean {
    return fields.some(field => field.visibilityCondition != null);
}

export function hasCartFieldConditions(config: PersonalizationConfig, variant: number | null | undefined): boolean {
    // Without a confirmed variant, the add could target any conditional field scope.
    return hasFieldConditions(variant != null && Number.isSafeInteger(variant) && variant > 0
        ? fieldsForVariant(config, variant) : config.fields);
}

export function visibleFields(fields: PersonalizationField[], values: ValueMap): PersonalizationField[] {
    if (!hasFieldConditions(fields)) return fields;
    const sources = new Map(fields.filter(field => field.fieldType === "SELECT" && !field.visibilityCondition)
        .map(field => [field.id, field]));
    return fields.filter(field => {
        const condition = field.visibilityCondition;
        if (!condition) return true;
        const source = sources.get(condition.sourceId);
        return field.fieldType === "TEXT" && source != null && source.options.includes(condition.option)
            && values[keyOf(source)] === condition.option;
    });
}

export function clearHiddenAnswers(fields: PersonalizationField[], active: PersonalizationField[], values: ValueMap) {
    const activeSet = new Set(active);
    for (const field of fields) {
        if (field.visibilityCondition && !activeSet.has(field)) delete values[keyOf(field)];
    }
}

export function conditionalPurchaseUnavailable(locale: string): string {
    return locale.startsWith("es")
        ? "La compra con condiciones no está disponible por este botón."
        : "A compra com condições está indisponível por este botão.";
}
