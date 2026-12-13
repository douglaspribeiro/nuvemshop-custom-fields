package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.FeatureFlag;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.FeatureAccessProperties;
import br.com.nuvemcustomfields.repository.FeatureFlagRepository;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
public class GlobalReleaseFlags {
    public enum Flag {
        LIVE_PREVIEW("release.live-preview", "Prévia da personalização"),
        FIELD_CONDITIONS("release.field-conditions", "Campos condicionais"),
        NEW_UPLOAD_FORMATS("release.upload-formats", "Uploads HEIC/HEIF, WebP e SVG"),
        ULTRA_PRODUCTION("release.ultra-production", "Novas operações de Produção Ultra"),
        SCHEDULED_PIX_ENROLLMENT("release.scheduled-pix-enrollment", "Novas adesões ao Pix agendado");

        private final String key;
        private final String description;

        Flag(String key, String description) {
            this.key = key;
            this.description = description;
        }

        public String key() { return key; }
        public String description() { return description; }
    }

    public record Storefront(boolean preview, boolean conditions, boolean uploadFormats, boolean production) {}

    private final FeatureFlagRepository repository;

    public GlobalReleaseFlags(FeatureFlagRepository repository) {
        this.repository = repository;
    }

    public boolean enabled(Flag flag) {
        return repository.findById(flag.key()).filter(row -> flag.key().equals(row.getKey()))
                .map(FeatureFlag::isEnabled).orElse(false);
    }

    public boolean allowsScheduledPix(Store store) {
        return store != null && store.isActive() && store.getStoreId() != null && store.getStoreId() > 0
                && FeatureAccessProperties.isBrazilCountry(store.getStoreCountryCode())
                && enabled(Flag.SCHEDULED_PIX_ENROLLMENT);
    }

    public void requireProduction() {
        if (!enabled(Flag.ULTRA_PRODUCTION)) throw new ResponseStatusException(NOT_FOUND, "production.release.disabled");
    }

    public Storefront storefront() {
        var flags = List.of(Flag.LIVE_PREVIEW, Flag.FIELD_CONDITIONS, Flag.NEW_UPLOAD_FORMATS, Flag.ULTRA_PRODUCTION);
        Set<Flag> enabled = EnumSet.noneOf(Flag.class);
        for (var row : repository.findAllById(flags.stream().map(Flag::key).toList())) {
            if (row.isEnabled()) {
                flags.stream().filter(flag -> flag.key().equals(row.getKey())).findFirst().ifPresent(enabled::add);
            }
        }
        return new Storefront(enabled.contains(Flag.LIVE_PREVIEW), enabled.contains(Flag.FIELD_CONDITIONS),
                enabled.contains(Flag.NEW_UPLOAD_FORMATS), enabled.contains(Flag.ULTRA_PRODUCTION));
    }
}
