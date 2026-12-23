package br.com.nuvemcustomfields.cashback;

import br.com.nuvemcustomfields.cashback.CashbackOAuth.Installation;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CashbackCustomization {
    private static final String DEFAULT_COLOR = "#1B5E45";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([a-z_]+)\\}\\}");
    private static final String ACTIVE = """
            FROM cashback_installations i
            WHERE i.client_id = ? AND i.store_id = ? AND i.generation = ? AND i.revoked_at IS NULL
            """;
    private final JdbcTemplate db;

    CashbackCustomization(JdbcTemplate db) {
        this.db = db;
    }

    @Transactional(readOnly = true, timeout = 3)
    public Preferences load(Installation scope) {
        return new Preferences(colorFor(db, scope), db.query("""
                SELECT p.event_type, p.language, p.selected, p.subject, p.body
                FROM cashback_notification_preferences p
                JOIN cashback_installations i ON i.client_id = p.client_id AND i.store_id = p.store_id
                    AND i.generation = p.generation AND i.revoked_at IS NULL
                WHERE p.client_id = ? AND p.store_id = ? AND p.generation = ?
                """, (row, index) -> new Template(Trigger.valueOf(row.getString("event_type")),
                row.getString("language"), row.getBoolean("selected"), row.getString("subject"), row.getString("body")),
                scope.clientId(), scope.storeId(), scope.generation()));
    }

    // Reads the color for an already verified checkout installation.
    static String colorFor(JdbcTemplate db, Installation scope) {
        return db.queryForList("""
                SELECT a.color FROM cashback_widget_appearance a
                JOIN cashback_installations i ON i.client_id = a.client_id AND i.store_id = a.store_id
                    AND i.generation = a.generation AND i.revoked_at IS NULL
                WHERE a.client_id = ? AND a.store_id = ? AND a.generation = ?
                """, String.class, scope.clientId(), scope.storeId(), scope.generation()).stream()
                .findFirst().orElse(DEFAULT_COLOR);
    }

    @Transactional(timeout = 3)
    public void saveColor(Installation scope, String color) {
        String value = normalizeColor(color);
        lock(scope);
        db.update("""
                INSERT INTO cashback_widget_appearance (client_id, store_id, generation, color)
                VALUES (?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE color = ?
                """, scope.clientId(), scope.storeId(), scope.generation(), value, value);
    }

    @Transactional(timeout = 3)
    public void saveTemplate(Installation scope, Template template) {
        lock(scope);
        db.update("""
                INSERT INTO cashback_notification_preferences
                    (client_id, store_id, generation, event_type, language, selected, subject, body)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE selected = ?, subject = ?, body = ?
                """, scope.clientId(), scope.storeId(), scope.generation(), template.trigger().name(), template.language(),
                template.selected(), template.subject(), template.body(), template.selected(), template.subject(), template.body());
    }

    private void lock(Installation scope) {
        if (db.queryForList("SELECT i.generation " + ACTIVE + " FOR UPDATE", Long.class,
                scope.clientId(), scope.storeId(), scope.generation()).isEmpty()) {
            throw new SecurityException();
        }
    }

    static String normalizeColor(String color) {
        if (color == null || !color.matches("#[0-9a-fA-F]{6}")) {
            throw new IllegalArgumentException("Cor de Cashback inválida");
        }
        return color.toUpperCase(Locale.ROOT);
    }

    public enum Trigger {
        PENDING(Set.of("saldo", "moeda", "data_liberacao")),
        AVAILABLE(Set.of("saldo", "moeda", "data_vencimento")),
        EXPIRING(Set.of("saldo", "moeda", "data_vencimento"));

        private final Set<String> variables;

        Trigger(Set<String> variables) {
            this.variables = variables;
        }

        public List<String> placeholders() {
            return variables.stream().sorted().map(name -> "{{" + name + "}}").toList();
        }
    }

    record Template(Trigger trigger, String language, boolean selected, String subject, String body) {
        Template {
            if (trigger == null || !("pt".equals(language) || "es".equals(language))) {
                throw new IllegalArgumentException("Gatilho ou idioma inválido");
            }
            subject = validate(trigger, subject, 160, true);
            body = validate(trigger, body, 2000, false);
        }

        private static String validate(Trigger trigger, String value, int maximum, boolean singleLine) {
            if (value == null || value.isBlank() || value.length() > maximum
                    || (singleLine && value.codePoints().anyMatch(c -> Character.isISOControl(c)
                        || c == 0x2028 || c == 0x2029))) {
                throw new IllegalArgumentException("Texto de notificação inválido");
            }
            var matcher = PLACEHOLDER.matcher(value);
            while (matcher.find()) {
                if (!trigger.variables.contains(matcher.group(1))) {
                    throw new IllegalArgumentException("Variável de notificação inválida");
                }
            }
            String text = PLACEHOLDER.matcher(value).replaceAll("");
            if (text.indexOf('{') >= 0 || text.indexOf('}') >= 0) {
                throw new IllegalArgumentException("Sintaxe de variável inválida");
            }
            return value.strip();
        }

        String render(String text, Map<String, String> values) {
            return PLACEHOLDER.matcher(text).replaceAll(match -> Matcher.quoteReplacement(values.get(match.group(1))));
        }
    }

    record Preferences(String color, List<Template> templates) {
        public Template find(Trigger trigger, String language) {
            return templates.stream().filter(t -> t.trigger() == trigger && t.language().equals(language))
                    .findFirst().orElse(null);
        }

        public List<Trigger> triggers() {
            return List.of(Trigger.values());
        }
    }
}
