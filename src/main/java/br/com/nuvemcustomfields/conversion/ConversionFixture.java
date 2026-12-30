package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.dto.ProductSummary;
import java.time.ZoneId;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

enum ConversionFixture {
    BR(990000000011L, "Loja fictícia BR", "BRL", "America/Sao_Paulo",
            List.of(new ProductSummary(900001L, "Caneca de teste"), new ProductSummary(900002L, "Camiseta de teste"),
                    new ProductSummary(900003L, "Presente de teste"))),
    AR(990000000012L, "Tienda ficticia AR", "ARS", "America/Argentina/Buenos_Aires",
            List.of(new ProductSummary(900001L, "Taza de prueba"), new ProductSummary(900002L, "Remera de prueba"),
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

    static ConversionFixture forStore(long storeId) {
        for (ConversionFixture fixture : values()) {
            if (fixture.storeId == storeId) {
                return fixture;
            }
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
}
