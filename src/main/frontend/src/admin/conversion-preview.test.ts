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

it('previews the selected complement with localized price and stock status', () => {
    const { doc, form, preview } = openPreview();
    doc.documentElement.lang = 'pt-BR';
    preview.dataset.currency = 'BRL';
    const select = form.elements.namedItem('complementId') as HTMLSelectElement;
    const offer = doc.querySelector<HTMLElement>('[data-preview-offer]')!;
    const price = offer.querySelector<HTMLElement>('[data-preview-price]')!;
    price.dataset.unavailable = 'Sem estoque';

    const option = doc.createElement('option');
    option.value = '900002';
    option.textContent = 'Caderno de teste';
    option.dataset.image = '/images/caderno-floral.webp';
    option.dataset.price = '29.90';
    option.dataset.stock = 'true';
    select.append(option);
    select.value = option.value;
    select.dispatchEvent(new dom.window.Event('input', { bubbles: true }));

    expect(offer.hidden).toBe(false);
    expect(offer.textContent).toContain('Caderno de teste');
    expect(price.textContent?.replace(/\s/g, '')).toBe('R$29,90');
    expect(offer.querySelector('img')?.getAttribute('src')).toBe('/images/caderno-floral.webp');

    option.dataset.stock = 'false';
    select.dispatchEvent(new dom.window.Event('input', { bubbles: true }));
    expect(price.textContent).toBe('Sem estoque');
    select.value = '';
    select.dispatchEvent(new dom.window.Event('input', { bubbles: true }));
    expect(offer.hidden).toBe(true);
});

it('previews the contextual banner with its link label, end and declared shipping condition', () => {
    const { form, preview } = openPreview();
    const field = (name: string) => form.elements.namedItem(name) as HTMLInputElement;
    field('bannerEnabled').checked = true;
    field('bannerCountdown').checked = true;
    field('bannerEnds').value = '2030-01-01T10:00';
    field('bannerUrl').value = 'https://shop.example/regras';
    field('bannerLabel').value = 'Ver regras';
    field('shippingCondition').value = 'Compras acima de R$ 100';
    form.dispatchEvent(new dom.window.Event('input', { bubbles: true }));

    const banner = preview.querySelector<HTMLElement>('[data-preview-banner]')!;
    expect(banner.hidden).toBe(false);
    expect(banner.textContent).toContain('Ver regras');
    expect(banner.textContent).toContain('2030-01-01 10:00');
    expect(banner.textContent).toContain('Compras acima de R$ 100');
    expect(banner.querySelector('a')).toBeNull();

    field('bannerEnabled').checked = false;
    form.dispatchEvent(new dom.window.Event('input', { bubbles: true }));
    expect(banner.hidden).toBe(true);
    expect(field('bannerEnds').disabled).toBe(true);
});

it('warns and adjusts the preview text color when contrast is too low', () => {
    const { doc, form, preview } = openPreview();
    const background = form.elements.namedItem('background') as HTMLInputElement;
    const foreground = form.elements.namedItem('foreground') as HTMLInputElement;
    const warning = doc.querySelector<HTMLElement>('#conversion-contrast-warning')!;

    background.value = '#ffffff';
    foreground.value = '#eeeeee';
    form.dispatchEvent(new dom.window.Event('input', { bubbles: true }));
    expect(warning.hidden).toBe(false);
    expect(preview.style.getPropertyValue('--preview-fg')).toBe('#000000');

    foreground.value = '#111111';
    form.dispatchEvent(new dom.window.Event('input', { bubbles: true }));
    expect(warning.hidden).toBe(true);
    expect(preview.style.getPropertyValue('--preview-fg')).toBe('#111111');
});
