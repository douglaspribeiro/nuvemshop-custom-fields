package br.com.nuvemcustomfields.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.net.URI;

/** One text area on the catalog image, in percentages of the displayed image. */
@Embeddable
public record LivePreview(
        @Column(name = "preview_image_id") Long imageId,
        @Column(name = "preview_image_url", length = 2048) String imageUrl,
        @Column(name = "preview_field_id") Long fieldId,
        @Column(name = "preview_area_left") Integer left,
        @Column(name = "preview_area_top") Integer top,
        @Column(name = "preview_area_width") Integer width,
        @Column(name = "preview_area_height") Integer height
) {
    public boolean valid() {
        return imageId != null && imageId > 0 && fieldId != null && fieldId > 0
                && validImageUrl(imageUrl) && areaFits(left, top, width, height);
    }

    public static boolean acceptsField(PersonalizationField field) {
        return field.getFieldType() == FieldType.TEXT;
    }

    public static boolean validImageUrl(String url) {
        if (url == null || url.length() > 2048) return false;
        try {
            URI uri = URI.create(url);
            return "https".equals(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getFragment() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static boolean areaFits(Integer left, Integer top, Integer width, Integer height) {
        return axisFits(left, width) && axisFits(top, height);
    }

    private static boolean axisFits(Integer offset, Integer extent) {
        return offset != null && extent != null && offset >= 0 && extent >= 10 && extent <= 100
                && offset <= 100 - extent;
    }
}
