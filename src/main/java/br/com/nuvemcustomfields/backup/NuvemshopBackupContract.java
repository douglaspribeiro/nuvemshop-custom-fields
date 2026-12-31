package br.com.nuvemcustomfields.backup;

import java.util.Optional;
import java.util.Set;

import static br.com.nuvemcustomfields.backup.BackupPlatform.Action;
import static br.com.nuvemcustomfields.backup.BackupPlatform.Entity;

/** Documented API surface. Effective market, scopes and atomic writes require separate evidence. */
public enum NuvemshopBackupContract {
    CATEGORY("/categories", "products", Set.of("name", "description", "handle"),
            Set.of("parent")),
    CATEGORY_IMAGE(null, "products", Set.of(), Set.of("category")),
    PRODUCT("/products", "products", Set.of("name", "description", "handle", "published"), Set.of("categories")),
    VARIANT("/products/{product_id}/variants", "products", Set.of("sku", "values", "price", "stock"),
            Set.of("product", "image")),
    PRODUCT_IMAGE("/products/{product_id}/images", "products", Set.of("position", "alt"), Set.of("product")),
    PAGE("/pages", "content", Set.of("name", "content", "handle"), Set.of()),
    COUPON("/coupons", "coupons", Set.of("code", "type", "value", "start_date", "end_date",
            "max_uses", "valid", "min_price", "includes_shipping", "first_consumer_purchase",
            "combines_with_other_discounts", "only_cheapest_shipping"), Set.of("categories", "products")),
    NATIVE_FIELD(null, null, Set.of(), Set.of("owner"));

    public record Route(String method, String path) { }

    private final String collection;
    private final String scopeFamily;
    private final Set<String> fields;
    private final Set<String> links;

    NuvemshopBackupContract(String collection, String scopeFamily, Set<String> fields, Set<String> links) {
        this.collection = collection;
        this.scopeFamily = scopeFamily;
        this.fields = fields;
        this.links = links;
    }

    public static NuvemshopBackupContract forEntity(Entity entity) {
        return valueOf(entity.name());
    }

    public Optional<Route> route(Action action) {
        if (collection == null) {
            return Optional.empty();
        }
        return Optional.of(switch (action) {
            case READ -> new Route("GET", collection);
            case UPDATE -> new Route("PUT", collection + "/{id}");
            case RECREATE -> new Route("POST", collection);
        });
    }

    public Optional<String> candidateScope(Action action) {
        return Optional.ofNullable(scopeFamily).map(scope -> (action == Action.READ ? "read_" : "write_") + scope);
    }

    public Set<String> modeledFields() {
        return fields;
    }

    public Set<String> modeledLinks() {
        return links;
    }

    public BackupPlatform.Capability documentedCapability(Action action, Set<String> grantedScopes) {
        boolean supported = route(action).isPresent() && candidateScope(action).filter(grantedScopes::contains).isPresent();
        // The documented API offers no CAS/ETag precondition, so writes are BEST_EFFORT
        // (merchant decision of 2026-12-31) and still require a recorded acceptance
        // plus the restore flag before anything is written.
        BackupPlatform.WriteMode mode = !supported || action == Action.READ
                ? BackupPlatform.WriteMode.NONE : BackupPlatform.WriteMode.BEST_EFFORT;
        return new BackupPlatform.Capability(supported, mode, fields, links, this == PRODUCT_IMAGE);
    }
}
