import type { FieldType, PersonalizationField } from "../shared/config";

const inputTypes = { DATE: "date", TIME: "time", DATE_TIME: "datetime-local" } as const;
type TemporalType = keyof typeof inputTypes;

export function isTemporal(type: FieldType): type is TemporalType {
    return Object.prototype.hasOwnProperty.call(inputTypes, type);
}

export function configureTemporalInput(input: HTMLInputElement, field: PersonalizationField) {
    if (!isTemporal(field.fieldType)) return;
    input.type = inputTypes[field.fieldType];
    if (field.temporalMin) input.min = field.temporalMin;
    if (field.temporalMax) input.max = field.temporalMax;
}

export function temporalPlaceholder(type: TemporalType) {
    const date = "DD/MM/AAAA";
    return type === "TIME" ? "HH:mm" : type === "DATE" ? date : `${date} HH:mm`;
}

const PT_DAYS = ["", "Seg", "Ter", "Qua", "Qui", "Sex", "Sáb", "Dom"];
const ES_DAYS = ["", "Lun", "Mar", "Mié", "Jue", "Vie", "Sáb", "Dom"];

function formatBound(value: string): string {
    const [date, time] = value.split("T");
    if (/^\d{4}-\d{2}-\d{2}$/.test(date)) {
        const displayDate = date.split("-").reverse().join("/");
        return time ? `${displayDate} ${time}` : displayDate;
    }
    return value;
}

export function temporalRestrictionsHint(field: PersonalizationField, locale?: string | null): string {
    if (!isTemporal(field.fieldType)) return "";
    const spanish = typeof locale === "string" && locale.toLowerCase().startsWith("es");
    const parts: string[] = [];
    if (field.temporalMin && field.temporalMax) {
        const min = formatBound(field.temporalMin);
        const max = formatBound(field.temporalMax);
        parts.push(spanish ? `De ${min} a ${max}` : `De ${min} a ${max}`);
    } else if (field.temporalMin) {
        const min = formatBound(field.temporalMin);
        parts.push(spanish ? `Desde ${min}` : `A partir de ${min}`);
    } else if (field.temporalMax) {
        const max = formatBound(field.temporalMax);
        parts.push(spanish ? `Hasta ${max}` : `Até ${max}`);
    }
    if (field.fieldType !== "TIME" && field.temporalDays) {
        const labels = spanish ? ES_DAYS : PT_DAYS;
        const days = field.temporalDays.split(",").map(day => labels[Number(day)]).filter(Boolean);
        if (days.length) {
            parts.push(spanish ? `Días permitidos: ${days.join(", ")}` : `Dias permitidos: ${days.join(", ")}`);
        }
    }
    if (field.fieldType === "DATE_TIME" && field.temporalZone) {
        parts.push(spanish ? `Zona horaria: ${field.temporalZone}` : `Fuso: ${field.temporalZone}`);
    }
    return parts.join(" · ");
}

type TemporalResult = { canonical: string; display: string } | { error: "format" | "range" | "day" | "zone" };

// The SDK text field can receive localized input. Native controls always return ISO local values.
export function temporalValue(field: PersonalizationField, value: string): TemporalResult {
    const localized = /^(\d{2})\/(\d{2})\/(\d{4})(?: (\d{2}:\d{2}))?$/.exec(value);
    const local = localized
        ? `${localized[3]}-${localized[2]}-${localized[1]}${localized[4] ? `T${localized[4]}` : ""}`
        : value;
    const type = field.fieldType;
    const hasDate = type !== "TIME";
    const hasTime = type !== "DATE";
    const [date, time] = type === "DATE_TIME" ? local.split("T") : hasDate ? [local, ""] : ["", local];
    if (type === "DATE_TIME" && local !== `${date}T${time}`) return { error: "format" };
    if (hasTime && !/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(time ?? "")) return { error: "format" };
    const civilDate = Date.parse(`${date}T00:00:00Z`);
    if (hasDate && (!/^\d{4}-\d{2}-\d{2}$/.test(date) || date.startsWith("0000") ||
        !Number.isFinite(civilDate) || new Date(civilDate).toISOString().slice(0, 10) !== date)) return { error: "format" };
    if ((field.temporalMin && local < field.temporalMin) ||
        (field.temporalMax && local > field.temporalMax)) return { error: "range" };
    const weekday = new Date(civilDate).getUTCDay() || 7;
    if (hasDate && field.temporalDays && !field.temporalDays.split(",").includes(String(weekday))) return { error: "day" };
    const displayDate = hasDate ? date.split("-").reverse().join("/") : "";
    const display = [displayDate, time].filter(Boolean).join(" ");
    if (type === "DATE_TIME" && field.temporalZone) {
        const instant = resolveTemporalInstant(local, field.temporalZone);
        return instant ? { canonical: instant, display: `${display} (${field.temporalZone})` } : { error: "zone" };
    }
    return { canonical: local, display };
}

// Check offsets on both sides of a transition, then keep only exact wall-clock matches.
function resolveTemporalInstant(local: string, zone: string): string | null {
    try {
        const clock = new Intl.DateTimeFormat("en-CA", {
            timeZone: zone, year: "numeric", month: "2-digit", day: "2-digit",
            hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23",
        });
        const wallAt = (stamp: number) => {
            const parts = Object.fromEntries(clock.formatToParts(stamp).map(part => [part.type, part.value]));
            return `${parts.year.padStart(4, "0")}-${parts.month}-${parts.day}T${parts.hour}:${parts.minute}:${parts.second}`;
        };
        const localSeconds = local + ":00";
        const wall = Date.parse(localSeconds + "Z");
        const day = 86_400_000;
        const offsets = new Set([wall - day, wall, wall + day].map(stamp => Date.parse(wallAt(stamp) + "Z") - stamp));
        const matches = [...offsets].map(offset => wall - offset).filter(stamp => wallAt(stamp) === localSeconds);
        return matches.length === 1 ? new Date(matches[0]).toISOString() : null;
    } catch {
        return null;
    }
}
