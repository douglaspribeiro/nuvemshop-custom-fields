import { readFileSync } from 'node:fs';
import { JSDOM } from 'jsdom';
import { expect, it, vi } from 'vitest';

const script = readFileSync(new URL('../../../resources/static/assets/complements-admin.js', import.meta.url), 'utf8');
const template = readFileSync(new URL('../../../resources/templates/admin/complements.html', import.meta.url), 'utf8');

it('reflects the selected extra as a separate order line using the catalog price', async () => {
    const dom = new JSDOM(template, { runScripts: 'outside-only' });
    try {
        const document = dom.window.document;
        document.documentElement.lang = 'pt-BR';
        const form = document.querySelector<HTMLFormElement>('.complement-settings')!;
        for (const name of ['backgroundColor', 'textColor', 'accentColor']) {
            const field = document.createElement('input');
            field.name = name;
            form.append(field);
        }
        dom.window.fetch = vi.fn().mockResolvedValue({ ok: true, json: async () => ({ price: '12.50', currency: 'BRL' }) });
        dom.window.eval(script);
        const details = form.querySelector('details')!;
        details.open = true;
        await vi.waitFor(() => expect(form.querySelector('[data-order-calculation]')!.textContent).toContain('12,50'));
        form.querySelector<HTMLButtonElement>('[data-preview-step="1"]')!.click();
        expect(form.querySelector('[data-order-calculation]')!.textContent).toMatch(/2 × .*12,50 = .*25,00/);
        form.querySelector<HTMLInputElement>('.complement-preview input[type="checkbox"]')!.click();
        expect(form.querySelector<HTMLElement>('[data-order-line]')!.hidden).toBe(true);
        expect(form.querySelector<HTMLElement>('[data-order-empty]')!.hidden).toBe(false);
    } finally {
        dom.window.close();
    }
});
