package br.com.nuvemcustomfields.entity;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

public record LivePreviewComposition(List<Face> faces) {
    public static final int MAX_FACES = 4;
    public static final int MAX_AREAS = 4;
    // preview_faces_json is a MySQL TEXT column and its capacity is measured in bytes.
    public static final int MAX_JSON_BYTES = 65_535;

    public static final class SizeExceeded extends IllegalArgumentException {}
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);

    public enum Font { SANS, SERIF, MONO }
    public enum Alignment { START, CENTER, END }

    public record VariantImage(Long variantId, Long imageId, String imageUrl) {}

    public record Face(String name, Long imageId, String imageUrl, List<Area> areas,
                       @JsonInclude(JsonInclude.Include.NON_EMPTY) List<VariantImage> variantImages) {
        public Face(String name, Long imageId, String imageUrl, List<Area> areas) {
            this(name, imageId, imageUrl, areas, List.of());
        }

        public Face {
            if (variantImages == null) variantImages = List.of();
        }

        public Face forVariant(long variantId) {
            return variantImages.stream()
                    .filter(image -> image.variantId() == variantId)
                    .findFirst().map(image -> new Face(name, image.imageId(), image.imageUrl(), areas))
                    .orElseGet(() -> new Face(name, imageId, imageUrl, areas));
        }

        public LivePreview legacy() {
            Area area = areas.stream().filter(candidate -> candidate.photo() == null).findFirst().orElse(null);
            if (area == null) return null;
            return new LivePreview(imageId, imageUrl, area.fieldId(), area.left(), area.top(), area.width(), area.height());
        }
    }

    public record PhotoPermissions(boolean position, boolean scale, boolean crop, boolean rotate,
                                   @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean optionImage) {
        public PhotoPermissions(boolean position, boolean scale, boolean crop, boolean rotate) {
            this(position, scale, crop, rotate, false);
        }
    }

    public record PhotoPose(int x, int y, int zoom, boolean crop, int rotation) {
        public static final PhotoPose DEFAULT = new PhotoPose(0, 0, 100, false, 0);

        public boolean allowed(PhotoPermissions permissions) {
            return x >= -50 && x <= 50 && y >= -50 && y <= 50 && zoom >= 100 && zoom <= 200
                    && rotation >= -90 && rotation <= 90
                    && (permissions.position() || (x == 0 && y == 0))
                    && (permissions.scale() || zoom == 100)
                    && (permissions.crop() || !crop)
                    && (permissions.rotate() || rotation == 0);
        }
    }

    /** Size is a percentage of image width. Rotation is in degrees and curve in percentage points. */
    public record Area(Long fieldId, Integer left, Integer top, Integer width, Integer height,
                       Font font, String color, Integer size, Alignment alignment, Integer rotation, Integer curve,
                       @JsonInclude(JsonInclude.Include.NON_NULL) PhotoPermissions photo) {
        public Area(Long fieldId, Integer left, Integer top, Integer width, Integer height,
                    Font font, String color, Integer size, Alignment alignment, Integer rotation, Integer curve) {
            this(fieldId, left, top, width, height, font, color, size, alignment, rotation, curve, null);
        }

        boolean valid(Set<Long> textFields, Set<Long> photoFields, Set<Long> optionFields) {
            if (fieldId == null || fieldId <= 0 || !LivePreview.areaFits(left, top, width, height)) return false;
            if (photo != null) return (photo.optionImage() ? optionFields : photoFields).contains(fieldId);
            return textFields.contains(fieldId) && font != null && color != null && color.matches("#[a-fA-F0-9]{6}") && within(size, 2, 15)
                    && alignment != null && within(rotation, -90, 90) && within(curve, -60, 60);
        }

        private static boolean within(Integer value, int min, int max) {
            return value != null && value >= min && value <= max;
        }
    }

    public static LivePreviewComposition ofLegacy(LivePreview preview, String name) {
        return new LivePreviewComposition(List.of(new Face(name, preview.imageId(), preview.imageUrl(),
                List.of(new Area(preview.fieldId(), preview.left(), preview.top(), preview.width(), preview.height(),
                        Font.SANS, "#ffffff", 7, Alignment.CENTER, 0, 0)))));
    }

    public static LivePreviewComposition fromJson(String json) {
        if (json == null) throw invalid();
        requireFitsStorage(json);
        try {
            var value = JSON.readValue(json, LivePreviewComposition.class);
            if (value == null) throw invalid();
            return value;
        } catch (JsonProcessingException error) {
            throw invalid();
        }
    }

    public static void requireFitsStorage(String json) {
        if (json.length() > MAX_JSON_BYTES || json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES) {
            throw new SizeExceeded();
        }
    }

    public String toJson() {
        try {
            return JSON.writeValueAsString(this);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("live.preview.serialization", error);
        }
    }

    /** Canonicalize only after all faces and areas are checked. Image URLs come from the store catalog. */
    public LivePreviewComposition validated(Set<Long> fieldIds, Function<Long, String> catalogUrl, Set<Long> variantIds) {
        return validated(fieldIds, Set.of(), catalogUrl, variantIds);
    }

    public LivePreviewComposition validated(Set<Long> textFields, Set<Long> photoFields,
                                             Function<Long, String> catalogUrl, Set<Long> variantIds) {
        return validated(textFields, photoFields, Set.of(), catalogUrl, variantIds);
    }

    public LivePreviewComposition validated(Set<Long> textFields, Set<Long> photoFields, Set<Long> optionFields,
                                             Function<Long, String> catalogUrl, Set<Long> variantIds) {
        if (faces == null || faces.isEmpty() || faces.size() > MAX_FACES) throw invalid();
        Set<String> names = new HashSet<>();
        return new LivePreviewComposition(faces.stream().map(face -> {
            if (face == null || face.name == null || face.imageId == null || face.imageId <= 0
                    || face.areas == null || face.areas.isEmpty() || face.areas.size() > MAX_AREAS) throw invalid();
            String name = face.name.strip();
            if (name.isEmpty() || name.length() > 40 || name.codePoints().anyMatch(Character::isISOControl)
                    || !names.add(name.toLowerCase(Locale.ROOT))) throw invalid();
            String url = catalogUrl.apply(face.imageId);
            if (!LivePreview.validImageUrl(url) || face.areas.stream().anyMatch(
                    area -> area == null || !area.valid(textFields, photoFields, optionFields))) throw invalid();
            return new Face(name, face.imageId, url, List.copyOf(face.areas),
                    validatedVariantImages(face.variantImages, catalogUrl, variantIds));
        }).toList());
    }

    private static List<VariantImage> validatedVariantImages(List<VariantImage> images,
                                                              Function<Long, String> catalogUrl, Set<Long> variantIds) {
        Set<Long> seen = new HashSet<>();
        return images.stream().map(image -> {
            if (image == null || image.variantId() == null || !variantIds.contains(image.variantId())
                    || !seen.add(image.variantId()) || image.imageId() == null || image.imageId() <= 0) throw invalid();
            String url = catalogUrl.apply(image.imageId());
            if (!LivePreview.validImageUrl(url)) throw invalid();
            return new VariantImage(image.variantId(), image.imageId(), url);
        }).sorted(Comparator.comparingLong(VariantImage::variantId)).toList();
    }

    public List<Face> visible(Set<Long> fieldIds, Set<Long> allowedVariants) {
        return visible(fieldIds, Set.of(), allowedVariants);
    }

    public List<Face> visible(Set<Long> textFields, Set<Long> photoFields, Set<Long> allowedVariants) {
        return visible(textFields, photoFields, Set.of(), allowedVariants);
    }

    public List<Face> visible(Set<Long> textFields, Set<Long> photoFields, Set<Long> optionFields, Set<Long> allowedVariants) {
        if (faces == null || faces.size() > MAX_FACES) return List.of();
        return faces.stream()
                .filter(face -> face != null && face.name != null && !face.name.isBlank()
                        && LivePreview.validImageUrl(face.imageUrl) && face.areas != null && face.areas.size() <= MAX_AREAS)
                .map(face -> new Face(face.name, face.imageId, face.imageUrl, face.areas.stream()
                        .filter(area -> area != null && area.valid(textFields, photoFields, optionFields)).toList(),
                        face.variantImages.stream().filter(image -> image != null && image.variantId() != null
                                && image.variantId() > 0 && image.imageId() != null && image.imageId() > 0
                                && LivePreview.validImageUrl(image.imageUrl())
                                && (allowedVariants == null || allowedVariants.contains(image.variantId()))).toList()))
                .filter(face -> !face.areas.isEmpty()).toList();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("live.preview.composition.invalid");
    }
}
