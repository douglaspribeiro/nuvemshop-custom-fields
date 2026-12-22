package br.com.nuvemcustomfields.conversion;

import jakarta.persistence.Embeddable;
import java.util.Locale;
import java.util.regex.Pattern;

@Embeddable
record CampaignCopy(String title, String message, String background, String foreground) {
    private static final Pattern HEX = Pattern.compile("#[0-9a-fA-F]{6}");

    static CampaignCopy from(String title, String message, String background, String foreground) {
        var copy = new CampaignCopy(requiredText(title, 80, "conversion.error.title"),
                requiredText(message, 240, "conversion.error.message"), color(background), color(foreground));
        double light = luminance(copy.background());
        double dark = luminance(copy.foreground());
        if ((Math.max(light, dark) + .05) / (Math.min(light, dark) + .05) < 4.5) {
            throw new Invalid("conversion.error.contrast");
        }
        return copy;
    }

    private static String requiredText(String text, int max, String error) {
        String value = text == null ? "" : text.strip();
        if (value.isEmpty() || value.length() > max) {
            throw new Invalid(error);
        }
        return value;
    }

    private static String color(String value) {
        if (value == null || !HEX.matcher(value).matches()) {
            throw new Invalid("conversion.error.color");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static double luminance(String value) {
        return .2126 * linear(Integer.parseInt(value.substring(1, 3), 16))
                + .7152 * linear(Integer.parseInt(value.substring(3, 5), 16))
                + .0722 * linear(Integer.parseInt(value.substring(5, 7), 16));
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }

    static class Invalid extends IllegalArgumentException {
        Invalid(String messageKey) { super(messageKey); }
    }
}
