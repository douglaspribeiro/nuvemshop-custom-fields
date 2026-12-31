// WCAG 2.x relative luminance / contrast ratio, mirroring the luminance
// calculation the cashback widget already uses for its button text.
const MIN_CONTRAST = 4.5;

function parseHex(value: unknown): [number, number, number] | undefined {
    if (typeof value !== "string") return undefined;
    const match = /^#([0-9a-f]{3}|[0-9a-f]{6})$/i.exec(value.trim());
    if (!match) return undefined;
    const hex = match[1].length === 3
        ? match[1].split("").map(digit => digit + digit).join("")
        : match[1];
    return [0, 2, 4].map(index => Number.parseInt(hex.slice(index, index + 2), 16)) as [number, number, number];
}

function luminance([red, green, blue]: [number, number, number]) {
    const [r, g, b] = [red, green, blue].map(channel => {
        const srgb = channel / 255;
        return srgb <= 0.04045 ? srgb / 12.92 : ((srgb + 0.055) / 1.055) ** 2.4;
    });
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

export function contrastRatio(background: unknown, foreground: unknown): number | undefined {
    const bg = parseHex(background);
    const fg = parseHex(foreground);
    if (!bg || !fg) return undefined;
    const [lighter, darker] = [luminance(bg), luminance(fg)].sort((a, b) => b - a);
    return (lighter + 0.05) / (darker + 0.05);
}

/**
 * Keeps the merchant-chosen text color when it is readable on the chosen
 * background (contrast >= 4.5:1); otherwise falls back to black or white,
 * whichever contrasts more, so an illegible combination never reaches the PDP.
 */
export function readableForeground(background: unknown, foreground: unknown): string {
    const ratio = contrastRatio(background, foreground);
    if (ratio !== undefined && ratio >= MIN_CONTRAST && typeof foreground === "string") {
        return foreground;
    }
    const bg = parseHex(background);
    if (!bg) return typeof foreground === "string" && parseHex(foreground) ? foreground : "#111111";
    return luminance(bg) > 0.179 ? "#000000" : "#FFFFFF";
}
