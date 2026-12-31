import {Button, Field, Link, Text} from '@tiendanube/nube-sdk-jsx';
import type {NubeSDK, NubeSDKState} from '@tiendanube/nube-sdk-types';
import {enabled, labelsFor, signup} from './client';

const SLOT = 'after_product_detail_add_to_cart';
export function App(nube: NubeSDK) {
    mountSdk(nube,'app');
}
export function mountSdk(nube: NubeSDK, via: 'app' | 'nc') {
    let generation = 0;
    let selection = '', email = '', status = '', link: string | null = null, busy = false;
    let cancel: string | null = null, label = '';
    let store = 0, product = 0, variant = 0;
    let labels = labelsFor(null);
    let allowed: Promise<boolean> = Promise.resolve(false);
    function render() {
        const current = generation;
        if (!selection) { nube.clearSlot(SLOT); return; }
        const form = [
            <Text>{labels.consent}</Text>,
            <Field name="restock-email" label={labels.email} value={email} onChange={({value}) => {email = String(value);}}/>,
            <Button disabled={busy} onClick={async () => {
                if (busy || current !== generation) return;
                if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.trim())) { status = labels.error; render(); return; }
                busy = true;
                render();
                try {
                    const result = await signup({store, product, variant}, email);
                    if (current !== generation) return;
                    link = result.activation;
                    cancel = result.cancellation;
                    label = result.label;
                    status = labels.success;
                } catch { if (current === generation) status = labels.error; }
                finally { if (current === generation) { busy = false; render(); } }
            }}>{labels.submit}</Button>
        ];
        nube.render(SLOT, {type:'col', id:'avise-me-sdk', children:[
            ...(status === labels.success ? [] : form),
            ...(status ? [<Text>{status + ' ' + label}</Text>] : []),
            ...(cancel ? [<Link href={cancel} target="_blank">{labels.cancel}</Link>] : []),
            ...(link ? [<Text>{labels.question}</Text>, <Link href={link} target="_blank">{labels.push}</Link>,
                <Button onClick={() => {link=null; render();}}>{labels.skip}</Button>] : [])
        ]});
    }
    function sync(state: NubeSDKState, fromEvent = false) {
        const page = state.location?.page;
        const item = page?.type === 'product' ? page.data.product : null;
        const nextStore = state.store?.id ?? 0;
        labels = labelsFor(state.store?.language);
        if (nextStore !== store) allowed = nextStore ? enabled(nextStore,via) : Promise.resolve(false);
        const payload = state.eventPayload as {variant_id?: number; variant?: {id?:number}; id?:number} | undefined;
        const variants = item?.variants ?? [];
        const queryId = Number(state.location?.queries?.variant);
        const initial = variants.find(row => row.id === queryId)?.id ?? [...variants].sort((a,b) => a.position - b.position)[0]?.id;
        const selected = fromEvent ? payload?.variant_id ?? payload?.variant?.id ?? payload?.id :
            product === item?.id && variant ? variant : initial;
        const v = variants.find(row => row.id === selected);
        const key = item && v?.stock_management && v.stock != null && v.stock <= 0 ? [nextStore,item.id,v.id].join('-') : '';
        store = nextStore;
        product = item?.id ?? 0;
        variant = selected ?? 0;
        if (key === selection) return;
        generation++;
        selection = key;
        email = status = label = '';
        cancel = null;
        busy = false;
        link = null;
        nube.clearSlot(SLOT);
        if (key) void allowed.then(ok => { if (ok && selection === key) render(); });
    }
    nube.on('page:loaded', state => sync(state));
    nube.on('location:updated', state => sync(state));
    nube.on('product:variant_selected', state => sync(state,true));
    sync(nube.getState());
}
