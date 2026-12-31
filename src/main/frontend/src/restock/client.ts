declare const __APP_ORIGIN__: string;
const base = __APP_ORIGIN__.replace(/\/$/, '') + '/avise-me';
export const enabled = async (store: number, via: 'app' | 'nc') => {
    try {
        const response = await fetch(base + '/api/lojas/' + store + '?via=' + via);
        return response.ok && await response.json() === true;
    } catch { return false; }
};
export type Selection = {store: number; product: number; variant: number};
export async function signup(selection: Selection, email: string): Promise<{activation:string | null; cancellation:string | null; label:string}> {
    const response = await fetch(base + '/api/pedidos', {
        method: 'POST', headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({...selection, email, consent: true})
    });
    if (!response.ok) throw new Error();
    const data = await response.json();
    return {
        activation: data.activation ? base + '/ativar?token=' + encodeURIComponent(data.activation) : null,
        cancellation: data.cancellation ? base + '/cancelar?token=' + encodeURIComponent(data.cancellation) : null,
        label: data.label
    };
}
const PT = {
    consent: 'Quero receber um e-mail quando esta variante voltar ao estoque.',
    submit: 'Avise-me quando voltar', success: 'Aviso por e-mail cadastrado.',
    push: 'Sim, ativar notificação', question: 'Quer receber o aviso também neste navegador?',
    skip: 'Agora não', error: 'Confira o e-mail e a variante e tente novamente.',
    cancel: 'Cancelar aviso', email: 'E-mail'
};
const ES: typeof PT = {
    consent: 'Quiero recibir un e-mail cuando esta variante vuelva al stock.',
    submit: 'Avisame cuando vuelva', success: 'Aviso por e-mail registrado.',
    push: 'Sí, activar notificación', question: '¿Querés recibir el aviso también en este navegador?',
    skip: 'Ahora no', error: 'Revisá el e-mail y la variante e intentá nuevamente.',
    cancel: 'Cancelar aviso', email: 'E-mail'
};
export function labelsFor(locale: string | null | undefined) {
    return typeof locale === 'string' && locale.toLowerCase().startsWith('es') ? ES : PT;
}
export const labels = PT;
