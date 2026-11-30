package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.FieldType;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.stream.Collectors;

public final class TemporalFieldConfiguration {
    private TemporalFieldConfiguration() {}

    public static boolean isValid(FieldType type, String min, String max, String days, String zone) {
        if (type == null || !type.isTemporal()) return true;
        min = optional(min);
        max = optional(max);
        days = optional(days);
        zone = optional(zone);
        try {
            return validBound(type, min) && validBound(type, max)
                    && (min == null || max == null || min.compareTo(max) <= 0)
                    && (type == FieldType.TIME || days == null || days.matches("[1-7](\\s*,\\s*[1-7])*"))
                    && (type != FieldType.DATE_TIME || zone == null || ZoneId.getAvailableZoneIds().contains(zone));
        } catch (DateTimeException invalid) {
            return false;
        }
    }

    private static boolean validBound(FieldType type, String value) {
        if (value == null) return true;
        return switch (type) {
            case DATE -> value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") && LocalDate.parse(value).getYear() > 0;
            case TIME -> value.matches("[0-9]{2}:[0-9]{2}") && LocalTime.parse(value).toString().equals(value);
            case DATE_TIME -> value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}")
                    && LocalDateTime.parse(value).getYear() > 0;
            default -> false;
        };
    }

    static String optional(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    static String normalizeDays(String days) {
        String value = optional(days);
        return value == null ? null : Arrays.stream(value.split("\\s*,\\s*"))
                .distinct().sorted().collect(Collectors.joining(","));
    }
}
