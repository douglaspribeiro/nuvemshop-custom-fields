import { readFileSync } from 'node:fs';
import { JSDOM } from 'jsdom';
import { afterEach, expect, it } from 'vitest';

const script = readFileSync(new URL('../../../resources/static/assets/conversion-preview.js', import.meta.url), 'utf8');
const template = readFileSync(new URL('../../../resources/templates/conversion/editor.html', import.meta.url), 'utf8');
let dom: JSDOM;

function openPreview() {
    dom = new JSDOM(template, { runScripts: 'outside-only' });
    const doc = dom.window.document;
    const form = doc.querySelector<HTMLFormElement>('#conversion-form')!;
    const title = doc.querySelector<HTMLElement>('[data-preview-title]')!;
    const message = doc.querySelector<HTMLElement>('[data-preview-message]')!;
    title.dataset.placeholder = 'Título';
    message.dataset.placeholder = 'Mensagem de exemplo';
    dom.window.eval(script);
    return { doc, form, title, message, preview: doc.querySelector<HTMLElement>('#conversion-preview')! };
}

afterEach(() => dom.window.close());

it('renders live draft copy as text and applies only color values to the preview', () => {
    const { form, preview, title, message } = openPreview();
    const titleField = form.elements.namedItem('title') as HTMLInputElement;
    const messageField = form.elements.namedItem('message') as HTMLTextAreaElement;
    const background = form.elements.namedItem('background') as HTMLInputElement;

    expect(title.textContent).toBe('Título');
    expect(message.textContent).toBe('Mensagem de exemplo');
    titleField.value = '<b>Novidade</b>';
    messageField.value = 'Uma oferta\npara sua loja';
    background.value = '#123456';
    titleField.dispatchEvent(new dom.window.Event('input', { bubbles: true }));

    expect(title.textContent).toBe('<b>Novidade</b>');
    expect(title.querySelector('b')).toBeNull();
    expect(message.textContent).toBe('Uma oferta\npara sua loja');
    expect(preview.style.getPropertyValue('--preview-bg')).toBe('#123456');
});

it('toggles mobile and desktop width with an announced selection', () => {
    const { doc, preview } = openPreview();
    const mobile = doc.querySelector<HTMLButtonElement>('[data-preview-size="small"]')!;
    const desktop = doc.querySelector<HTMLButtonElement>('[data-preview-size="wide"]')!;

    mobile.click();
    expect(preview.dataset.size).toBe('small');
    expect(mobile.getAttribute('aria-pressed')).toBe('true');
    expect(desktop.getAttribute('aria-pressed')).toBe('false');

    desktop.click();
    expect(preview.dataset.size).toBe('wide');
    expect(mobile.getAttribute('aria-pressed')).toBe('false');
});
