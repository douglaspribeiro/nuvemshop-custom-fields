import { readFileSync } from "node:fs";
import { JSDOM } from "jsdom";
import { afterEach, expect, it, vi } from "vitest";
import { PersonalizationFields } from "./PersonalizationFields";
import { temporalRestrictionsHint } from "./temporal-fields";
import type { PersonalizationField } from "../shared/config";

const personalizerSource = readFileSync(
    new URL("../../../resources/static/assets/nuvemshop-personalizer.js", import.meta.url),
    "utf8"
);

let dom: JSDOM;
afterEach(() => {
    dom?.window.close();
    vi.unstubAllGlobals();
});

async function mountLegacyTemporal(field: Record<string, unknown>, locale: string,
    variant?: { cartProperties: Record<string, string> }) {
    dom = new JSDOM(`<!doctype html><html><body>
        <form action="/comprar/" method="post" class="js-product-form">
            <input type="hidden" name="add_to_cart" value="5001">
            ${variant ? '<input type="hidden" name="variant_id" value="101">' : ""}
            <button type="submit" class="js-prod-submit-form">Comprar</button>
        </form>
        <script src="https://app.test/assets/nuvemshop-personalizer.js?store=123"></script>
    </body></html>`, { url: "https://loja.test/produtos/bolo", runScripts: "outside-only" });

    const fetch = vi.fn(async (url: string) => {
        if (url.includes("/personalization")) {
            return {
                ok: true,
                json: async () => ({
                    enabled: true, locale, fields: [field],
                    ...(variant ? { variantRestricted: true, variantIds: [101] } : {}),
                }),
            };
        }
        return { ok: true, json: async () => ({}) };
    });
    Object.assign(dom.window, {
        fetch,
        LS: {
            store: { id: 123 },
            product: { id: 5001 },
            cart: variant ? { items: [{ product_id: 5001, variant_id: 101, properties: variant.cartProperties }] } : undefined,
        },
    });
    dom.window.eval(personalizerSource);

    await vi.waitFor(() => {
        expect(dom.window.document.querySelector("[data-ncf-temporal-property]")).not.toBeNull();
    });
    const input = dom.window.document.querySelector<HTMLInputElement & { ncfSyncTemporal?: () => void }>(
        "[data-ncf-temporal-property]"
    )!;
    return { doc: dom.window.document, input };
}

it("validates format before min/max and rejects malformed DATE_TIME and DATE values in legacy personalizer", async () => {
    const { input } = await mountLegacyTemporal({
        id: 41,
        label: "Agendamento",
        fieldType: "DATE_TIME",
        required: true,
        temporalMin: "2026-12-01T09:00",
        temporalMax: "2026-12-31T18:00",
        temporalDays: "1,2,3,4,5",
        temporalZone: "America/Sao_Paulo",
    }, "pt-BR");

    // Change type to text in jsdom so malformed values can be assigned directly without browser sanitization.
    input.type = "text";

    for (const invalid of ["2026-11-01", "2026-12-10", "2026-12-10T", "2026-12-10T10:00T00"]) {
        input.value = invalid;
        input.ncfSyncTemporal?.();
        expect(input.validationMessage).toContain("formato indicado");
    }

    input.value = "2026-11-30T10:00";
    input.ncfSyncTemporal?.();
    expect(input.validationMessage).toContain("limites permitidos");

    input.value = "2026-12-10T10:00";
    input.ncfSyncTemporal?.();
    expect(input.validationMessage).toBe("");
});

it("rejects DATE values containing a time separator in legacy personalizer", async () => {
    const { input } = await mountLegacyTemporal({
        id: 42,
        label: "Data",
        fieldType: "DATE",
        required: true,
        temporalMin: "2026-12-01",
        temporalMax: "2026-12-31",
    }, "es-AR");

    input.type = "text";
    input.value = "2026-12-10T10:00";
    input.ncfSyncTemporal?.();
    expect(input.validationMessage).toContain("formato indicado");
});

it("renders temporal restrictions before submission in PT-BR and ES across legacy and SDK components", async () => {
    const ptField: PersonalizationField = {
        id: 50,
        label: "Agendamento",
        propertyName: "Agendamento",
        fieldType: "DATE_TIME",
        required: true,
        options: [],
        maxLength: null,
        placeholder: null,
        validationPattern: null,
        temporalMin: "2026-12-01T09:00",
        temporalMax: "2026-12-31T18:00",
        temporalDays: "1,3,5",
        temporalZone: "America/Sao_Paulo",
    };

    expect(temporalRestrictionsHint(ptField, "pt-BR"))
        .toBe("De 01/12/2026 09:00 a 31/12/2026 18:00 · Dias permitidos: Seg, Qua, Sex · Fuso: America/Sao_Paulo");
    expect(temporalRestrictionsHint(ptField, "es-AR"))
        .toBe("De 01/12/2026 09:00 a 31/12/2026 18:00 · Días permitidos: Lun, Mié, Vie · Zona horaria: America/Sao_Paulo");

    const { doc: ptDoc } = await mountLegacyTemporal(ptField, "pt-BR");
    const ptHint = ptDoc.querySelector(".ncf-temporal-help")?.textContent ?? "";
    expect(ptHint).toContain("De 01/12/2026 09:00 a 31/12/2026 18:00");
    expect(ptHint).toContain("Dias permitidos: Seg, Qua, Sex");
    expect(ptHint).toContain("Fuso: America/Sao_Paulo");

    dom.window.close();

    const { doc: esDoc } = await mountLegacyTemporal(ptField, "es-AR");
    const esHint = esDoc.querySelector(".ncf-temporal-help")?.textContent ?? "";
    expect(esHint).toContain("Días permitidos: Lun, Mié, Vie");
    expect(esHint).toContain("Zona horaria: America/Sao_Paulo");

    vi.stubGlobal("self", { __APP_DATA__: { id: "test-storefront" } });
    const sdkTree = JSON.stringify(PersonalizationFields({
        fields: [ptField],
        errors: [],
        locale: "es-AR",
        onValueChange: () => {},
    }));
    expect(sdkTree).toContain("Días permitidos: Lun, Mié, Vie");
    expect(sdkTree).toContain("Zona horaria: America/Sao_Paulo");
});

it("compares both temporal properties when adding a restricted variant already in the cart", async () => {
    const cartProperties = { Data: "29/02/2028", _ncf_temporal_41: "2028-02-29" };
    const { doc, input } = await mountLegacyTemporal({
        id: 41, label: "Data", fieldType: "DATE", required: true,
    }, "pt-BR", { cartProperties });
    const form = doc.querySelector("form")!;
    const submit = async () => {
        const reached = vi.fn((event: Event) => event.preventDefault());
        form.addEventListener("submit", reached);
        form.querySelector<HTMLButtonElement>("button[type=submit]")!.click();
        await new Promise(resolve => setTimeout(resolve, 0));
        form.removeEventListener("submit", reached);
        return reached.mock.calls.length === 0;
    };

    input.value = "2028-02-29";
    expect(await submit()).toBe(false);
    expect(new dom.window.FormData(form).get("properties[_ncf_temporal_41]")).toBe("2028-02-29");

    cartProperties._ncf_temporal_41 = "2028-02-28";
    expect(await submit()).toBe(true);
    expect(form.querySelector(".ncf-cart-conflict")?.textContent).toContain("já está no carrinho com outros dados");
});
