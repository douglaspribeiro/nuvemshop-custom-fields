import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { NubeSDK, NubeSDKState } from "@tiendanube/nube-sdk-types";
import { DISABLED } from "../shared/config";
import { installQuickBuy } from "./quick-buy";

let state:NubeSDKState;
let listeners:Map<string,(state:NubeSDKState)=>void>;
let navigate:ReturnType<typeof vi.fn>,send:ReturnType<typeof vi.fn>,render:ReturnType<typeof vi.fn>,fetchPolicy:ReturnType<typeof vi.fn>;
let nube:NubeSDK;
let quick:ReturnType<typeof installQuickBuy>;
const configured={...DISABLED,enabled:true,fields:[{label:"Moagem",propertyName:"Moagem",fieldType:"SELECT",required:true,options:["En Grano","Molido"]}]};
const conditional = {
    ...configured, variantRestricted: true, variantIds: [789], fields: [
        {...configured.fields[0], id: 100},
        {id: 101, label: "Nome", propertyName: "Nome", fieldType: "TEXT", options: [],
            required: true, visibilityCondition: {sourceId: 100, option: "Molido"}},
    ],
};
const product={id:456,canonical_url:"/produtos/cafe/",variants:[{id:789,values:[{pt:"Padrão"}]}]};
type Node={ariaLabel?:string;__internalId?:string;type?:string;name?:string;id?:string;value?:string;children?:Node[];onChange?:(event:{value:string})=>void;onClick?:()=>void};
function nodes(value:unknown):Node[]{
 if(!value || typeof value!=="object")return[];
 if(Array.isArray(value))return value.flatMap(nodes);
 const n=value as Node;return[n,...nodes(n.children)];
}
function tree(){return render.mock.calls.filter(([slot])=>slot==="before_quick_buy_add_to_cart").slice(-1)[0]?.[1];}
function control(name:string){return nodes(tree()).find(n=>n.name===name)!;}
function button(){return nodes(tree()).find(n=>n.type==="button" && n.onClick)!;}
async function clickSubmit(control = button()) {
    control.onClick!();
    await vi.advanceTimersByTimeAsync(1);
}
async function open(p=product){const count=render.mock.calls.length;listeners.get("quickbuy:open")!({...state,eventPayload:p} as unknown as NubeSDKState);await vi.waitFor(()=>{expect(render.mock.calls.length).toBeGreaterThan(count);expect(control(`ncf-quickbuy-${p.id}-Moagem`)).toBeDefined();});}
function add(id=456,previous=0,next=previous+1,variant:number|null=789){return {...state,eventPayload:{request_id:"native",action:"ADD",item:{product_id:id,variant_id:variant,previous_quantity:previous,new_quantity:next}}} as unknown as NubeSDKState;}
function answer(){return send.mock.calls.filter(([event])=>event==="cart:before_update:result").slice(-1)[0]?.[1]().eventPayload;}
function additions(){return send.mock.calls.filter(([event])=>event==="cart:add").map(([,fn])=>fn().cart.items[0]);}
beforeEach(()=>{
 vi.useFakeTimers();
 vi.stubGlobal("self",{__APP_DATA__:{id:"quick-buy-test"}});
 state={store:{id:123,language:"pt",theme:"patagonia"},cart:{items:[]},location:{url:"https://store.test/",page:{type:"home",data:{sections:[{products:[product]}]}}}} as unknown as NubeSDKState;
 listeners=new Map();navigate=vi.fn();send=vi.fn();render=vi.fn();
 fetchPolicy=vi.fn().mockResolvedValue({ok:true,json:async()=>configured});vi.stubGlobal("fetch",fetchPolicy);
 nube={getState:()=>state,getBrowserAPIs:()=>({navigate}),send,render,clearSlot:vi.fn(),on:(e:string,fn:(s:NubeSDKState)=>void)=>listeners.set(e,fn)} as unknown as NubeSDK;
 quick=installQuickBuy(nube);
});
afterEach(()=>{vi.clearAllTimers();vi.useRealTimers();vi.unstubAllGlobals();});

it.each([123,959276,5656805])("renders quick-buy fields without navigating for store %s",async id=>{
 state.store.id=id;await open();expect(navigate).not.toHaveBeenCalled();expect(nodes(tree()).some(n=>n.id==="ncf-sdk-quickbuy-fields")).toBe(true);
 expect(fetchPolicy.mock.calls[0][0]).toContain(`/stores/${id}/personalization?productId=456`);
 expect(additions()).toHaveLength(0);
});
it.each(["TEXT", "NUMBER", "TEXTAREA"])("keeps %s typing mounted in quick-buy and submits the complete value",async fieldType=>{
 fetchPolicy.mockResolvedValue({ok:true,json:async()=>({...configured,fields:[{...configured.fields[0],fieldType,options:[]}]})});
 await open();await clickSubmit();
 const input=control("ncf-quickbuy-456-Moagem"),quantity=control("ncf-quickbuy-quantity"),submit=button();
 render.mockClear();
 for(const value of ["1","12","123"])input.onChange!({value});
 quantity.onChange!({value:"12"});
 expect(render).not.toHaveBeenCalled();
 await clickSubmit(submit);
 expect(additions()).toEqual([{product_id:456,variant_id:789,quantity:12,properties:{Moagem:"123"}}]);
});
it("retains a localized date draft across reopening and sends both date properties", async () => {
    fetchPolicy.mockResolvedValue({ ok: true, json: async () => ({ ...configured, fields: [{
        ...configured.fields[0], fieldType: "DATE", id: 42, options: [],
    }] }) });
    await open();
    control("ncf-quickbuy-456-Moagem").onChange!({ value: "31/02/2028" });
    await clickSubmit();
    expect(additions()).toHaveLength(0);
    control("ncf-quickbuy-456-Moagem").onChange!({ value: "29/02/2028" });
    listeners.get("quickbuy:close")!(state);
    await open();
    expect(control("ncf-quickbuy-456-Moagem").value).toBe("29/02/2028");
    await clickSubmit();
    expect(additions()[0].properties).toEqual({ Moagem: "29/02/2028", _ncf_temporal_42: "2028-02-29" });
});
it("validates the native add and reissues the selected properties and quantity delta once",async()=>{
 await open();quick.intercept(add());expect(answer().proceed).toBe(false);
 await vi.advanceTimersByTimeAsync(1);expect(additions()).toHaveLength(0);
 control("ncf-quickbuy-456-Moagem").onChange!({value:"Molido"});quick.intercept(add(456,2,7,null));
 await vi.advanceTimersByTimeAsync(1);
 expect(additions()).toEqual([{product_id:456,variant_id:789,quantity:5,properties:{Moagem:"Molido"}}]);
 quick.intercept(add(456,2,7,null));expect(answer().proceed).toBe(true);expect(additions()).toHaveLength(1);
});
it("provides a direct personalized add with validated quantity and single variant",async()=>{
 await open();control("ncf-quickbuy-456-Moagem").onChange!({value:"En Grano"});control("ncf-quickbuy-quantity").onChange!({value:"0"});await clickSubmit();
 expect(additions()).toHaveLength(0);control("ncf-quickbuy-quantity").onChange!({value:"3"});await clickSubmit();
 expect(additions()[0]).toMatchObject({quantity:3,properties:{Moagem:"En Grano"}});await clickSubmit();expect(additions()).toHaveLength(1);
});
it("preserves an existing choice while sending a different personalization",async()=>{
 state.cart.items=[{id:1,product_id:456,variant_id:789,quantity:1,properties:{Moagem:"En Grano"}}] as unknown as NubeSDKState["cart"]["items"];
 await open();control("ncf-quickbuy-456-Moagem").onChange!({value:"Molido"});control("ncf-quickbuy-quantity").onChange!({value:"6"});await clickSubmit();
 expect(additions()[0]).toMatchObject({quantity:6,properties:{Moagem:"Molido"}});
 expect(state.cart.items[0].properties).toEqual({Moagem:"En Grano"});
});
it("requires an explicit variant when the theme does not report one",async()=>{
 await open({...product,variants:[{id:789,values:[{pt:"Pequeno"}]},{id:790,values:[{pt:"Grande"}]}]});
 control("ncf-quickbuy-456-Moagem").onChange!({value:"Molido"});await clickSubmit();expect(additions()).toHaveLength(0);
 control("ncf-quickbuy-variant").onChange!({value:"790"});await clickSubmit();expect(additions()[0].variant_id).toBe(790);
});
it("keeps drafts isolated across products and ignores callbacks from a closed form",async()=>{
 await open();const stale=control("ncf-quickbuy-456-Moagem");stale.onChange!({value:"Molido"});listeners.get("quickbuy:close")!(state);
 await open({...product,id:999});stale.onChange!({value:"En Grano"});expect(control("ncf-quickbuy-999-Moagem").value).toBe("");
 listeners.get("quickbuy:close")!(state);await open();expect(control("ncf-quickbuy-456-Moagem").value).toBe("Molido");
});
it("retains input on failed or unconfirmed adds, clearing only a confirmed matching choice",async()=>{
 await open();control("ncf-quickbuy-456-Moagem").onChange!({value:"Molido"});await clickSubmit();
 quick.finished({...state,eventPayload:{product_id:456,variant_id:789}} as NubeSDKState,false);expect(control("ncf-quickbuy-456-Moagem").value).toBe("Molido");
 await clickSubmit();quick.finished({...state,eventPayload:{product_id:456,variant_id:789}} as NubeSDKState,true);expect(control("ncf-quickbuy-456-Moagem").value).toBe("Molido");
 await clickSubmit();quick.finished({...state,eventPayload:{product_id:456,variant_id:789,properties:{Moagem:"Molido"}}} as NubeSDKState,true);
 expect(control("ncf-quickbuy-456-Moagem").value).toBe("");
});
it("falls back to the PDP when a theme lacks the quick-buy slot",async()=>{
 state.store.theme="idea";listeners.get("quickbuy:open")!({...state,eventPayload:product} as unknown as NubeSDKState);
 await vi.waitFor(()=>expect(navigate).toHaveBeenCalledWith("/produtos/cafe/"));expect(tree()).toBeUndefined();
});
it("discovers and uses the quick-buy slot on another compatible theme",async()=>{
 state.store.theme="other";Object.assign(nube,{api:{getAvailableSlots:()=>({getStatic:async()=>[{slotId:"before_quick_buy_add_to_cart"}]})}});
 await open();expect(navigate).not.toHaveBeenCalled();
});
it("retains native purchase for products without fields or with paused configuration",async()=>{
 fetchPolicy.mockResolvedValue({ok:true,json:async()=>({...DISABLED,paused:true})});
 listeners.get("quickbuy:open")!({...state,eventPayload:product} as unknown as NubeSDKState);quick.intercept(add());
 await vi.waitFor(()=>expect(answer().proceed).toBe(true));expect(navigate).not.toHaveBeenCalled();expect(tree()).toBeUndefined();
});
it("keeps direct grid additions safe when no quick-buy form is open",async()=>{
 quick.intercept(add());await vi.waitFor(()=>expect(navigate).toHaveBeenCalledWith("/produtos/cafe/"));expect(answer().proceed).toBe(false);
});
it("refreshes policy on every grid purchase without reloading the page", async () => {
    state.location = {...state.location, page: {type: "home", data: {products: [{
        ...product, variants: [...product.variants, {id: 790}],
    }]}}} as unknown as NubeSDKState["location"];
    fetchPolicy.mockResolvedValue({ok: true, json: async () => DISABLED});
    await quick.syncCatalog(state);
    expect(quick.intercept(add())).toBe(true);
    await vi.waitFor(() => expect(answer()).toMatchObject({proceed: true}));

    fetchPolicy.mockResolvedValue({ok: true, json: async () => conditional});
    expect(quick.intercept(add())).toBe(true);
    await vi.waitFor(() => expect(answer()).toMatchObject({
        proceed: false, reason: "personalization_requires_product_page",
    }));
    expect(navigate).toHaveBeenCalledWith("/produtos/cafe/");
    expect(quick.intercept(add(456, 0, 1, 790))).toBe(true);
    await vi.waitFor(() => expect(answer()).toMatchObject({proceed: true, reason: "quick_buy_variant_without_fields"}));
    expect(additions()).toHaveLength(0);
});

it("redirects instead of submitting an open draft when the flag activates a required condition", async () => {
    await open();
    control("ncf-quickbuy-456-Moagem").onChange!({value: "Molido"});
    fetchPolicy.mockResolvedValue({ok: true, json: async () => conditional});
    await clickSubmit();
    expect(navigate).toHaveBeenCalledWith("/produtos/cafe/");
    expect(additions()).toHaveLength(0);
});

it.each(["", "Resposta anterior"])("omits a field now hidden by the flag when the open draft held %j", async value => {
    fetchPolicy.mockResolvedValue({ok: true, json: async () => ({
        ...configured, fields: [...configured.fields,
            {id: 101, label: "Nome", propertyName: "Nome", fieldType: "TEXT", options: [], required: true}],
    })});
    await open();
    control("ncf-quickbuy-456-Moagem").onChange!({value: "Molido"});
    control("ncf-quickbuy-456-Nome").onChange!({value});

    fetchPolicy.mockResolvedValue({ok: true, json: async () => configured});
    await clickSubmit();
    expect(control("ncf-quickbuy-456-Nome")).toBeUndefined();
    expect(additions()).toEqual([{product_id: 456, variant_id: 789, quantity: 1, properties: {Moagem: "Molido"}}]);
});

it("does not submit after the open draft closes during the policy refresh", async () => {
    await open();
    control("ncf-quickbuy-456-Moagem").onChange!({value: "Molido"});
    let resolve!: (response: unknown) => void;
    fetchPolicy.mockReturnValueOnce(new Promise(done => {resolve = done;}));
    button().onClick!();
    listeners.get("quickbuy:close")!(state);
    resolve({ok: true, json: async () => configured});
    await vi.advanceTimersByTimeAsync(1);
    expect(additions()).toHaveLength(0);
    expect(navigate).not.toHaveBeenCalled();
});
it("leaves PDP purchase and removals to their existing handlers",()=>{
 state.location.page={type:"product",data:{product}} as unknown as NubeSDKState["location"]["page"];
 expect(quick.intercept(add())).toBe(false);
 expect(quick.intercept({...state,eventPayload:{request_id:"remove",action:"REMOVE",item:{product_id:456}}} as NubeSDKState)).toBe(false);
 expect(fetchPolicy).not.toHaveBeenCalled();
});
it("cancels safely on policy failure without adding an unpersonalized item",async()=>{
 fetchPolicy.mockRejectedValue(Error("offline"));quick.intercept(add());
 await vi.waitFor(()=>expect(answer()).toMatchObject({proceed:false,reason:"personalization_policy_unavailable"}));expect(additions()).toHaveLength(0);
});
it("ignores late responses after the modal closes or location changes",async()=>{
 let resolve!:(response:unknown)=>void;fetchPolicy.mockReturnValue(new Promise(done=>{resolve=done;}));
 listeners.get("quickbuy:open")!({...state,eventPayload:product} as unknown as NubeSDKState);listeners.get("quickbuy:close")!(state);
 resolve({ok:true,json:async()=>configured});await vi.advanceTimersByTimeAsync(1);expect(tree()).toBeUndefined();expect(navigate).not.toHaveBeenCalled();
});
it("cancels a pending grid add if the customer navigates during lookup",async()=>{
 let resolve!:(response:unknown)=>void;fetchPolicy.mockReturnValue(new Promise(done=>{resolve=done;}));quick.intercept(add());
 state={...state,location:{...state.location,url:"https://store.test/contact/"}};quick.locationChanged();resolve({ok:true,json:async()=>configured});
 await vi.waitFor(()=>expect(answer()).toMatchObject({proceed:false,reason:"quick_buy_context_changed"}));expect(navigate).not.toHaveBeenCalled();
});

it("does not authorize a grid add using the previous store's response at the same URL", async () => {
    let resolve!: (response: unknown) => void;
    fetchPolicy.mockReturnValueOnce(new Promise(done => {resolve = done;}));
    expect(quick.intercept(add())).toBe(true);
    state = {...state, store: {...state.store, id: 124}};
    resolve({ok: true, json: async () => DISABLED});
    await vi.waitFor(() => expect(answer()).toMatchObject({proceed: false, reason: "quick_buy_context_changed"}));
    expect(navigate).not.toHaveBeenCalled();
});

it("releases a failed add with the SDK's null payload and preserves its choices",async()=>{
 await open();control("ncf-quickbuy-456-Moagem").onChange!({value:"Molido"});await clickSubmit();
 quick.finished({...state,eventPayload:null},false);
 expect(control("ncf-quickbuy-456-Moagem").value).toBe("Molido");await clickSubmit();expect(additions()).toHaveLength(2);
});
it("times out without resending or erasing the draft",async()=>{
 await open();control("ncf-quickbuy-456-Moagem").onChange!({value:"Molido"});await clickSubmit();
 await vi.advanceTimersByTimeAsync(15001);expect(additions()).toHaveLength(1);expect(control("ncf-quickbuy-456-Moagem").value).toBe("Molido");
 expect(JSON.stringify(tree())).toContain("Confira o carrinho");
});
it("does not infer one personalized line from several matching cart lines",async()=>{
 state.cart.items=[{product_id:456,variant_id:789,properties:{Moagem:'En Grano'}},{product_id:456,variant_id:789,properties:{Moagem:'Molido'}}] as unknown as NubeSDKState['cart']['items'];
 quick.intercept(add(456,2,3));await vi.waitFor(()=>expect(answer()?.proceed).toBe(false));expect(additions()).toHaveLength(0);
});

it("falls back instead of rendering a form with no resolvable variant",async()=>{
 listeners.get("quickbuy:open")!({...state,eventPayload:{id:456,canonical_url:'/produtos/cafe/'}} as unknown as NubeSDKState);
 await vi.waitFor(()=>expect(navigate).toHaveBeenCalledWith('/produtos/cafe/'));expect(tree()).toBeUndefined();
});

it("replaces configured Patagonia card actions with a personalized modal, preserving native actions for unconfigured products",async()=>{
 state.location.page={type:'products',data:{products:[product,{...product,id:999}]}} as unknown as NubeSDKState['location']['page'];
 fetchPolicy.mockImplementation(async(url:string)=>({ok:true,json:async()=>url.includes('productId=999')?DISABLED:configured}));
 await quick.syncCatalog(state);
 const cards=render.mock.calls.filter(([slot])=>slot==='before_product_grid_item_name').slice(-1)[0][1];
 expect(cards).toHaveLength(1);expect(cards[0].key).toBe(456);
 nodes(cards).find(n=>n.type==='button')!.onClick!();
 const modal=render.mock.calls.filter(([slot])=>slot==='modal_content').slice(-1)[0][1];
 expect(nodes(modal).some(n=>n.name==='ncf-quickbuy-456-Moagem')).toBe(true);
 expect(navigate).not.toHaveBeenCalled();
});
it("routes a failed card policy to the product page instead of adding without fields",async()=>{
 fetchPolicy.mockRejectedValue(Error('offline'));
 state.location.page={type:'products',data:{products:[product]}} as unknown as NubeSDKState['location']['page'];
 await quick.syncCatalog(state);
 const cards=render.mock.calls.filter(([slot])=>slot==='before_product_grid_item_name').slice(-1)[0][1];
 nodes(cards).find(n=>n.type==='button')!.onClick!();expect(navigate).toHaveBeenCalledWith('/produtos/cafe/');expect(additions()).toHaveLength(0);
});
it("does not restore catalog actions after navigating away during policy lookup",async()=>{
 let resolve!:(response:unknown)=>void;fetchPolicy.mockReturnValue(new Promise(done=>{resolve=done;}));
 state.location.page={type:'products',data:{products:[product]}} as unknown as NubeSDKState['location']['page'];
 const pending=quick.syncCatalog(state);const count=render.mock.calls.length;
 quick.locationChanged();resolve({ok:true,json:async()=>configured});await pending;
 expect(render.mock.calls).toHaveLength(count);
});

it("keeps action event identifiers separate for two configured cards",async()=>{
 state.location.page={type:'products',data:{products:[product,{...product,id:999}]}} as unknown as NubeSDKState['location']['page'];
 await quick.syncCatalog(state);
 const cards=render.mock.calls.filter(([slot])=>slot==='before_product_grid_item_name').slice(-1)[0][1];
 const actions=cards.map((card:unknown)=>nodes(card).find(n=>n.type==='button'));
 expect(actions[0].__internalId).not.toBe(actions[1].__internalId);
 actions[0].onClick!();
 const first=render.mock.calls.filter(([slot])=>slot==='modal_content').slice(-1)[0][1];
 expect(nodes(first).some(n=>n.name==='ncf-quickbuy-456-Moagem')).toBe(true);
});

it("clears values when switching through a variant without personalization",async()=>{
    fetchPolicy.mockResolvedValue({ok:true,json:async()=>({...configured,variantRestricted:true,variantIds:[789]})});
    const item={...product,variants:[...product.variants,{id:790,values:[{pt:"Sem personalização"}]}]};
    listeners.get("quickbuy:open")!({...state,eventPayload:item} as unknown as NubeSDKState);
    await vi.waitFor(()=>expect(control("ncf-quickbuy-variant")).toBeDefined());
    expect(control("ncf-quickbuy-456-Moagem")).toBeUndefined();
    control("ncf-quickbuy-variant").onChange!({value:"789"});
    const old=control("ncf-quickbuy-456-Moagem");
    old.onChange!({value:"Molido"});
    control("ncf-quickbuy-variant").onChange!({value:"790"});
    expect(control("ncf-quickbuy-456-Moagem")).toBeUndefined();
    await clickSubmit();
    expect(additions()).toEqual([{product_id:456,variant_id:790,quantity:1,properties:{}}]);
    quick.finished({...state,eventPayload:{product_id:456,variant_id:790,properties:{}}} as NubeSDKState,true);
    control("ncf-quickbuy-variant").onChange!({value:"789"});
    old.onChange!({value:"Molido"});
    expect(control("ncf-quickbuy-456-Moagem").value).toBe("");
    await clickSubmit();
    expect(additions()).toHaveLength(1);
});

it("shows conflict message on quick-buy simple variant when cart already has conflicting variant properties", async () => {
    fetchPolicy.mockResolvedValue({
        ok: true,
        json: async () => ({ ...configured, variantRestricted: true, variantIds: [789] }),
    } as Response);
    state = {
        ...state,
        cart: { items: [{ id: 1, product_id: 456, variant_id: 790, properties: { Moagem: "Grão" } }] },
    } as unknown as NubeSDKState;
    const handled = quick.intercept(add(456, 1, 2, 790));
    expect(handled).toBe(true);
    await vi.waitFor(() => expect(answer()).toEqual({
        request_id: "native",
        proceed: false,
        reason: "personalization_cart_conflict",
    }));
    const notice = render.mock.calls.find(([slot]) => slot === "before_main_content")?.[1];
    expect(JSON.stringify(notice)).toContain("já está no carrinho com outros dados");
});

it("sends and confirms the variant-specific historical image reference in quick-buy", async () => {
    fetchPolicy.mockResolvedValue({ok:true,json:async()=>({...configured,fields:[{
        ...configured.fields[0], id:41, fieldType:"IMAGE_SELECT", options:["Floral"],
        imageOptions:[{label:"Floral",thumbnailUrl:"/small",imageUrl:"/large",productionVariantRefs:{789:"signed-789"}}],
    }]})});
    listeners.get("quickbuy:open")!({...state,eventPayload:product} as unknown as NubeSDKState);
    const option = () => nodes(tree()).find(node => node.type === "button" && node.ariaLabel?.includes("Floral"));
    await vi.waitFor(() => expect(option()).toBeDefined());
    option()!.onClick!();
    quick.intercept(add());
    await vi.advanceTimersByTimeAsync(1);
    expect(additions()[0].properties).toEqual({Moagem:"Floral",_ncf_image_41:"signed-789"});
    quick.finished({...state,eventPayload:{...additions()[0]}}, true);
    expect(additions()).toHaveLength(1);
});

it.each([
    {variant: 789, proceed: false, reason: "personalization_requires_product_page"},
    {variant: 790, proceed: true, reason: "quick_buy_variant_without_fields"},
    {variant: 791, proceed: false, reason: "personalization_requires_product_page"},
    {variant: null, proceed: false, reason: "personalization_requires_product_page"},
])("scopes native quick buy for a conditional product to variant $variant", async ({variant, proceed, reason}) => {
    state.location = {...state.location, page: {type: "home", data: {sections: [{products: [{
        ...product, variants: [...product.variants, {id: 790, values: [{pt: "Simples"}]}],
    }]}]}}} as unknown as NubeSDKState["location"];
    fetchPolicy.mockResolvedValue({ok: true, json: async () => ({
        ...configured, variantRestricted: true, variantIds: [789], fields: [
            {...configured.fields[0], id: 100},
            {id: 101, label: "Nombre", propertyName: "Nombre", fieldType: "TEXT", options: [],
                visibilityCondition: {sourceId: 100, option: "Molido"}},
        ],
    })});
    expect(quick.intercept(add(456, 0, 1, variant))).toBe(true);
    await vi.waitFor(() => expect(answer()).toMatchObject({proceed, reason}));
    if (proceed) expect(navigate).not.toHaveBeenCalled();
    else expect(navigate).toHaveBeenCalledWith("/produtos/cafe/");
    expect(tree()).toBeUndefined();
    expect(additions()).toHaveLength(0);
});

it("redirects to the product page when a field needs file upload",async()=>{
 fetchPolicy.mockResolvedValue({ok:true,json:async()=>({...configured,fields:[
   {...configured.fields[0]},
   {label:"Foto",propertyName:"Foto",fieldType:"FILE_UPLOAD",required:true,options:[]}]})});
 listeners.get("quickbuy:open")!({...state,eventPayload:product} as unknown as NubeSDKState);
 await vi.waitFor(()=>expect(navigate).toHaveBeenCalledWith("/produtos/cafe/"));
 expect(tree()).toBeUndefined();
 expect(additions()).toHaveLength(0);
});
