package br.com.nuvemcustomfields.restock;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;

@Service
class RestockCatalog {
    enum Status { AVAILABLE, SOLD_OUT, REMOVED, HIDDEN }
    record Variant(Status status,String label,String url) {}
    private final NuvemshopApiClient api;
    RestockCatalog(NuvemshopApiClient api) { this.api = api; }

    Variant read(Store store,long product,long variant) {
        JsonNode p;
        try { p = api.getCatalogProduct(store,product); }
        catch (HttpClientErrorException.NotFound ex) { return new Variant(Status.REMOVED,"",""); }
        for (var v : p.path("variants")) {
            if (v.path("id").asLong() != variant) continue;
            String visibility=p.path("visibility").asText("");
            if ("hidden".equals(visibility) || (visibility.isBlank() && !p.path("published").asBoolean(true)))
                return new Variant(Status.HIDDEN,"","");
            var names = new ArrayList<String>();
            names.add(localized(p.path("name")));
            v.path("values").forEach(value -> names.add(localized(value)));
            String label = String.join(" · ",names);
            String url = p.path("canonical_url").asText("");
            if (!url.startsWith("https://")) {
                String origin = api.getStorePublicUrl(store);
                if (origin == null) throw new IllegalStateException("Missing storefront URL");
                String path = url.startsWith("/") && !url.startsWith("//") ? url :
                        (p.path("handle").hasNonNull("pt") ? "/produtos/" : "/productos/") + localized(p.path("handle")) + "/";
                url = URI.create(origin).resolve(path).toASCIIString();
            }
            boolean tracked = v.path("stock_management").asBoolean(true);
            if (tracked && !v.path("stock").isIntegralNumber()) return new Variant(Status.HIDDEN,"","");
            Status status = tracked && v.path("stock").asLong() <= 0 ? Status.SOLD_OUT : Status.AVAILABLE;
            String selectedUrl = org.springframework.web.util.UriComponentsBuilder.fromUriString(url)
                    .replaceQueryParam("variant",variant).build(true).toUriString();
            return new Variant(status,label.substring(0,Math.min(255,label.length())),selectedUrl);
        }
        return new Variant(Status.REMOVED,"","");
    }
    private static String localized(JsonNode value) {
        if (value.isTextual()) return value.asText();
        for (String lang : new String[]{"pt","es","en"}) if (value.hasNonNull(lang)) return value.path(lang).asText();
        return "";
    }
}
