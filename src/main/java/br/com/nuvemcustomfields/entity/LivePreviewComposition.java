package br.com.nuvemcustomfields.entity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

public record LivePreviewComposition(List<Face> faces) {
    public static final int MAX_FACES = 4;
    public static final int MAX_AREAS = 4;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);

    public enum Font { SANS, SERIF, MONO }
    public enum Alignment { START, CENTER, END }

    public record Face(String name, Long imageId, String imageUrl, List<Area> areas) {
        public LivePreview legacy() {
            Area area = areas.getFirst();
            return new LivePreview(imageId, imageUrl, area.fieldId(), area.left(), area.top(), area.width(), area.height());
        }
    }

    /** Size is a percentage of image width. Rotation is in degrees and curve in percentage points. */
    public record Area(Long fieldId, Integer left, Integer top, Integer width, Integer height,
                       Font font, String color, Integer size, Alignment alignment, Integer rotation, Integer curve) {
        boolean valid() {
            return fieldId != null && fieldId > 0 && LivePreview.areaFits(left, top, width, height)
                    && font != null && color != null && color.matches("#[a-fA-F0-9]{6}") && within(size, 2, 15)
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
        if (json == null || json.length() > 16_384) throw invalid();
        try {
            var value = JSON.readValue(json, LivePreviewComposition.class);
            if (value == null) throw invalid();
            return value;
        } catch (JsonProcessingException error) {
            throw invalid();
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
    public LivePreviewComposition validated(Set<Long> fieldIds, Function<Long, String> catalogUrl) {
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
                    area -> area == null || !area.valid() || !fieldIds.contains(area.fieldId))) throw invalid();
            return new Face(name, face.imageId, url, List.copyOf(face.areas));
        }).toList());
    }

    public List<Face> visible(Set<Long> fieldIds) {
        if (faces == null || faces.size() > MAX_FACES) return List.of();
        return faces.stream()
                .filter(face -> face != null && face.name != null && !face.name.isBlank()
                        && LivePreview.validImageUrl(face.imageUrl) && face.areas != null && face.areas.size() <= MAX_AREAS)
                .map(face -> new Face(face.name, face.imageId, face.imageUrl, face.areas.stream()
                        .filter(area -> area != null && area.valid() && fieldIds.contains(area.fieldId)).toList()))
                .filter(face -> !face.areas.isEmpty()).toList();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("live.preview.composition.invalid");
    }
}
