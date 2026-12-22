package br.com.nuvemcustomfields.conversion;

import jakarta.persistence.Embeddable;
import java.net.URI;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Locale;
import java.util.regex.Pattern;

@Embeddable
record CampaignBanner(Instant startsAt, Instant endsAt, String linkUrl, String linkLabel,
                      Boolean countdown, String shippingCondition) {
    private static final Pattern FREE_SHIPPING = Pattern.compile(
            "\\b(?:frete|env[ií]o)\\s+(?:gr[áa]tis|gratuit[oa]|sem\\s+(?:custos?|cobrança)|sin\\s+cost[eo]s?)\\b",
            Pattern.UNICODE_CHARACTER_CLASS);

    static CampaignBanner from(String starts, String ends, String url, String label, boolean countdown,
                               String condition, CampaignCopy copy, ZoneId zone) {
        var start = toInstant(starts, zone);
        var end = toInstant(ends, zone);
        if (!start.isBefore(end)) {
            throw new CampaignCopy.Invalid("conversion.error.banner.window");
        }
        url = clean(url);
        label = clean(label);
        if ((url == null) != (label == null) || url != null && (!validLink(url) || label.length() > 60)) {
            throw new CampaignCopy.Invalid("conversion.error.banner.link");
        }
        condition = clean(condition);
        var visibleCopy = (copy.title() + " " + copy.message() + " " + label).toLowerCase(Locale.ROOT);
        if ((condition == null && FREE_SHIPPING.matcher(visibleCopy).find()) || (condition != null && condition.length() > 160)) {
            throw new CampaignCopy.Invalid("conversion.error.banner.shipping");
        }
        return new CampaignBanner(start, end, url, label, countdown, condition);
    }

    static boolean validLink(String url) {
        if (url.length() > 512) return false;
        try {
            var uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static Instant toInstant(String value, ZoneId zone) {
        try {
            var time = LocalDateTime.parse(value == null ? "" : value);
            var offsets = zone.getRules().getValidOffsets(time);
            if (offsets.size() == 1 && time.getYear() >= 2000 && time.getYear() < 2100
                    && time.getSecond() == 0 && time.getNano() == 0) {
                return time.toInstant(offsets.getFirst());
            }
        } catch (DateTimeException invalid) {
            // Invalid local times share the same validation message.
        }
        throw new CampaignCopy.Invalid("conversion.error.banner.window");
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    boolean activeAt(Instant now) {
        return !now.isBefore(startsAt) && now.isBefore(endsAt);
    }
}
