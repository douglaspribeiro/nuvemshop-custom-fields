package br.com.nuvemcustomfields.cashback;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * Dedicated SES SMTP settings for buyer cashback e-mail (etapa 2c).
 *
 * <p>Deliberately separate from {@code notifications.ses} (store admin /
 * winback / activation): buyer mail must not share the store sender identity,
 * its history table or its anti-duplicate guard. Everything is off and empty
 * by default; no credential is bundled and enabling the transport with an
 * incomplete configuration fails fast instead of sending half-configured.
 */
@ConfigurationProperties(prefix = "cashback.notifications.ses")
public record CashbackNotificationSesProperties(boolean enabled, String host, int port, String username,
        String password, String configurationSet, String publicOrigin,
        int connectionTimeoutMs, int readTimeoutMs, int writeTimeoutMs) {

    public CashbackNotificationSesProperties {
        host = blankToNull(host);
        username = blankToNull(username);
        password = blankToNull(password);
        configurationSet = blankToNull(configurationSet);
        publicOrigin = blankToNull(publicOrigin);
        if (publicOrigin != null) {
            publicOrigin = publicOrigin.replaceAll("/+$", "");
        }
        if (connectionTimeoutMs <= 0) connectionTimeoutMs = 5_000;
        if (readTimeoutMs <= 0) readTimeoutMs = 10_000;
        if (writeTimeoutMs <= 0) writeTimeoutMs = 10_000;
    }

    /** True only when every value needed for a bounded, attributable send is present. */
    public boolean configured() {
        return StringUtils.hasText(host) && port > 0 && port <= 65_535
                && StringUtils.hasText(username) && StringUtils.hasText(password)
                && configurationSet != null && configurationSet.matches("[A-Za-z0-9_-]{1,64}")
                && httpsOrigin(publicOrigin);
    }

    static boolean httpsOrigin(String value) {
        if (value == null) {
            return false;
        }
        try {
            var uri = URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                    && (uri.getPath() == null || uri.getPath().isEmpty() || "/".equals(uri.getPath()));
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static String blankToNull(String value) {
        return StringUtils.hasText(value) ? value.strip() : null;
    }

    @Override
    public String toString() {
        return "CashbackNotificationSesProperties[enabled=" + enabled + ", configured=" + configured() + "]";
    }
}
