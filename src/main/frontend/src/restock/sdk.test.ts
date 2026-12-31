import type {NubeSDK,NubeSDKState} from '@tiendanube/nube-sdk-types';
import {afterEach, expect, it, vi} from 'vitest';
import {App} from './sdk';
import {labelsFor} from './client';

afterEach(()=>vi.unstubAllGlobals());
it('opens the permission link only after requesting the selected sold-out variant',async()=>{
    vi.stubGlobal('self',{__APP_DATA__:{id:'restock-test'}});
    const fetch=vi.fn().mockResolvedValueOnce({ok:true,json:async()=>true})
        .mockResolvedValueOnce({ok:true,json:async()=>({activation:'test',label:'Azul M',cancellation:'cancel'})});
    vi.stubGlobal('fetch',fetch);
    const state={store:{id:2},location:{page:{type:'product',data:{product:{id:10,variants:[
        {id:50,stock_management:true,stock:2},{id:51,stock_management:true,stock:0}
    ]}}}}};
    const events=new Map<string,(s:NubeSDKState)=>void>();
    const render=vi.fn(), clearSlot=vi.fn();
    App({getState:()=>state,on:(name:string,fn:(s:NubeSDKState)=>void)=>events.set(name,fn),
        render,clearSlot} as unknown as NubeSDK);
    expect(render).not.toHaveBeenCalled();
    events.get('product:variant_selected')!({...state,eventPayload:{variant_id:51}} as unknown as NubeSDKState);
    await vi.waitFor(()=>expect(render).toHaveBeenCalled());
    let children=render.mock.lastCall![1].children;
    expect(children.find((c:{type:string})=>c.type==='link')).toBeUndefined();
    children[1].onChange({value:'cliente@example.test'});
    await children[2].onClick();
    expect(JSON.parse(fetch.mock.calls[1][1].body)).toEqual({store:2,product:10,variant:51,email:'cliente@example.test',consent:true});
    children=render.mock.lastCall![1].children;
    expect(children.some((c:{href?:string})=>c.href==='https://app.test/avise-me/ativar?token=test')).toBe(true);
    events.get('product:variant_selected')!({...state,eventPayload:{variant_id:50}} as unknown as NubeSDKState);
    expect(clearSlot).toHaveBeenCalled();
});

it('localizes the restock widget for Spanish stores',()=>{
    expect(labelsFor('es-AR').submit).toBe('Avisame cuando vuelva');
    expect(labelsFor('es').consent).toContain('vuelva al stock');
    expect(labelsFor('pt-BR').submit).toBe('Avise-me quando voltar');
    expect(labelsFor(null).submit).toBe('Avise-me quando voltar');
});
