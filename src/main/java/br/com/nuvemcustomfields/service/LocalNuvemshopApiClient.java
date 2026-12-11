package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.config.LocalHomologationGuard;
import br.com.nuvemcustomfields.dto.*;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Component
@Primary
@Profile("local-homolog & !prod & !production")
@ConditionalOnProperty(name="local.homologation.enabled",havingValue="true")
public class LocalNuvemshopApiClient extends NuvemshopApiClient {
    public LocalNuvemshopApiClient(NuvemshopProperties p,RestClient.Builder b,LocalHomologationGuard guard){super(p,b);}
    private void check(Store store){if(store==null || !Long.valueOf(LocalHomologationGuard.STORE_ID).equals(store.getStoreId()) || !LocalHomologationGuard.STORE_TOKEN.equals(store.getAccessToken()))throw new IllegalArgumentException("A API simulada aceita somente a loja fictícia local.");}
    @Override public StoreProfile getStoreProfile(Store store){check(store);return new StoreProfile(store.getStoreName(),"BR","BRL",store.getStoreEmail());}
    @Override public List<String> getStoreContactPhones(Store store){check(store);return List.of();}
    @Override public ProductPage listProducts(Store store,int page,int perPage,String query){
        check(store);int p=Math.max(1,page),size=Math.clamp(perPage,1,200);
        var products=List.of(new ProductSummary(900001L,"Caneca de teste"),new ProductSummary(900002L,"Camiseta de teste"),new ProductSummary(900003L,"Presente de teste"))
                .stream().filter(item->query==null || query.isBlank() || item.name().toLowerCase(java.util.Locale.ROOT).contains(query.toLowerCase(java.util.Locale.ROOT))).toList();
        return new ProductPage(products.stream().skip((long)(p-1)*size).limit(size).toList(),p,size,products.size(),(long)p*size<products.size(),query);
    }
    @Override public ProductSummary getProduct(Store store,long productId) {
        check(store);
        return listProducts(store,1,200,null).items().stream()
                .filter(product -> product.id()==productId).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("template.product.invalid"));
    }
    @Override public Map<Long, String> productImages(Store store, List<Long> productIds) {
        check(store);
        return Map.of();
    }
    @Override public JsonNode getCatalogProduct(Store store, long productId) {
        var product = getProduct(store, productId);
        var result = JsonNodeFactory.instance.objectNode();
        result.put("id", product.id()).put("visibility", "visible");
        result.putObject("name").put("pt", product.name());
        result.putArray("variants").addObject().put("id", productId + 10000).put("price", "12.00");
        return result;
    }
    @Override public JsonNode getCatalogProductBySku(Store store, String sku) {
        check(store);
        return null;
    }
    @Override public JsonNode createCatalogProduct(Store store, java.util.Map<String, ?> product) {
        check(store);
        throw new UnsupportedOperationException("A loja fictícia local não cria produtos na Nuvemshop.");
    }
    private JsonNode empty(Store s){check(s);return JsonNodeFactory.instance.arrayNode();}
    @Override public JsonNode listWebhooks(Store s){return empty(s);}
    @Override public JsonNode listScripts(Store s){return empty(s);}
    @Override public JsonNode ordersByNumber(Store store, String number) { return empty(store); }
    @Override public JsonNode listRecentOrders(Store s){return empty(s);}
    @Override public JsonNode listOrdersForSales(Store s,int p,int size,Instant c1,Instant c2,Instant u1,Instant u2){return empty(s);}
    @Override public void createWebhook(Store s,String event,String url){check(s);}
    @Override public void createScript(Store s,Long id){check(s);}
    @Override public void deleteScript(Store s,Long id){check(s);}
}
