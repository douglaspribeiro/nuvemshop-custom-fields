package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.dto.ProductSummary;
import java.time.ZoneId;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

enum ConversionFixture {
    BR(990000000011L, "Loja fictícia BR", "BRL", "America/Sao_Paulo",
            List.of(new ProductSummary(900001L, "Caneca de teste"), new ProductSummary(900002L, "Caderno de teste"),
                    new ProductSummary(900003L, "Presente de teste"))),
    AR(990000000012L, "Tienda ficticia AR", "ARS", "America/Argentina/Buenos_Aires",
            List.of(new ProductSummary(900001L, "Taza de prueba"), new ProductSummary(900002L, "Cuaderno de prueba"),
                    new ProductSummary(900004L, "Regalo de prueba")));

    final long storeId;
    final String storeName;
    final String currency;
    final ZoneId zone;
    final List<ProductSummary> products;

    ConversionFixture(long storeId, String storeName, String currency, String zone, List<ProductSummary> products) {
        this.storeId = storeId;
        this.storeName = storeName;
        this.currency = currency;
        this.zone = ZoneId.of(zone);
        this.products = products;
    }

    record Variant(long id, String name, String price, int stock) {}

    record Offer(long id, String name, String image, String productPath, boolean nativeSelection, List<Variant> variants) {
        public boolean available() { return variants.stream().anyMatch(variant -> variant.stock() > 0); }
    }

    Offer offer(long productId) {
        return products.stream().filter(product -> product.id() == productId).findFirst().map(product -> {
            long variantId = productId * 10;
            String price = this == BR ? "29.90" : "3900.00";
            var variants = switch ((int) (productId - 900000)) {
                case 2 -> List.of(new Variant(variantId + 1, "P", price, 4),
                        new Variant(variantId + 2, "M", this == BR ? "32.90" : "4200.00", 2),
                        new Variant(variantId + 3, "G", price, 0));
                case 3, 4 -> List.of(new Variant(variantId + 1, "", price, 0));
                default -> List.of(new Variant(variantId + 1, "", price, 6));
            };
            return new Offer(productId, product.name(), productId == 900002 ? "/images/caderno-floral.webp" : null,
                    (this == BR ? "/produtos/" : "/productos/") + productId, this == AR && variants.size() > 1, variants);
        }).orElse(null);
    }

    static ConversionFixture forStore(long storeId) {
        for (ConversionFixture fixture : values()) {
            if (fixture.storeId == storeId) {
                return fixture;
            }
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
}
