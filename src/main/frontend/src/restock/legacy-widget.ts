import {enabled, labelsFor, signup} from './client';

type Classic = Window & {LS?: {store?: {id?:number}; store_id?:number; storeId?:number}};
type Variant = Record<string,unknown> & {id:number; available?:boolean; stock?:number};
async function mount(via: 'app' | 'nc') {
    const ls = (window as Classic).LS;
    const store = Number(ls?.store?.id ?? ls?.store_id ?? ls?.storeId);
    const input = document.querySelector<HTMLInputElement>('#product_form input[name="add_to_cart"], [data-store^="product-detail"] input[name="add_to_cart"], form.js-product-form input[name="add_to_cart"], form[data-store="product-form"] input[name="add_to_cart"]');
    const product = Number(input?.value);
    const form = input?.form;
    if (!store || !product || !form || !await enabled(store,via) || document.getElementById('avise-me-legado')) return;
    const labels = labelsFor(document.documentElement.lang);
    const panel = document.createElement('form');
    panel.id = 'avise-me-legado';
    form.after(panel);
    let current: number | null = null;
    function sync() {
        let variants: Variant[];
        try { variants = JSON.parse(input?.closest('[data-variants]')?.getAttribute('data-variants') ?? '[]'); }
        catch { return; }
        const fields = Array.from(form!.querySelectorAll<HTMLSelectElement>('select[name^="variation["]'));
        const v = variants.length === 1 ? variants[0] : fields.length ? variants.find(row => fields.every(field =>
            String(row['option' + field.name.match(/\d+/)?.[0]]) === field.value)) : undefined;
        const variant = v && (v.available === false || (typeof v.stock === 'number' && v.stock <= 0)) ? Number(v.id) : null;
        if (document.getElementById('avise-me-sdk')) {
            current = null;
            panel.replaceChildren();
            return;
        }
        if (current === variant) return;
        current = variant;
        panel.replaceChildren();
        panel.onsubmit = null;
        if (!variant) return;
        const label = document.createElement('label');
        label.textContent = labels.consent + ' E-mail ';
        const email = document.createElement('input');
        email.type = 'email';
        email.required = true;
        email.autocomplete = 'email';
        label.append(email);
        const button = document.createElement('button');
        button.textContent = labels.submit;
        const message = document.createElement('p');
        message.setAttribute('role','status');
        panel.append(label,button,message);
        panel.onsubmit = async event => {
            event.preventDefault();
            if (button.disabled) return;
            button.disabled = true;
            try {
                const result = await signup({store,product,variant},email.value);
                if (!panel.contains(button)) return;
                message.textContent = labels.success + ' ' + result.label;
                panel.replaceChildren(message);
                if (result.cancellation) {
                    const cancel = document.createElement('a');
                    cancel.href = result.cancellation;
                    cancel.textContent = labels.cancel;
                    panel.append(cancel);
                }
                if (!result.activation) return;
                const question = document.createElement('p');
                question.textContent = labels.question + ' ';
                const activate = document.createElement('a');
                activate.href = result.activation;
                activate.target = '_blank';
                activate.rel = 'noopener noreferrer';
                activate.textContent = labels.push;
                const skip = document.createElement('button');
                skip.type = 'button';
                skip.textContent = labels.skip;
                skip.onclick = () => question.remove();
                question.append(activate,' ',skip);
                panel.append(question);
            } catch { button.disabled=false; message.textContent=labels.error; }
        };
    }
    const observer = new MutationObserver(records => {
        if (!panel.isConnected) { observer.disconnect(); return; }
        if (records.some(r => Array.from(r.addedNodes).some(n => n instanceof Element &&
                (n.id === 'avise-me-sdk' || n.querySelector('#avise-me-sdk'))))) sync();
    });
    observer.observe(document.body,{childList:true,subtree:true});
    form.addEventListener('change',sync);
    sync();
}
export function start(via: 'app' | 'nc') {
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded',() => void mount(via));
    else void mount(via);
}
