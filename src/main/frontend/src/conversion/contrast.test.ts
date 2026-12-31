import {describe, expect, it} from "vitest";
import {contrastRatio, readableForeground} from "./contrast";

describe("conversion contrast", () => {
    it("keeps a readable merchant color pair", () => {
        expect(readableForeground("#ffffff", "#111111")).toBe("#111111");
        expect(contrastRatio("#ffffff", "#111111")).toBeGreaterThan(4.5);
    });

    it("replaces an illegible text color with black or white", () => {
        expect(readableForeground("#ffffff", "#eeeeee")).toBe("#000000");
        expect(readableForeground("#111111", "#222222")).toBe("#FFFFFF");
        expect(readableForeground("#fff", "#eee")).toBe("#000000");
    });

    it("falls back safely for invalid colors", () => {
        expect(readableForeground("not-a-color", "#123456")).toBe("#123456");
        expect(readableForeground("not-a-color", "also-not")).toBe("#111111");
        expect(contrastRatio("#ffffff", "red")).toBeUndefined();
    });
});
