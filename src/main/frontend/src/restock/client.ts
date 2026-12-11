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
export const labels = {
    consent: 'Quero receber um e-mail quando esta variante voltar ao estoque.',
    submit: 'Avise-me quando voltar', success: 'Aviso por e-mail cadastrado.',
    push: 'Sim, ativar notificação', question: 'Quer receber o aviso também neste navegador?',
    skip: 'Agora não', error: 'Confira o e-mail e a variante e tente novamente.'
};
