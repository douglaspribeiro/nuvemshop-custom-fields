package br.com.nuvemcustomfields.conversion;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

record InformationContent(String title, String body, String url, String benefit) {
    private static final Pattern MEASUREMENT = Pattern.compile("[0-9]{1,3}(?:[.,][0-9]{1,2})?");
    static final InformationContent EMPTY = new InformationContent("", "", null, null);

    enum Kind {
        BADGE, POLICY, FAQ, SIZE, REVIEW, COUPON, WHEEL;

        public String key() { return name().toLowerCase(Locale.ROOT); }
        public boolean needsUrl() { return this != FAQ && this != SIZE; }
        public boolean capture() { return this == COUPON || this == WHEEL; }
        public boolean needsTitle() { return this != REVIEW; }
        public boolean needsBody() { return this != REVIEW; }
    }

    static InformationContent validated(Kind kind, InformationContent input) {
        var title = kind.needsTitle() ? clean(input.title()) : "";
        var body = kind.needsBody() ? clean(input.body()).replace("\r\n", "\n") : "";
        var url = kind.needsUrl() ? clean(input.url()) : null;
        var benefit = kind.capture() ? clean(input.benefit()) : null;
        if (kind.needsTitle() && title.isEmpty() || title.length() > 80 || body.length() > 2000
                || kind.needsBody() && body.isEmpty()) {
            throw new CampaignCopy.Invalid("conversion.info.error.content");
        }
        if (kind.needsUrl() && !CampaignBanner.validLink(url)) {
            throw new CampaignCopy.Invalid("conversion.info.error.url");
        }
        if (kind.capture() && (benefit.isEmpty() || benefit.length() > 240)) {
            throw new CampaignCopy.Invalid("conversion.info.error.benefit");
        }

        var content = new InformationContent(title, body, url, benefit);
        if (kind == Kind.FAQ || kind == Kind.SIZE) {
            var rows = content.rows();
            int columns = kind == Kind.FAQ ? 2 : 3;
            var labels = new HashSet<String>();
            if (rows.isEmpty() || rows.size() > 12) throw invalidRows(kind);
            for (var row : rows) {
                if (row.size() != columns || row.stream().anyMatch(String::isBlank)
                        || !labels.add(row.getFirst().toLowerCase(Locale.ROOT))) {
                    throw invalidRows(kind);
                }
                if (kind == Kind.SIZE && row.stream().skip(1).anyMatch(value -> !validMeasurement(value))) {
                    throw invalidRows(kind);
                }
            }
        }
        return content;
    }

    public List<List<String>> rows() {
        return body.lines().filter(line -> !line.isBlank())
                .map(line -> Arrays.stream(line.split("\\|", -1)).map(String::strip).toList()).toList();
    }

    public boolean hasValidSource() {
        return url != null && CampaignBanner.validLink(url);
    }

    private static boolean validMeasurement(String value) {
        return MEASUREMENT.matcher(value).matches() && new BigDecimal(value.replace(',', '.')).signum() > 0;
    }

    private static CampaignCopy.Invalid invalidRows(Kind kind) {
        return new CampaignCopy.Invalid("conversion.info.error." + kind.key());
    }

    private static String clean(String value) {
        return value == null ? "" : value.strip();
    }
}
