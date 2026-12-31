import {readFileSync} from "node:fs";
import {JSDOM} from "jsdom";
import {expect, it} from "vitest";

const script = readFileSync(new URL("../../../resources/static/assets/merchant-home-nav.js", import.meta.url), "utf8");
const markup = `<aside class="merchant-sidebar">
    <details class="apps-switcher"><summary>Aplicativos</summary><a href="/apps">Abrir</a></details>
    <button data-merchant-home-toggle hidden aria-controls="merchant-home-menu" aria-expanded="false">Menu</button>
    <div id="merchant-home-menu"><nav><a href="/admin/products">Produtos</a><a href="/admin" aria-current="page">Visão geral</a></nav></div>
</aside>`;

function setup(matches: boolean) {
    const dom = new JSDOM(markup, {runScripts: "outside-only"});
    const query = new dom.window.EventTarget() as EventTarget & {matches: boolean};
    query.matches = matches;
    dom.window.matchMedia = () => query as MediaQueryList;
    dom.window.eval(script);
    const doc = dom.window.document;
    return {dom, doc, query, button: doc.querySelector("button")!, panel: doc.getElementById("merchant-home-menu")!};
}

it("keeps the app selector available on a narrow screen and returns focus after Escape", () => {
    const {dom, doc, panel, button} = setup(true);
    try {
        expect(button.hidden).toBe(false);
        expect(panel.hidden).toBe(true);
        const selector = doc.querySelector("details")!;
        expect(panel.contains(selector)).toBe(false);
        button.click();
        expect(button.getAttribute("aria-expanded")).toBe("true");
        const link = panel.querySelector("a")!;
        link.focus();
        link.dispatchEvent(new dom.window.KeyboardEvent("keydown", {key: "Escape", bubbles: true}));
        expect(panel.hidden).toBe(true);
        expect(button.getAttribute("aria-expanded")).toBe("false");
        expect(doc.activeElement).toBe(button);
    } finally {
        dom.window.close();
    }
});

it("closes the app disclosure on Escape and preserves a reachable navigation across viewport sizes", () => {
    const {dom, doc, panel, button, query} = setup(false);
    try {
        expect(button.hidden).toBe(true);
        expect(panel.hidden).toBe(false);
        const selector = doc.querySelector("details")!;
        const summary = selector.querySelector("summary")!;
        const appLink = selector.querySelector("a")!;
        selector.open = true;
        appLink.focus();
        appLink.dispatchEvent(new dom.window.KeyboardEvent("keydown", {key: "Escape", bubbles: true}));
        expect(selector.open).toBe(false);
        expect(doc.activeElement).toBe(summary);

        panel.querySelector("a")!.focus();
        query.matches = true;
        query.dispatchEvent(new dom.window.Event("change"));
        expect(panel.hidden).toBe(true);
        expect(doc.activeElement).toBe(button);

        query.matches = false;
        query.dispatchEvent(new dom.window.Event("change"));
        expect(panel.hidden).toBe(false);
        expect(button.hidden).toBe(true);
        expect(doc.activeElement).toBe(panel.querySelector("[aria-current='page']"));
    } finally {
        dom.window.close();
    }
});

it("gives the skip link a target on pages whose main has no id", () => {
    const dom = new JSDOM(`<a class="merchant-home-skip" href="#merchant-home-main">Pular</a><main class="shell"><h1>Produtos</h1></main>`,
        {runScripts: "outside-only"});
    try {
        dom.window.eval(script);
        const main = dom.window.document.querySelector("main")!;
        expect(main.id).toBe("merchant-home-main");
        expect(main.getAttribute("tabindex")).toBe("-1");
    } finally { dom.window.close(); }
});
