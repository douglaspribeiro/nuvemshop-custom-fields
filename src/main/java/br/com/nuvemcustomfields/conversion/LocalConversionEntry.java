package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.config.LocalHomologationGuard;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.AppLocaleResolver;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.repository.StoreRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

@Controller
@Profile("local-homolog & !prod & !production")
@ConditionalOnProperty(name = "local.homologation.enabled", havingValue = "true")
class LocalConversionEntry {
    private static final String FIXTURE_TOKEN = "conversion-fixture-not-an-oauth-token";
    private final LocalHomologationGuard guard;
    private final StoreRepository stores;
    private final ConversionInstallationRepository installations;

    LocalConversionEntry(LocalHomologationGuard guard, StoreRepository stores,
                         ConversionInstallationRepository installations) {
        this.guard = guard;
        this.stores = stores;
        this.installations = installations;
    }

    @PostMapping("/local/homologacao/vitrine")
    @Transactional
    public String enter(@RequestParam String accessKey, @RequestParam ConversionFixture market,
                        HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        if (!guard.accepts(accessKey) || stores.isInstallationBlocked(market.storeId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        var store = stores.findByStoreIdForUpdate(market.storeId).orElseGet(() -> createFixture(market));
        if (!FIXTURE_TOKEN.equals(store.getAccessToken()) || store.getAccessBlockedAt() != null || store.isErasurePending()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        var installation = installations.findByStoreId(market.storeId)
                .orElseGet(() -> installations.save(new ConversionInstallation(market.storeId, market.zone)));
        if (!installation.active()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        ConversionSession.start(request, market.storeId, installation.id());
        request.getSession(false).setAttribute(AppLocaleResolver.SESSION_KEY, StoreLocale.forCountry(market.name()));
        return "redirect:" + ConversionEditor.PATH;
    }

    private Store createFixture(ConversionFixture market) {
        var store = new Store();
        store.setStoreId(market.storeId);
        store.setStoreName(market.storeName);
        store.setStoreCountryCode(market.name());
        store.setStoreCurrency(market.currency);
        store.setAccessToken(FIXTURE_TOKEN);
        store.setUninstalledAt(Instant.now());
        return stores.saveAndFlush(store);
    }
}
