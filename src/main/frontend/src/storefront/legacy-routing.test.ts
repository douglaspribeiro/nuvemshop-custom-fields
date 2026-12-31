import { readFileSync } from "node:fs";
import { JSDOM } from "jsdom";
import { afterEach, expect, it, vi } from "vitest";
import { MOBILE_IMAGE_OPTIONS_CSS } from "./image-options-layout";

const source = readFileSync(new URL("../../../resources/static/assets/nuvemshop-personalizer.js", import.meta.url), "utf8");
let dom: JSDOM;
afterEach(() => dom?.window.close());

it.each([
    ["legado-js", "legadov2", 0],
    ["legadov2", "legado-js", 1],
] as const)("reports one execution and initializes one form when %s loads first", async (first, second, firstIndex) => {
    dom = new JSDOM(`<html><head>
        <script src="https://apps-scripts.tiendanube.com/campos-personalizados7/legado-js/9.js?store=8389134"></script>
        <script src="https://apps-scripts.tiendanube.com/campos-personalizados7/legadov2/2.js?store=8389134"></script>
        </head><body><form id="product_form" data-product-id="456"><button type="submit">Comprar</button></form></body></html>`,
        {url: "https://store.test/produtos/agenda/", runScripts: "outside-only"});
    let finish!: (value: unknown) => void;
    const pending = new Promise(resolve => {finish = resolve;});
    const fetch = vi.fn((url: string) => url.includes("/personalization?") ? pending
        : Promise.resolve({ok: true, json: async () => ({})}));
    Object.assign(dom.window, {fetch, LS: {theme: {code: "idea"}}});
    Object.defineProperty(dom.window.document, "readyState", {value: "complete", configurable: true});
    const firstVersion = first + ".js?v=20261201000000";
    const secondVersion = second + ".js?v=20261201000000";
    let current = dom.window.document.scripts[firstIndex];
    Object.defineProperty(dom.window.document, "currentScript", {get: () => current});
    dom.window.eval(source.replace("__NCF_SCRIPT_VERSION__", firstVersion));
    current = dom.window.document.scripts[1 - firstIndex];
    const secondSource = source.replace("__NCF_SCRIPT_VERSION__", secondVersion);
    dom.window.eval(secondSource);
    const executionVersions = () => fetch.mock.calls.map(([url]) => new URL(url).searchParams)
        .filter(params => params.get("event") === "script_execution")
        .map(params => params.get("scriptVersion"));
    expect(executionVersions()).toEqual([firstVersion]);
    expect(fetch.mock.calls.filter(([url]) => url.includes("/personalization?"))).toHaveLength(1);
    finish({ok: true, json: async () => ({enabled: true, fields: [
        {label: "Nome", propertyName: "Nome", fieldType: "TEXT", required: true},
    ], style: {}})});
    await vi.waitFor(() => expect(dom.window.document.querySelectorAll(".ncf-personalization")).toHaveLength(1));
    const input = dom.window.document.querySelector<HTMLInputElement>("[name='properties[Nome]']")!;
    input.value = "Maria";
    dom.window.eval(secondSource);
    expect(executionVersions()).toEqual([firstVersion]);
    expect(dom.window.document.querySelectorAll(".ncf-personalization")).toHaveLength(1);
    expect(new dom.window.FormData(dom.window.document.querySelector("form")!).getAll("properties[Nome]"))
        .toEqual(["Maria"]);
});

async function boot(theme?: string, lightspeed = true, lsTheme?: string) {
	dom = new JSDOM(`<html><head>
		<script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script>
		${lightspeed ? '<script src="https://lightspeed-cdn.mitiendanube.com/v1/theme.js"></script>' : ""}
		</head><body><form id="product_form" data-product-id="456"><button type="submit">Comprar</button></form></body></html>`,
		{ url: "https://store.test/productos/example", runScripts: "outside-only" });
	const fetch = vi.fn().mockResolvedValue({ ok: true, json: async () => ({ enabled: false }) });
	Object.assign(dom.window, { fetch,
		nubeSDK: theme === undefined ? undefined : { getState: () => ({ store: { theme } }) },
		LS: lsTheme ? { theme: { code: lsTheme } } : undefined,
	});
	Object.defineProperty(dom.window.document, "readyState", { value: "complete", configurable: true });
	dom.window.eval(source);
	await Promise.resolve(); await Promise.resolve();
	return fetch;
}

it("routes only an explicitly identified Patagonia to the new adapter", async () => {
	const fetch = await boot("patagonia");
	expect(dom.window.document.getElementById("ncf-patagonia-script")?.getAttribute("src"))
		.toBe("https://campos-personalizados.wzhub.pro/assets/nuvemshop-patagonia.js");
	expect(fetch.mock.calls.some(([url]) => String(url).includes("/personalization?"))).toBe(false);
});

it("preserves the legacy product flow for another theme even on Lightspeed", async () => {
	const fetch = await boot("nuvem");
	expect(dom.window.document.getElementById("ncf-patagonia-script")).toBeNull();
	expect(fetch.mock.calls.some(([url]) => String(url).includes("/personalization?productId=456"))).toBe(true);
});

it("preserves stores without the SDK or Lightspeed", async () => {
	const fetch = await boot(undefined, false);
	expect(dom.window.document.getElementById("ncf-patagonia-script")).toBeNull();
	expect(fetch.mock.calls.some(([url]) => String(url).includes("/personalization?productId=456"))).toBe(true);
});

it("does not assume Patagonia from the CDN while the theme is still unknown", async () => {
	const fetch = await boot();
	expect(dom.window.document.getElementById("ncf-patagonia-script")).toBeNull();
	expect(fetch.mock.calls.some(([url]) => String(url).includes("/personalization?"))).toBe(false);
});

it("recognizes an explicit LS theme before the SDK is ready", async () => {
	await boot(undefined, true, "patagonia");
	expect(dom.window.document.getElementById("ncf-patagonia-script")).not.toBeNull();
});

it.each([
    {showImageZoom:undefined,mobileImageColumns:undefined},
    {showImageZoom:true,mobileImageColumns:2},
    {showImageZoom:false,mobileImageColumns:3},
])("renders traditional image selection with %o", async ({showImageZoom,mobileImageColumns}) => {
    dom=new JSDOM(`<html lang="pt-BR"><head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" data-product-id="456"><button type="submit">Comprar</button></form></body></html>`,
        {url:"https://store.test/productos/example",runScripts:"outside-only"});
    Object.assign(dom.window,{fetch:vi.fn().mockResolvedValue({ok:true,json:async()=>({enabled:true,fields:[
        {id:41,label:"Capa",propertyName:"Capa",fieldType:"IMAGE_SELECT",required:true,options:["Floral"],showImageZoom,mobileImageColumns,
            imageOptions:[{label:"Floral",thumbnailUrl:"/public/thumb",imageUrl:"/public/large",productionRef:"signed-image"}]}],style:{}})})});
    Object.defineProperty(dom.window.document,"readyState",{value:"complete",configurable:true});dom.window.eval(source);
    await vi.waitFor(()=>expect(dom.window.document.querySelector("button[data-value='Floral']")).not.toBeNull());
    const option=dom.window.document.querySelector<HTMLButtonElement>("button[data-value='Floral']")!;option.click();
    const select=dom.window.document.querySelector<HTMLSelectElement>("select[name='properties[Capa]']")!;
    expect(select.value).toBe("Floral");expect(option.getAttribute("aria-pressed")).toBe("true");
    const form = dom.window.document.querySelector("form")!;
    expect(new dom.window.FormData(form).get("properties[_ncf_image_41]")).toBe("signed-image");
    select.value = "";
    select.dispatchEvent(new dom.window.Event("change"));
    expect(new dom.window.FormData(form).has("properties[_ncf_image_41]")).toBe(false);
    expect(dom.window.document.querySelector<HTMLElement>(".ncf-image-options")?.dataset.mobileColumns)
        .toBe(mobileImageColumns ? String(mobileImageColumns) : undefined);
    if (mobileImageColumns) expect(dom.window.document.getElementById("ncf-mobile-image-styles")?.textContent).toBe(MOBILE_IMAGE_OPTIONS_CSS);
    expect(dom.window.document.querySelector(".ncf-field a")?.getAttribute("href"))
        .toBe(showImageZoom === false ? undefined : "https://campos-personalizados.wzhub.pro/public/large");
});

async function bootSelect(placeholder: string | null, lang = "es-AR", required = false) {
    dom = new JSDOM(`<html lang="${lang}"><head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" data-product-id="456"><button class="js-addtocart" type="submit"><span>Comprar</span></button></form></body></html>`,
        { url: "https://store.test/productos/example", runScripts: "outside-only" });
    Object.assign(dom.window, { fetch: vi.fn().mockResolvedValue({ ok: true, json: async () => ({ enabled: true,
        fields: [{ label: "Moagem", fieldType: "SELECT", required, placeholder, options: ["Grano", "Molido"] }], style: {} }) }) });
    Object.defineProperty(dom.window.document, "readyState", { value: "complete", configurable: true });
    dom.window.eval(source);
    await vi.waitFor(() => expect(dom.window.document.querySelector(".ncf-field select")).not.toBeNull());
    return dom.window.document.querySelector<HTMLSelectElement>(".ncf-field select")!;
}

it("renders the configured prompt as an empty value and uses translated defaults", async () => {
    const select = await bootSelect("Elegí la molienda");
    expect(select.options[0].textContent).toBe("Elegí la molienda");
    expect(select.value).toBe("");
    dom.window.close();
    expect((await bootSelect("   ")).options[0].textContent).toBe("Seleccioná una opción");
    dom.window.close();
    expect((await bootSelect(null, "pt-BR")).options[0].textContent).toBe("Selecione uma opção");
});

async function nativeSubmitBlocked(form: HTMLFormElement) {
    const submitted = vi.fn((event: Event) => event.preventDefault());
    form.addEventListener("submit", submitted);
    form.querySelector<HTMLButtonElement>("button[type=submit]")!.click();
    await new Promise(resolve => setTimeout(resolve, 0));
    form.removeEventListener("submit", submitted);
    return submitted.mock.calls.length === 0;
}

it("blocks AJAX purchase clicks and form submissions until a list item is selected", async () => {
    const select = await bootSelect("Elegí la molienda", "es-AR", true);
    const button = dom.window.document.querySelector<HTMLButtonElement>(".js-addtocart")!;
    const nativeAdd = vi.fn();
    button.addEventListener("click", event => { event.preventDefault(); nativeAdd(); });
    const click = () => button.querySelector("span")!.dispatchEvent(new dom.window.MouseEvent("click", { bubbles: true, cancelable: true }));
    expect(select.required).toBe(true);
    expect(click()).toBe(false);
    expect(nativeAdd).not.toHaveBeenCalled();
    const submit = new dom.window.Event("submit", { bubbles: true, cancelable: true });
    button.form!.dispatchEvent(submit);
    expect(submit.defaultPrevented).toBe(true);
    select.value = "Molido";
    expect(select.checkValidity()).toBe(true);
    click();
    await vi.waitFor(() => expect(nativeAdd).toHaveBeenCalledTimes(1));
    expect(select.value).toBe("Molido");
});

it.each([true, false])('sends only checked checkbox properties and enforces required=%s', async (required) => {
    dom = new JSDOM(`<html lang="pt-BR"><head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" data-product-id="456"><button type="submit">Comprar</button></form></body></html>`,
        {url:'https://store.test/productos/example',runScripts:'outside-only'});
    Object.assign(dom.window,{fetch:vi.fn().mockResolvedValue({ok:true,json:async()=>({enabled:true,
        fields:[{label:'Embrulhar',fieldType:'CHECKBOX',required}],style:{}})})});
    Object.defineProperty(dom.window.document,'readyState',{value:'complete',configurable:true});dom.window.eval(source);
    await vi.waitFor(()=>expect(dom.window.document.querySelector('.ncf-field input')).not.toBeNull());
    const form = dom.window.document.querySelector('form')!;
    const checkbox = form.querySelector<HTMLInputElement>('.ncf-field input')!;
    const properties = () => new dom.window.FormData(form).get('properties[Embrulhar]');
    expect(checkbox.type).toBe('checkbox');expect(checkbox.checked).toBe(false);
    expect(properties()).toBeNull();expect(await nativeSubmitBlocked(form)).toBe(required);
    checkbox.click();expect(properties()).toBe('Sim');expect(await nativeSubmitBlocked(form)).toBe(false);
    checkbox.click();expect(properties()).toBeNull();expect(await nativeSubmitBlocked(form)).toBe(required);
});

it.each([true,false])('serializes all selected legacy options and requires at least one when required=%s',async(required)=>{
    dom=new JSDOM(`<html lang="pt-BR"><head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" data-product-id="456"><button type="submit">Comprar</button></form></body></html>`,
        {url:'https://store.test/productos/example',runScripts:'outside-only'});
    Object.assign(dom.window,{fetch:vi.fn().mockResolvedValue({ok:true,json:async()=>({enabled:true,
        fields:[{label:'Adicionais',fieldType:'CHECKBOX',required,options:['Laço','Cartão, impresso','Embalagem']}],style:{}})})});
    Object.defineProperty(dom.window.document,'readyState',{value:'complete',configurable:true});dom.window.eval(source);
    await vi.waitFor(()=>expect(dom.window.document.querySelectorAll('.ncf-field input[type=checkbox]')).toHaveLength(3));
    const form=dom.window.document.querySelector('form')!;
    const boxes=[...form.querySelectorAll<HTMLInputElement>('input[type=checkbox]')];
    const properties=()=>new dom.window.FormData(form).getAll('properties[Adicionais]');
    expect(properties()).toEqual([]);expect(await nativeSubmitBlocked(form)).toBe(required);
    boxes[0].click();boxes[1].click();
    expect(boxes.map(box=>box.checked)).toEqual([true,true,false]);
    expect(properties()).toEqual(['Laço, Cartão, impresso']);expect(await nativeSubmitBlocked(form)).toBe(false);
    boxes[0].click();expect(properties()).toEqual(['Cartão, impresso']);expect(await nativeSubmitBlocked(form)).toBe(false);
    boxes[1].click();expect(properties()).toEqual([]);expect(await nativeSubmitBlocked(form)).toBe(required);
});

it.each(["pt-BR","es-MX"])("shows paused contact notice once in legacy (%s) without blocking purchase", async (locale) => {
    dom=new JSDOM(`<html><head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head><body><form id="product_form" data-product-id="456"><button type="submit">Comprar</button></form></body></html>`,
        {url:"https://store.test/produtos/exemplo",runScripts:"outside-only"});
    Object.assign(dom.window,{LS:{theme:{code:"idea"}},fetch:vi.fn().mockResolvedValue({ok:true,json:async()=>({enabled:false,paused:true,fields:[],locale})})});
    Object.defineProperty(dom.window.document,"readyState",{value:"complete",configurable:true});
    dom.window.eval(source);dom.window.eval(source);
    await vi.waitFor(()=>expect(dom.window.document.querySelectorAll(".ncf-paused-notice")).toHaveLength(1));
    const form=dom.window.document.querySelector("form")!;
    expect(form.textContent).toContain(locale.startsWith("pt") ? "diretamente à loja" : "directamente a la tienda");
    expect(form.querySelector("input[name^='properties']")).toBeNull();
    expect(form.querySelector<HTMLButtonElement>("button")!.disabled).toBe(false);
    const sdkNotice=dom.window.document.createElement("div"); sdkNotice.id="ncf-sdk-fields";
    sdkNotice.textContent="SDK notice"; dom.window.document.body.append(sdkNotice);
    await vi.waitFor(()=>expect(dom.window.document.querySelector(".ncf-paused-notice")).toBeNull());
});

it("renders legacy named colors with native fallback and serializes the name",async()=>{
    dom=new JSDOM(`<html lang="pt-BR"><head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head><body><form id="product_form" data-product-id="456"><button type="submit">Comprar</button></form></body></html>`,{url:"https://store.test/productos/example",runScripts:"outside-only"});
    Object.assign(dom.window,{fetch:vi.fn().mockResolvedValue({ok:true,json:async()=>({enabled:true,fields:[{
        label:'Cor',propertyName:'Cor',fieldType:'COLOR_SELECT',required:true,options:['Azul marinho'],colorOptions:[{label:'Azul marinho',color:'#123ABC'}]}],style:{}})})});
    Object.defineProperty(dom.window.document,'readyState',{value:'complete',configurable:true});dom.window.eval(source);
    await vi.waitFor(()=>expect(dom.window.document.querySelector('.ncf-color-options button')).not.toBeNull());
    const select=dom.window.document.querySelector<HTMLSelectElement>('select')!;expect(select.required).toBe(true);expect(select.checkValidity()).toBe(false);
    dom.window.document.querySelector<HTMLButtonElement>('.ncf-color-options button')!.click();expect(select.value).toBe('Azul marinho');
    expect(new dom.window.FormData(dom.window.document.querySelector('form')!).get('properties[Cor]')).toBe('Azul marinho');
});

it('requires exactly seven legacy choices, limits additional choices and restores them after deselection',async()=>{
    dom=new JSDOM(`<html lang="pt-BR"><head><script src="https://app.test/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" data-product-id="456"><button type="submit">Comprar</button></form></body></html>`,
        {url:'https://store.test/productos/example',runScripts:'outside-only'});
    Object.assign(dom.window,{fetch:vi.fn().mockResolvedValue({ok:true,json:async()=>({enabled:true,
        fields:[{label:'Flores',fieldType:'CHECKBOX',required:false,minSelections:7,maxSelections:7,
            options:Array.from({length:40},(_,i)=>String(i+1))}],style:{}})})});
    Object.defineProperty(dom.window.document,'readyState',{value:'complete',configurable:true});dom.window.eval(source);
    const boxes=()=>[...dom.window.document.querySelectorAll<HTMLInputElement>('.ncf-field input[type=checkbox]')];
    await vi.waitFor(()=>expect(boxes()).toHaveLength(40));
    const form=dom.window.document.querySelector('form')!;
    for(let i=0;i<6;i++)boxes()[i].click();expect(await nativeSubmitBlocked(form)).toBe(true);
    boxes()[6].click();expect(boxes()[7].disabled).toBe(true);expect(await nativeSubmitBlocked(form)).toBe(false);
    expect(new dom.window.FormData(form).get('properties[Flores]')).toBe('1, 2, 3, 4, 5, 6, 7');
    boxes()[0].click();expect(boxes()[7].disabled).toBe(false);expect(await nativeSubmitBlocked(form)).toBe(true);
});

it('validates and submits legacy quantities with one human-readable property',async()=>{
    dom=new JSDOM(`<html lang="pt-BR"><head><script src="https://app.test/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" data-product-id="456"><button type="submit">Comprar</button></form></body></html>`,
        {url:'https://store.test/productos/example',runScripts:'outside-only'});
    Object.assign(dom.window,{fetch:vi.fn().mockResolvedValue({ok:true,json:async()=>({enabled:true,fields:[{
        label:'Flores',fieldType:'QUANTITY_SELECT',required:false,minSelections:7,maxSelections:7,options:['Rosa','Margarida']}],style:{}})})});
    Object.defineProperty(dom.window.document,'readyState',{value:'complete',configurable:true});dom.window.eval(source);
    const inputs=()=>[...dom.window.document.querySelectorAll<HTMLInputElement>('.ncf-field input[type=number]')];
    await vi.waitFor(()=>expect(inputs()).toHaveLength(2));
    const form=dom.window.document.querySelector('form')!;
    const set=(i:number,value:string)=>{inputs()[i].value=value;inputs()[i].dispatchEvent(new dom.window.Event('input',{bubbles:true}));};
    set(0,'3');set(1,'3');expect(await nativeSubmitBlocked(form)).toBe(true);set(1,'4');expect(await nativeSubmitBlocked(form)).toBe(false);
    expect(new dom.window.FormData(form).getAll('properties[Flores]')).toEqual(['Rosa × 3; Margarida × 4']);
    set(1,'5');expect(await nativeSubmitBlocked(form)).toBe(true);set(1,'-1');expect(await nativeSubmitBlocked(form)).toBe(true);set(1,'4.5');expect(await nativeSubmitBlocked(form)).toBe(true);
});

it.each([true, false])("uses the native cart for the parent and chosen legacy complements (success: %s)", async fullSuccess => {
    dom = new JSDOM(`<html><head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" action="/comprar/" method="post">
        <input name="add_to_cart" value="456"><input name="quantity" value="2">
        <select name="variation[0]"><option value="11">A</option></select>
        <button class="js-addtocart" type="submit">Comprar</button></form></body></html>`,
        {url:"https://store.test/produtos/agenda/",runScripts:"outside-only"});
    const items = [
        {productId: 621, variantId: 711, label: "Passante", subtitle: "Um detalhe especial", price: "12", stock: 5,
            singleVariant: true, imageUrl: "https://store.test/passante.jpg", appearance: {accentColor: "#b03450"}},
        {productId: 622, variantId: 713, label: "Marcador", price: "5", stock: 7, productUrl: "https://store.test/produtos/marcador/"},
        {productId: 623, variantId: 714, label: "Embalagem", price: "8", stock: 7, singleVariant: true},
    ];
    const fetch = vi.fn(async (url: string) => {
        if (url.endsWith("/complements")) return {ok: true, json: async () => ({locale:"pt-BR", currency:"BRL", items})};
        if (url.endsWith("/marcador/")) return {ok:true, text: async () => `<div data-variants='[{"id":712,"option0":"12"},{"id":713,"option0":"13"}]'>
            <form><input name="add_to_cart" value="622"><select name="variation[0]"><option value="12">A</option><option value="13">B</option></select></form></div>`};
        return {ok: true, json: async () => ({enabled: true, complements: true, fields: [{fieldType: "TEXT", label: "Nome", required: true}]})};
    });
    const add = vi.fn((_form: HTMLFormElement, _buy: string, _loading: string, _stock: string, _ajax: boolean,
        _success: () => void, _fail: () => void) => {});
    const win = dom.window;
    Object.assign(win, {fetch, jQueryNuvem: (form: HTMLFormElement) => form, LS: {theme:{code:"idea"}, addToCartEnhanced: add}});
    Object.defineProperty(win.document,"readyState",{value:"complete",configurable:true});
    win.eval(source);
    const panel = await vi.waitFor(() => {
        const fieldset = win.document.querySelector(".ncf-complements");
        expect(fieldset).not.toBeNull();
        return fieldset!;
    });
    const [first, second, third] = panel.querySelectorAll<HTMLInputElement>("input[type='checkbox']");
    const [units] = panel.querySelectorAll<HTMLInputElement>("input[type='number']");
    const card = first.closest<HTMLElement>(".ncf-complement")!;
    expect(card.firstElementChild?.tagName).toBe("IMG");
    expect(card.textContent).toContain("Um detalhe especial");
    expect(card.textContent).toContain("12,00 por unidade");
    expect(card.style.getPropertyValue("--ncf-complement-accent")).toBe("#b03450");
    expect(card.querySelector(".ncf-complement-details")?.hasAttribute("hidden")).toBe(true);
    first.click();
    units.value = "3";
    units.dispatchEvent(new win.Event("input"));
    expect(card.querySelector(".ncf-complement-total")?.textContent).toMatch(/Total do complemento: R\$\s36,00/);
    second.click();
    third.click();
    const buy = win.document.querySelector<HTMLButtonElement>(".js-addtocart")!;
    buy.click();
    expect(add).not.toHaveBeenCalled();
    win.document.querySelector<HTMLInputElement>("[name='properties[Nome]']")!.value = "Ana";
    buy.click();
    buy.click();
    await vi.waitFor(() => expect(add).toHaveBeenCalledTimes(1));

    const sent = (index: number) => Object.fromEntries(new win.FormData(add.mock.calls[index][0]));
    const group = sent(0)["properties[Grupo de complementos]"];
    expect(sent(0)).toEqual({"add_to_cart":"456",quantity:"2","variation[0]":"11","properties[Nome]":"Ana",
        "properties[Grupo de complementos]":group});
    add.mock.calls[0][5]();
    await vi.waitFor(() => expect(add).toHaveBeenCalledTimes(2));
    expect(sent(1)).toEqual({"add_to_cart":"621",quantity:"3","properties[Grupo de complementos]":group});
    if (fullSuccess) {
        add.mock.calls[1][5]();
        await vi.waitFor(() => expect(add).toHaveBeenCalledTimes(3));
        expect(sent(2)).toEqual({"add_to_cart":"622",quantity:"1","variation[0]":"13","properties[Grupo de complementos]":group});
        add.mock.calls[2][5]();
        await vi.waitFor(() => expect(add).toHaveBeenCalledTimes(4));
        expect(sent(3)).toEqual({"add_to_cart":"623",quantity:"1","properties[Grupo de complementos]":group});
        add.mock.calls[3][5]();
        await vi.waitFor(() => expect(panel.textContent).toContain("adicionados"));
    } else {
        add.mock.calls[1][6]();
        await vi.waitFor(() => expect(panel.textContent).toContain("Inclusão parcial"));
        buy.click();
        expect(add).toHaveBeenCalledTimes(2);
    }
});

it("cedes late-rendered complements to the SDK", async () => {
    dom = new JSDOM(`<html><head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" action="/comprar/"><input name="add_to_cart" value="456"><button>Comprar</button></form></body></html>`,
        {url:"https://store.test/produtos/agenda/",runScripts:"outside-only"});
    const win = dom.window;
    const fetch = vi.fn(async (url: string) => ({ok: true, json: async () => url.endsWith("/complements")
        ? {locale:"pt-BR",currency:"BRL",items:[{productId: 621, variantId: 711, label:"Passante", price:"12", singleVariant:true}]}
        : {enabled:false,complements:true}}));
    Object.assign(win,{fetch,LS:{theme:{code:"idea"},addToCartEnhanced:vi.fn()},jQueryNuvem:vi.fn()});
    Object.defineProperty(win.document,"readyState",{value:"complete",configurable:true});
    win.eval(source);
    await vi.waitFor(() => expect(win.document.querySelector(".ncf-complements")).not.toBeNull());
    const marker = win.document.createElement("div");
    marker.id = "ncf-sdk-fields";
    win.document.body.appendChild(marker);
    await vi.waitFor(() => expect(win.document.querySelector(".ncf-complements")).toBeNull());

});

it("disables native properties on plain variants and returns to empty required fields",async()=>{
    dom=new JSDOM(`<head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" data-product-id="456"><input name="variant_id" value="101"><button type="submit">Comprar</button></form></body>`,
        {url:"https://store.test/products/test",runScripts:"outside-only"});
    Object.assign(dom.window,{fetch:vi.fn().mockResolvedValue({ok:true,json:async()=>({enabled:true,variantRestricted:true,variantIds:[102],
        fields:[{label:"Nome",propertyName:"Nome",fieldType:"TEXT",required:true}],style:{}})})});
    Object.defineProperty(dom.window.document,"readyState",{value:"complete",configurable:true});dom.window.eval(source);
    const form=dom.window.document.querySelector("form")!;
    await vi.waitFor(()=>expect(form.querySelector(".ncf-personalization")).not.toBeNull());
    const variant=form.querySelector<HTMLInputElement>('[name="variant_id"]')!;
    const input=()=>form.querySelector<HTMLInputElement>('[name="properties[Nome]"]');
    const change=(id:string)=>{variant.value=id;variant.dispatchEvent(new dom.window.Event("change",{bubbles:true}));};
    expect(input()).toBeNull();expect(new dom.window.FormData(form).has("properties[Nome]")).toBe(false);
    change("102");expect(input()?.required).toBe(true);input()!.value="Ana";
    change("101");expect(input()).toBeNull();expect(new dom.window.FormData(form).has("properties[Nome]")).toBe(false);
    change("102");expect(input()?.value).toBe("");
    const event=new dom.window.Event("submit",{cancelable:true});form.dispatchEvent(event);expect(event.defaultPrevented).toBe(true);
});

it("replays first quick-buy click when initial variant has no personalization", async () => {
    dom = new JSDOM(`<html><head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><div class="js-product-container" data-product-id="456"><a href="/produtos/camiseta/">Camiseta</a>
        <form class="js-product-form" action="/comprar/"><input name="variant_id" value="101"><button type="button" class="js-addtocart">Comprar</button></form></div></body></html>`,
        { url: "https://store.test/colecao/", runScripts: "outside-only" });
    const win = dom.window;
    Object.assign(win, {
        fetch: vi.fn().mockResolvedValue({
            ok: true,
            json: async () => ({
                enabled: true,
                variantRestricted: true,
                variantIds: [102],
                fields: [{ label: "Nome", propertyName: "Nome", fieldType: "TEXT", required: true }],
                style: {},
            }),
        }),
    });
    Object.defineProperty(win.document, "readyState", { value: "complete", configurable: true });
    win.eval(source);
    const btn = win.document.querySelector<HTMLButtonElement>(".js-addtocart")!;
    let replayedClicks = 0;
    btn.addEventListener("click", () => { replayedClicks++; });
    btn.click();
    await vi.waitFor(() => expect(replayedClicks).toBe(1));
});

it("blocks legacy submit with visible alert when cart already has same variant with different properties", async () => {
    dom = new JSDOM(`<head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" data-product-id="456"><input name="variant_id" value="101"><button type="submit">Comprar</button></form></body>`,
        { url: "https://store.test/products/test", runScripts: "outside-only" });
    Object.assign(dom.window, {
        LS: { cart: { items: [{ product_id: 456, variant_id: 101, properties: [{ name: "Nome", value: "Maria" }] }] } },
        fetch: vi.fn().mockResolvedValue({
            ok: true,
            json: async () => ({
                enabled: true,
                locale: "pt-BR",
                variantRestricted: true,
                variantIds: [102],
                fields: [{ label: "Nome", propertyName: "Nome", fieldType: "TEXT", required: true }],
                style: {},
            }),
        }),
    });
    Object.defineProperty(dom.window.document, "readyState", { value: "complete", configurable: true });
    dom.window.eval(source);
    const form = dom.window.document.querySelector("form")!;
    await vi.waitFor(() => expect(form.querySelector(".ncf-personalization")).not.toBeNull());
    const ev = new dom.window.Event("submit", { cancelable: true });
    form.dispatchEvent(ev);
    expect(ev.defaultPrevented).toBe(true);
    await vi.waitFor(() => expect(form.querySelector(".ncf-cart-conflict")?.textContent).toContain("já está no carrinho com outros dados"));
});

it("renders distinct fields and clears answers between two configured combinations", async () => {
    dom = new JSDOM(`<head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" data-product-id="456"><input name="variant_id" value="101"><button type="submit">Comprar</button></form></body>`,
        { url: "https://store.test/products/test", runScripts: "outside-only" });
    const name = { label: "Nome", propertyName: "Nome", fieldType: "TEXT", required: true };
    Object.assign(dom.window, { fetch: vi.fn().mockResolvedValue({ ok: true, json: async () => ({
        enabled: true, variantRestricted: true, variantIds: [101, 102], fields: [], style: {},
        variantFields: { 101: [name], 102: [name, { ...name, label: "Número", propertyName: "Número" }] }
    }) }) });
    Object.defineProperty(dom.window.document, "readyState", { value: "complete", configurable: true });
    dom.window.eval(source);
    const form = dom.window.document.querySelector("form")!;
    const field = (key: string) => form.querySelector<HTMLInputElement>(`[name="properties[${key}]"]`);
    const change = (id: string) => {
        const input = form.querySelector<HTMLInputElement>('[name="variant_id"]')!;
        input.value = id;
        input.dispatchEvent(new dom.window.Event("change", { bubbles: true }));
    };
    await vi.waitFor(() => expect(field("Nome"), form.outerHTML).not.toBeNull());
    field("Nome")!.value = "Ana";
    expect(field("Número")).toBeNull();
    change("102");
    expect(field("Nome")?.value).toBe("");
    expect(field("Número")).not.toBeNull();
    change("103");
    expect(field("Nome")).toBeNull();
    change("101");
    expect(field("Nome")?.value).toBe("");
    expect(field("Número")).toBeNull();
});

it("excludes hidden conditional text from native legacy form data and validation", async () => {
    dom = new JSDOM(`<head><script src="https://campos-personalizados.wzhub.pro/assets/nuvemshop-personalizer.js?store=123"></script></head>
        <body><form id="product_form" data-product-id="456"><button type="submit">Comprar</button></form></body>`,
        {url: "https://store.test/products/test", runScripts: "outside-only"});
    Object.assign(dom.window, {fetch: vi.fn().mockResolvedValue({ok: true, json: async () => ({enabled: true, fields: [
        {id: 40, label: "Personalizar", fieldType: "SELECT", options: ["Sí", "No"]},
        {id: 41, label: "Nome", fieldType: "TEXT", required: true, visibilityCondition: {sourceId: 40, option: "Sí"}},
    ], style: {}})})});
    Object.defineProperty(dom.window.document, "readyState", {value: "complete", configurable: true});
    dom.window.eval(source);
    const form = dom.window.document.querySelector("form")!;
    await vi.waitFor(() => expect(form.querySelector(".ncf-personalization")).not.toBeNull());
    const select = form.querySelector<HTMLSelectElement>('[name="properties[Personalizar]"]')!;
    const input = form.querySelector<HTMLInputElement>('[name="properties[Nome]"]')!;
    function choose(value: string) {
        select.value = value;
        select.dispatchEvent(new dom.window.Event("change", {bubbles: true}));
    }
    expect(input.disabled).toBe(true);
    choose("Sí");
    expect(await nativeSubmitBlocked(form)).toBe(true);
    input.value = "Ana";
    expect(await nativeSubmitBlocked(form)).toBe(false);
    const visible = new dom.window.FormData(form);
    expect(visible.get("properties[Personalizar]")).toBe("Sí");
    expect(visible.get("properties[Nome]")).toBe("Ana");
    choose("No");
    expect(new dom.window.FormData(form).has("properties[Nome]")).toBe(false);
    expect(await nativeSubmitBlocked(form)).toBe(false);
    choose("Sí");
    expect(input.value).toBe("");
    expect(await nativeSubmitBlocked(form)).toBe(true);
});
