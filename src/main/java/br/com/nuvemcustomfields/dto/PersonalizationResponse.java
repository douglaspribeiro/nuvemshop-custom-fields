package br.com.nuvemcustomfields.dto;

import br.com.nuvemcustomfields.i18n.StoreLocale;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * `locale` viaja junto porque o script de vitrine roda em Web Worker sem acesso ao DOM:
 * nao consegue ler o idioma da pagina, entao o idioma da loja vem do servidor.
 */
public record PersonalizationResponse(
        boolean enabled,
        List<FieldResponse> fields,
        PersonalizationStyleResponse style,
        String locale,
        boolean paused,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean complements,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean variantRestricted,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Long> variantIds,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) java.util.Map<Long, List<FieldResponse>> variantFields
) {

    public PersonalizationResponse(boolean enabled, List<FieldResponse> fields, PersonalizationStyleResponse style, String locale) {
        this(enabled, fields, style, locale, false, false, false, List.of(), java.util.Map.of());
    }

    public PersonalizationResponse withComplements() {
        return new PersonalizationResponse(enabled, fields, style, locale, paused, true, variantRestricted, variantIds, variantFields);
    }

    public static PersonalizationResponse paused(String locale, PersonalizationStyleResponse style) {
        return new PersonalizationResponse(false, List.of(), style, locale, true, false, false, List.of(), java.util.Map.of());
    }

    public static PersonalizationResponse disabled() {
        return new PersonalizationResponse(false, List.of(), PersonalizationStyleResponse.empty(), StoreLocale.PT_BR.toLanguageTag());
    }
}
