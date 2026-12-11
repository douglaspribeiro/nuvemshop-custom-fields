package br.com.nuvemcustomfields.dto;

import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.entity.LivePreview;
import br.com.nuvemcustomfields.entity.LivePreviewComposition;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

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
        @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<Long, List<FieldResponse>> variantFields,
        @JsonInclude(JsonInclude.Include.NON_NULL) Preview livePreview,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<PreviewFace> livePreviewFaces,
        @JsonInclude(JsonInclude.Include.NON_NULL) String livePreviewRevision
) {

    public PersonalizationResponse(boolean enabled, List<FieldResponse> fields, PersonalizationStyleResponse style, String locale) {
        this(enabled, fields, style, locale, false, false, false, List.of(), Map.of(), null, List.of(), null);
    }

    public PersonalizationResponse withComplements() {
        return new PersonalizationResponse(enabled, fields, style, locale, paused, true, variantRestricted, variantIds, variantFields, livePreview, livePreviewFaces, livePreviewRevision);
    }

    public record Preview(String imageUrl, Long fieldId, int left, int top, int width, int height) {}

    public record PreviewFace(String name, String imageUrl, List<LivePreviewComposition.Area> areas,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<PreviewVariantImage> variantImages) {}
    public record PreviewVariantImage(Long variantId, String imageUrl) {}

    public PersonalizationResponse withLivePreview(LivePreview value) {
        return new PersonalizationResponse(enabled, fields, style, locale, paused, complements, variantRestricted, variantIds, variantFields, legacy(value), List.of(), livePreviewRevision);
    }

    public PersonalizationResponse withLivePreviewFaces(List<LivePreviewComposition.Face> faces) {
        if (faces.isEmpty()) return this;
        return new PersonalizationResponse(enabled, fields, style, locale, paused, complements, variantRestricted, variantIds, variantFields,
                faces.stream().map(LivePreviewComposition.Face::legacy).filter(java.util.Objects::nonNull)
                        .findFirst().map(PersonalizationResponse::legacy).orElse(null),
                faces.stream().map(face -> new PreviewFace(face.name(), face.imageUrl(), face.areas(),
                        face.variantImages().stream().map(image -> new PreviewVariantImage(image.variantId(), image.imageUrl())).toList())).toList(), livePreviewRevision);
    }

    public PersonalizationResponse withLivePreviewRevision(String revision) {
        return new PersonalizationResponse(enabled, fields, style, locale, paused, complements, variantRestricted,
                variantIds, variantFields, livePreview, livePreviewFaces, revision);
    }

    private static Preview legacy(LivePreview value) {
        return new Preview(value.imageUrl(), value.fieldId(), value.left(), value.top(), value.width(), value.height());
    }

    public static PersonalizationResponse paused(String locale, PersonalizationStyleResponse style) {
        return new PersonalizationResponse(false, List.of(), style, locale, true, false, false, List.of(), Map.of(), null, List.of(), null);
    }

    public static PersonalizationResponse disabled() {
        return new PersonalizationResponse(false, List.of(), PersonalizationStyleResponse.empty(), StoreLocale.PT_BR.toLanguageTag());
    }
}
