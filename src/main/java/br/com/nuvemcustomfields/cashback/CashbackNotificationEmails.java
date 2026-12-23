package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackCustomization.Template;
import br.com.nuvemcustomfields.cashback.CashbackCustomization.Trigger;
import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.i18n.StoreLocale;
import br.com.nuvemcustomfields.repository.StoreRepository;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Currency;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CashbackNotificationEmails {
    private final JdbcTemplate db;
    private final StoreRepository stores;

    CashbackNotificationEmails(JdbcTemplate db, StoreRepository stores) {
        this.db = db;
        this.stores = stores;
    }

    // The caller owns event timing, retries, and delivery. Preparation has no side effects.
    @Transactional(readOnly = true, timeout = 3)
    public Optional<Message> prepare(Installation scope, long orderId, Trigger trigger, Instant at) {
        return stores.findActiveByStoreId(scope.storeId())
                .map(Store::getStoreCountryCode)
                .filter(country -> country.strip().matches("[A-Za-z]{2}"))
                .flatMap(country -> prepareForMarket(scope, orderId, trigger, at, marketLocale(country)));
    }

    private Optional<Message> prepareForMarket(Installation scope, long orderId, Trigger trigger, Instant at,
                                               Locale locale) {
        LocalDateTime now = LocalDateTime.ofInstant(at, ZoneOffset.UTC);
        return db.query("""
                SELECT c.customer_email, c.currency, c.remaining_amount, c.available_at, c.expires_at, p.subject, p.body
                FROM cashback_credits c
                JOIN cashback_installations i ON i.client_id = c.client_id AND i.store_id = c.store_id
                    AND i.generation = c.generation AND i.revoked_at IS NULL
                JOIN cashback_notification_preferences p ON p.client_id = c.client_id AND p.store_id = c.store_id
                    AND p.generation = c.generation
                WHERE c.client_id = ? AND c.store_id = ? AND c.generation = ? AND c.order_id = ?
                    AND p.event_type = ? AND p.language = ? AND p.selected = TRUE
                    AND c.state = ? AND c.remaining_amount > 0 AND c.expires_at > ?
                """, (row, index) -> new CreditMessage(row.getString("customer_email"), row.getString("currency"),
                row.getBigDecimal("remaining_amount"), row.getObject("available_at", LocalDateTime.class),
                row.getObject("expires_at", LocalDateTime.class),
                new Template(trigger, locale.getLanguage(), true, row.getString("subject"), row.getString("body"))),
                scope.clientId(), scope.storeId(), scope.generation(), orderId, trigger.name(), locale.getLanguage(),
                trigger == Trigger.PENDING ? "PENDING" : "AVAILABLE", now).stream().findFirst()
                .filter(credit -> trigger != Trigger.PENDING || now.isBefore(credit.availableAt()))
                .filter(credit -> isMailbox(credit.recipient()))
                .map(credit -> credit.render(locale));
    }

    private static Locale marketLocale(String country) {
        String region = country.strip().toUpperCase(Locale.ROOT);
        Locale language = StoreLocale.forCountry(region);
        return "es".equals(language.getLanguage()) ? Locale.of("es", region) : language;
    }

    private static boolean isMailbox(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            var address = new InternetAddress(value, true);
            address.validate();
            return !address.isGroup() && value.equals(address.getAddress());
        } catch (AddressException invalid) {
            return false;
        }
    }

    private record CreditMessage(String recipient, String currency, BigDecimal amount, LocalDateTime availableAt,
                                 LocalDateTime expiresAt, Template template) {
        private Message render(Locale locale) {
            NumberFormat number = NumberFormat.getNumberInstance(locale);
            int fractionDigits = Math.max(0, Currency.getInstance(currency).getDefaultFractionDigits());
            number.setMinimumFractionDigits(fractionDigits);
            number.setMaximumFractionDigits(Math.max(fractionDigits, amount.stripTrailingZeros().scale()));
            DateTimeFormatter time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale);
            Map<String, String> values = Map.of(
                    "moeda", currency,
                    "saldo", number.format(amount),
                    "data_liberacao", time.format(availableAt) + " UTC",
                    "data_vencimento", time.format(expiresAt) + " UTC");
            return new Message(recipient, template.render(template.subject(), values),
                    template.render(template.body(), values));
        }
    }

    public record Message(String recipient, String subject, String text) {
        @Override
        public String toString() {
            return "CashbackNotificationEmails.Message";
        }
    }
}
