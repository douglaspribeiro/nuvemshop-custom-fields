import { readFileSync } from "node:fs";
import { JSDOM } from "jsdom";
import { expect, it } from "vitest";

const script = readFileSync(new URL("../../../resources/static/assets/admin-live-preview.js", import.meta.url), "utf8");

it("handles image loading, failures and area edits in the preview editor", () => {
    const dom = new JSDOM(`<form data-live-preview-form>
        <select name="imageId"><option value="">Selecione</option>
            <option value="1" data-image-url="https://cdn.example.test/image.jpg">Imagem 1</option>
        </select>
        <input name="left" type="number" value="10">
        <input name="top" type="number" value="20">
        <input name="width" type="number" value="70">
        <input name="height" type="number" value="40">
        <figure data-live-preview-figure hidden>
            <img data-live-preview-image>
            <span data-live-preview-area hidden></span>
        </figure>
        <p data-live-preview-status data-loading="Carregando" data-error="Falhou" data-invalid="Área inválida"></p>
    </form>`, { runScripts: "outside-only" });
    const doc = dom.window.document;
    const picker = doc.querySelector("select")!;
    const figure = doc.querySelector("figure")!;
    const image = doc.querySelector("img")!;
    const status = doc.querySelector("p")!;
    const area = doc.querySelector("span")!;
    const left = doc.querySelector<HTMLInputElement>("[name='left']")!;
    const dispatch = (element: HTMLElement, type: string) => element.dispatchEvent(new dom.window.Event(type));
    try {
        dom.window.eval(script);
        expect(figure.hidden).toBe(true);
        expect(status.textContent).toBe("");
        picker.value = "1";
        dispatch(picker, "change");
        expect(status.textContent).toBe("Carregando");
        dispatch(image, "load");
        expect(figure.hidden).toBe(false);
        expect(area.style.top).toBe("20%");
        expect(area.hidden).toBe(false);
        left.value = "90";
        dispatch(left, "input");
        expect(area.hidden).toBe(true);
        expect(status.textContent).toBe("Área inválida");
        dispatch(image, "error");
        expect(figure.hidden).toBe(true);
        expect(status.textContent).toBe("Falhou");
    } finally {
        dom.window.close();
    }
});
