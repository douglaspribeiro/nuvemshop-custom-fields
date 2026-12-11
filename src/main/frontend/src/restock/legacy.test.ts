// @vitest-environment jsdom
import {afterEach,expect,it,vi} from 'vitest';

afterEach(()=>{vi.unstubAllGlobals();document.body.replaceChildren();});
it('switches variants and keeps the email confirmation when browser notifications are skipped',async()=>{
    vi.stubGlobal('LS',{store:{id:2}});
    const fetch=vi.fn().mockResolvedValueOnce({ok:true,json:async()=>true}).mockResolvedValueOnce({
        ok:true,json:async()=>({label:'Azul M',activation:'test',cancellation:'cancel'})
    });
    vi.stubGlobal('fetch',fetch);
    document.body.innerHTML=`<div data-variants='[{"id":50,"option0":"G","available":true},{"id":51,"option0":"M","available":false}]'>
        <form id="product_form"><input name="add_to_cart" value="10"><select name="variation[0]"><option>G</option><option>M</option></select></form></div>`;
    await import('./legacy');
    await vi.waitFor(()=>expect(document.getElementById('avise-me-legado')).not.toBeNull());
    const panel=document.getElementById('avise-me-legado')!;
    expect(panel.children).toHaveLength(0);
    const select=document.querySelector('select')!;
    select.value='M'; select.dispatchEvent(new Event('change',{bubbles:true}));
    panel.querySelector('input')!.value='cliente@example.test';
    panel.dispatchEvent(new Event('submit',{cancelable:true}));
    await vi.waitFor(()=>expect(panel.textContent).toContain('Azul M'));
    expect(JSON.parse(fetch.mock.calls[1][1].body).variant).toBe(51);
    panel.querySelector('button')!.click();
    expect(panel.textContent).toContain('Aviso por e-mail cadastrado');
    expect(panel.textContent).not.toContain('ativar notificação');
});
