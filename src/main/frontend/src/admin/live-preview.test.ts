import { readFileSync } from "node:fs";
import { JSDOM } from "jsdom";
import { expect, it } from "vitest";

const script = readFileSync(new URL("../../../resources/static/assets/admin-live-preview.js", import.meta.url), "utf8");

const editorHtml = `<form data-live-preview-form data-loading="Carregando" data-error="Falhou" data-invalid="Inválida" data-too-large="Composição excede o tamanho máximo" data-max-composition-bytes="65535">
    <input type="hidden" name="composition">
    <div data-faces></div>
    <div data-face-actions hidden><button type="button" data-add-face>Adicionar face</button></div>
    <p data-composition-status></p>
    <template data-face-template><fieldset data-face>
        <legend data-face-title></legend>
        <input name="faceName" required>
        <select name="imageId"><option value="">Selecione</option>
            <option value="11" data-image-url="https://cdn.example.test/front.jpg">Imagem 1</option>
            <option value="22" data-image-url="https://cdn.example.test/back.jpg">Imagem 2</option>
        </select>
        <div data-variant-images></div><button type="button" data-add-variant-image>Adicionar variação</button>
        <figure data-live-preview-figure hidden><img data-live-preview-image><div data-areas-overlay></div></figure>
        <p data-image-status></p><div data-areas></div>
        <button type="button" data-add-area>Adicionar área</button>
        <button type="button" data-remove-face>Remover face</button>
    </fieldset></template>
    <template data-variant-image-template><fieldset data-variant-image>
        <select name="previewVariantId"><option value="">Selecione</option><option value="101">Azul</option><option value="102">Verde</option></select>
        <select name="previewVariantImageId"><option value="">Selecione</option>
            <option value="22" data-image-url="https://cdn.example.test/back.jpg">Imagem 2</option>
        </select>
        <button type="button" data-remove-variant-image>Remover vínculo</button>
    </fieldset></template>
    <template data-area-template><fieldset data-area>
        <select name="fieldId"><option value="">Selecione</option><option value="31">Nome</option></select>
        <input name="left" type="number"><input name="top" type="number">
        <input name="width" type="number"><input name="height" type="number">
        <select name="font"><option>SANS</option><option>SERIF</option></select>
        <input name="color" type="color"><input name="size" type="number">
        <select name="alignment"><option>CENTER</option><option>START</option></select>
        <input name="rotation" type="number"><input name="curve" type="number">
        <button type="button" data-remove-area>Remover área</button>
    </fieldset></template>
</form>`;

function setup(faces: object[], html = editorHtml) {
    const dom = new JSDOM(html, {runScripts: "outside-only"});
    const form = dom.window.document.querySelector("form")!;
    form.dataset.model = JSON.stringify({faces});
    dom.window.eval(script);
    return {dom, form};
}

const area = {fieldId: 31, left: 10, top: 20, width: 70, height: 40, font: "SERIF",
    color: "#123456", alignment: "START", size: 5, rotation: -20, curve: 35};

it("loads a legacy face, shows image states and blocks a composition outside the image", () => {
    const {dom, form} = setup([{name: "", imageId: 11, areas: [area]}]);
    try {
        expect(form.querySelector("[data-face-title]")?.textContent).toBe("Face 1");
        expect(form.querySelector<HTMLInputElement>("[name='faceName']")?.value).toBe("Face 1");
        const figure = form.querySelector("figure")!;
        const image = form.querySelector("img")!;
        const status = form.querySelector("[data-image-status]")!;
        expect(figure.hidden).toBe(true);
        expect(status.textContent).toBe("Carregando");
        image.dispatchEvent(new dom.window.Event("load"));
        expect(figure.hidden).toBe(false);
        expect(form.querySelector<HTMLSpanElement>("[data-areas-overlay] span")?.style.top).toBe("20%");
        const left = form.querySelector<HTMLInputElement>("[name='left']")!;
        left.value = "90";
        left.dispatchEvent(new dom.window.Event("input", {bubbles: true}));
        expect(form.querySelector("[data-areas-overlay] span")).toBeNull();
        expect(form.dispatchEvent(new dom.window.Event("submit", {cancelable: true}))).toBe(false);
        expect(form.querySelector<HTMLInputElement>("[name='width']")?.validationMessage).toBe("Inválida");
        image.dispatchEvent(new dom.window.Event("error"));
        expect(figure.hidden).toBe(true);
        expect(status.textContent).toBe("Falhou");
    } finally {
        dom.window.close();
    }
});

it("submits both faces and their text controls and moves keyboard focus when a face is added", () => {
    const {dom, form} = setup([{name: "Frente", imageId: 11, areas: [area]}]);
    try {
        form.querySelector<HTMLButtonElement>("[data-add-face]")!.click();
        const back = form.querySelectorAll("[data-face]")[1];
        const name = back.querySelector<HTMLInputElement>("[name='faceName']")!;
        expect(dom.window.document.activeElement).toBe(name);
        name.value = "Verso";
        back.querySelector<HTMLSelectElement>("[name='imageId']")!.value = "22";
        back.querySelector<HTMLSelectElement>("[name='fieldId']")!.value = "31";
        back.querySelector<HTMLButtonElement>("[data-add-area]")!.click();
        expect(back.querySelectorAll("[data-area]")).toHaveLength(2);
        back.querySelectorAll<HTMLButtonElement>("[data-remove-area]")[1].click();
        form.dispatchEvent(new dom.window.Event("submit", {cancelable: true}));
        const payload = JSON.parse(form.querySelector<HTMLInputElement>("[name='composition']")!.value);
        expect(payload.faces[0]).toEqual({name: "Frente", imageId: 11, areas: [area]});
        expect(payload.faces[1]).toMatchObject({name: "Verso", imageId: 22, areas: [{fieldId: 31, curve: 0, font: "SANS"}]});
    } finally {
        dom.window.close();
    }
});

it("reopens a saved variant image, serializes the link and restores the fallback on removal", () => {
    const {dom, form} = setup([{name: "Frente", imageId: 11, areas: [area],
        variantImages: [{variantId: 101, imageId: 22}]}]);
    try {
        const image = form.querySelector("img")!;
        const variant = form.querySelector<HTMLSelectElement>("[name='previewVariantId']")!;
        const picker = form.querySelector<HTMLSelectElement>("[name='previewVariantImageId']")!;
        expect(variant.value).toBe("101");
        expect(picker.value).toBe("22");
        picker.dispatchEvent(new dom.window.Event("change"));
        expect(image.src).toContain("back.jpg");
        form.dispatchEvent(new dom.window.Event("submit", {cancelable: true}));
        const JSONInput = form.querySelector<HTMLInputElement>("[name='composition']")!;
        expect(JSON.parse(JSONInput.value).faces[0].variantImages).toEqual([{variantId: 101, imageId: 22}]);
        form.querySelector<HTMLButtonElement>("[data-remove-variant-image]")!.click();
        expect(image.src).toContain("front.jpg");
        expect(dom.window.document.activeElement).toBe(form.querySelector("[data-add-variant-image]"));
        form.dispatchEvent(new dom.window.Event("submit", {cancelable: true}));
        expect(JSON.parse(JSONInput.value).faces[0]).not.toHaveProperty("variantImages");
    } finally {
        dom.window.close();
    }
});

it("prevents submitting an oversized saved model based on catalog URLs and allows removing the link", () => {
    const html = editorHtml.replace('data-max-composition-bytes="65535"', 'data-max-composition-bytes="500"')
        .split("https://cdn.example.test/back.jpg").join("https://cdn.example.test/" + "é".repeat(130) + ".jpg");
    const {dom, form} = setup([{name: "Frente", imageId: 11, areas: [area],
        variantImages: [{variantId: 101, imageId: 22}]}], html);
    try {
        const submit = () => form.dispatchEvent(new dom.window.Event("submit", {cancelable: true}));
        expect(submit()).toBe(false);
        expect(form.querySelector("[data-composition-status]")?.textContent).toBe("Composição excede o tamanho máximo");
        form.querySelector<HTMLButtonElement>("[data-remove-variant-image]")!.click();
        expect(submit()).toBe(true);
        expect(form.querySelector("[data-composition-status]")?.textContent).toBe("");
    } finally {
        dom.window.close();
    }
});

it.each([0, 1])("counts the reopened non-breaking space with %i byte(s) missing from the save limit", missingBytes => {
    const faces = [
        {name: "Frente", imageId: 11, imageUrl: "https://cdn.example.test/front.jpg", areas: [area]},
        {name: "Frente\u00a0", imageId: 22, imageUrl: "https://cdn.example.test/back.jpg", areas: [area]},
    ];
    const canonicalBytes = Buffer.byteLength(JSON.stringify({faces}));
    const html = editorHtml.replace('data-max-composition-bytes="65535"',
        `data-max-composition-bytes="${canonicalBytes - missingBytes}"`);
    const {dom, form} = setup(faces, html);
    try {
        const names = form.querySelectorAll<HTMLInputElement>("[name='faceName']");
        expect(names[1].value).toBe(faces[1].name);
        names[0].value = " \u2003Frente ";

        expect(form.dispatchEvent(new dom.window.Event("submit", {cancelable: true}))).toBe(missingBytes === 0);
        if (missingBytes === 0) {
            const payload = JSON.parse(form.querySelector<HTMLInputElement>("[name='composition']")!.value);
            expect(payload.faces.map((face: {name: string}) => face.name)).toEqual([names[0].value, faces[1].name]);
        } else {
            expect(form.querySelector("[data-composition-status]")?.textContent).toBe("Composição excede o tamanho máximo");
        }
    } finally {
        dom.window.close();
    }
});

it("reopens photo permissions and sends them only for an image upload area", () => {
    const html = editorHtml.replace('<option value="31">Nome</option>',
        '<option value="31">Nome</option><option value="32" data-preview-photo>Arte</option><option value="33" data-preview-photo="option">Capa</option>')
        .replace('<select name="font">', '<div data-preview-text-settings><select name="font">')
        .replace('<button type="button" data-remove-area>', `</div>
            <fieldset data-preview-photo-settings hidden disabled>
                <input name="photoPosition" type="checkbox"><input name="photoScale" type="checkbox">
                <input name="photoCrop" type="checkbox"><input name="photoRotate" type="checkbox">
            </fieldset><button type="button" data-remove-area>`);
    const photo = {position: true, scale: false, crop: true, rotate: false};
    const {dom, form} = setup([{name: "Frente", imageId: 11, areas: [{...area, fieldId: 32, photo}]}], html);
    try {
        const text = form.querySelector<HTMLElement>('[data-preview-text-settings]')!;
        const permissions = form.querySelector<HTMLFieldSetElement>('[data-preview-photo-settings]')!;
        const field = form.querySelector<HTMLSelectElement>('[name="fieldId"]')!;
        const composition = form.querySelector<HTMLInputElement>('[name="composition"]')!;
        const submit = () => {
            expect(form.dispatchEvent(new dom.window.Event("submit", {cancelable: true}))).toBe(true);
            return JSON.parse(composition.value).faces[0].areas[0];
        };

        expect(permissions.hidden).toBe(false);
        expect(text.hidden).toBe(true);
        expect(submit()).toMatchObject({fieldId: 32, photo});
        field.value = "33";
        field.dispatchEvent(new dom.window.Event("change"));
        expect(submit()).toMatchObject({fieldId: 33, photo: {...photo, optionImage: true}});
        field.value = "31";
        field.dispatchEvent(new dom.window.Event("change"));
        expect(permissions.disabled).toBe(true);
        expect(text.hidden).toBe(false);
        expect(submit()).toEqual(area);
    } finally {
        dom.window.close();
    }
});
