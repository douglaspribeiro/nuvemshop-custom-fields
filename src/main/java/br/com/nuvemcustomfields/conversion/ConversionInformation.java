package br.com.nuvemcustomfields.conversion;

import br.com.nuvemcustomfields.conversion.InformationContent.Kind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Profile("local-homolog & !prod & !production")
@ConditionalOnProperty(name = "local.homologation.enabled", havingValue = "true")
class ConversionInformation {
    private static final String SELECT = """
            SELECT kind, revision, draft_title, draft_body, draft_url, draft_benefit,
                   published_title, published_body, published_url, enabled
            FROM conversion_information_components
            WHERE installation_id = ? AND product_id = ?
            """;

    private final ConversionCampaigns campaigns;
    private final JdbcTemplate jdbc;

    ConversionInformation(ConversionCampaigns campaigns, JdbcTemplate jdbc) {
        this.campaigns = campaigns;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Page page(ConversionSession session, long productId) {
        var owner = campaigns.requireOwner(session, false);
        requireProduct(session, productId);
        var records = new EnumMap<Kind, Component>(Kind.class);
        jdbc.query(SELECT, (rs, row) -> map(rs), session.installationId(), productId)
                .forEach(record -> records.put(record.kind(), record));
        var active = campaigns.pilotPlan(session).allowsAccess();
        return new Page(owner, Arrays.stream(Kind.values())
                .map(kind -> records.getOrDefault(kind, Component.empty(kind))).toList(), active);
    }

    @Transactional
    public void save(ConversionSession session, long productId, Kind kind, long revision, InformationContent content) {
        campaigns.requireOwner(session, true);
        requireProduct(session, productId);
        var row = current(session, productId, kind, revision);
        var draft = InformationContent.validated(kind, content);
        if (row.revision() == 0) {
            jdbc.update("""
                    INSERT INTO conversion_information_components
                    (installation_id, product_id, kind, revision, draft_title, draft_body, draft_url, draft_benefit)
                    VALUES (?, ?, ?, 1, ?, ?, ?, ?)
                    """, session.installationId(), productId, kind.name(), draft.title(), draft.body(), draft.url(), draft.benefit());
        } else {
            jdbc.update("""
                    UPDATE conversion_information_components
                    SET revision = revision + 1, draft_title = ?, draft_body = ?, draft_url = ?, draft_benefit = ?
                    WHERE installation_id = ? AND product_id = ? AND kind = ?
                    """, draft.title(), draft.body(), draft.url(), draft.benefit(), session.installationId(), productId, kind.name());
        }
    }

    @Transactional
    public void change(ConversionSession session, long productId, Kind kind, long revision, boolean publish) {
        campaigns.requireOwner(session, true);
        requireProduct(session, productId);
        var row = current(session, productId, kind, revision);
        if (row.revision() == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (publish) {
            if (kind.capture()) throw new CampaignCopy.Invalid("conversion.info.capture.wait");
            if (!campaigns.pilotPlan(session).allowsAccess()) {
                throw new CampaignCopy.Invalid("conversion.pilot.accessEnded");
            }
            InformationContent.validated(kind, row.draft());
            jdbc.update("""
                    UPDATE conversion_information_components
                    SET revision = revision + 1, published_title = draft_title, published_body = draft_body,
                        published_url = draft_url, enabled = TRUE
                    WHERE installation_id = ? AND product_id = ? AND kind = ?
                    """, session.installationId(), productId, kind.name());
        } else if (row.enabled()) {
            jdbc.update("""
                    UPDATE conversion_information_components SET revision = revision + 1, enabled = FALSE
                    WHERE installation_id = ? AND product_id = ? AND kind = ?
                    """, session.installationId(), productId, kind.name());
        }
    }

    private Component current(ConversionSession session, long productId, Kind kind, long revision) {
        var row = jdbc.query(SELECT + " AND kind = ?", (rs, index) -> map(rs),
                        session.installationId(), productId, kind.name()).stream()
                .findFirst().orElseGet(() -> Component.empty(kind));
        if (revision != row.revision()) throw new CampaignCopy.Invalid("conversion.error.stale");
        return row;
    }

    private static void requireProduct(ConversionSession session, long productId) {
        if (ConversionFixture.forStore(session.storeId()).offer(productId) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private static Component map(ResultSet rs) throws SQLException {
        var kind = Kind.valueOf(rs.getString("kind"));
        var draft = new InformationContent(rs.getString("draft_title"), rs.getString("draft_body"),
                rs.getString("draft_url"), rs.getString("draft_benefit"));
        var title = rs.getString("published_title");
        var published = title == null ? null
                : new InformationContent(title, rs.getString("published_body"), rs.getString("published_url"), null);
        return new Component(kind, rs.getLong("revision"), draft, published, rs.getBoolean("enabled"));
    }

    record Page(ConversionCampaigns.Owner owner, List<Component> components, boolean access) {}

    record Component(Kind kind, long revision, InformationContent draft, InformationContent published, boolean enabled) {
        static Component empty(Kind kind) { return new Component(kind, 0, InformationContent.EMPTY, null, false); }
        public boolean configured() { return revision > 0; }
        public boolean pending() { return enabled && !draft.equals(published); }
        public boolean visible() {
            return !kind.capture() && enabled && published != null
                    && (kind != Kind.REVIEW || published.hasValidSource());
        }
    }
}
