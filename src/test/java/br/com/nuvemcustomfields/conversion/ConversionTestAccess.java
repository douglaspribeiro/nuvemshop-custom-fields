package br.com.nuvemcustomfields.conversion;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import br.com.nuvemcustomfields.dto.ProductPage;
import br.com.nuvemcustomfields.dto.ProductSummary;
import java.util.List;
import java.util.Set;

/** Permissive gate/catalog doubles for the pre-existing fixture-based tests. */
final class ConversionTestAccess {
    private ConversionTestAccess() {}

    static ConversionProperties properties() {
        return new ConversionProperties(true, null, null, null,
                new ConversionProperties.Pilot(true, null),
                new ConversionProperties.Telemetry(60, 600, 180),
                new ConversionProperties.Catalog(50));
    }

    static ConversionAccess enabled() {
        var access = mock(ConversionAccess.class);
        when(access.enabled(anyLong())).thenReturn(true);
        when(access.realStoreEnabled(anyLong())).thenReturn(true);
        when(access.fixtureEnabled(anyLong())).thenReturn(true);
        when(access.freePreviewAllowed(anyLong())).thenReturn(true);
        when(access.properties()).thenReturn(properties());
        return access;
    }

    static ConversionAccess disabled() {
        var access = mock(ConversionAccess.class);
        when(access.properties()).thenReturn(ConversionProperties.disabled());
        doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND)).when(access).requireEnabled(anyLong());
        return access;
    }

    static ConversionCatalog fixtureCatalog() {
        var catalog = mock(ConversionCatalog.class);
        when(catalog.page(anyLong(), anyInt(), any())).thenAnswer(invocation -> {
            long storeId = invocation.getArgument(0);
            var fixture = ConversionFixture.forStore(storeId);
            return new ProductPage(fixture.products, 1, 50, fixture.products.size(), false, null);
        });
        when(catalog.context(anyLong())).thenAnswer(invocation -> {
            var fixture = ConversionFixture.forStore(invocation.getArgument(0));
            return new ConversionCatalog.StoreContext(fixture.name(), fixture.currency);
        });
        when(catalog.offer(anyLong(), anyLong())).thenAnswer(invocation ->
                ConversionFixture.forStore(invocation.getArgument(0)).offer(invocation.getArgument(1)));
        when(catalog.summary(anyLong(), anyLong())).thenAnswer(invocation -> {
            long productId = invocation.getArgument(1);
            return ConversionFixture.forStore(invocation.getArgument(0)).products.stream()
                    .filter(product -> product.id() == productId).findFirst()
                    .orElse(new ProductSummary(productId, "#" + productId));
        });
        doAnswer(invocation -> {
            long storeId = invocation.getArgument(0);
            Set<Long> products = invocation.getArgument(1);
            Long complementId = invocation.getArgument(2);
            var allowed = ConversionFixture.forStore(storeId).products.stream()
                    .map(ProductSummary::id).collect(java.util.stream.Collectors.toSet());
            if (!allowed.containsAll(products)) throw new CampaignCopy.Invalid("conversion.error.products");
            if (complementId != null && !allowed.contains(complementId)) {
                throw new CampaignCopy.Invalid("conversion.error.complement");
            }
            return null;
        }).when(catalog).validateSelection(anyLong(), anySet(), any());
        return catalog;
    }

    static ConversionTelemetryLimiter limiter() {
        var limiter = mock(ConversionTelemetryLimiter.class);
        when(limiter.tryAcquire(anyLong(), any())).thenReturn(true);
        return limiter;
    }

    static List<Long> unused() { return List.of(); }
}
