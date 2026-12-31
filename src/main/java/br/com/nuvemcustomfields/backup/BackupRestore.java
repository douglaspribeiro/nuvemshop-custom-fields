package br.com.nuvemcustomfields.backup;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static br.com.nuvemcustomfields.backup.BackupCapture.requireAccess;
import static br.com.nuvemcustomfields.backup.BackupPlatform.*;

public final class BackupRestore {
    public enum Status {
        READY, READY_BEST_EFFORT, COVERAGE_UNAVAILABLE, WAITING_FOR_LINK, CONFLICT, THROTTLED,
        UNCERTAIN, NEEDS_PREVIEW, VERIFYING, PARTIAL, COMPLETE
    }

    public record Preview(String operation, Status status, Action action, Item before, Item desired) { }
    public record Result(Status status, Ref original, Item observed, Instant retryAt) { }

    private static final class Attempt {
        final Preview preview;
        final Mutation mutation;
        Status status;
        Ref applied;
        Instant retryAt;
        Item observed;

        Attempt(Preview preview, Mutation mutation) {
            this.preview = preview;
            this.mutation = mutation;
            this.status = preview.status();
        }
    }

    private final BackupCapture.Manifest manifest;
    private final Clock clock;
    private final BestEffortAcceptance acceptance;
    private final Map<String, Attempt> attempts = new HashMap<>();
    private final Map<Ref, Ref> restored = new HashMap<>();
    private final Map<Ref, String> pending = new HashMap<>();

    public BackupRestore(BackupCapture.Manifest manifest, Clock clock) {
        this(manifest, clock, null);
    }

    /**
     * @param acceptance recorded merchant acceptance of the best-effort window; required
     *                   before any BEST_EFFORT write can become READY_BEST_EFFORT. An
     *                   acceptance for another installation is ignored (fail-closed).
     */
    public BackupRestore(BackupCapture.Manifest manifest, Clock clock, BestEffortAcceptance acceptance) {
        this.manifest = manifest;
        this.clock = clock;
        this.acceptance = acceptance != null
                && manifest.installation().equals(acceptance.installation()) ? acceptance : null;
    }

    public synchronized Preview preview(BackupPlatform platform, String operation, Ref ref) {
        requireAccess(manifest.installation(), platform);
        if (operation == null || operation.isBlank()) {
            throw new IllegalArgumentException("Missing restore operation ID");
        }
        Attempt prior = attempts.get(operation);
        if (prior != null) {
            if (!ref.equals(prior.preview.desired().ref())) {
                throw new IllegalArgumentException("Operation ID belongs to another item");
            }
            return prior.preview;
        }

        BackupCapture.Entry entry = manifest.items().get(ref);
        if (!manifest.restorable() || entry == null) {
            throw new IllegalArgumentException("Backup unavailable");
        }
        Item original = entry.item();
        if (pending.containsKey(ref) || restored.containsKey(ref)) {
            return new Preview(operation, Status.CONFLICT, null, null, original);
        }
        Map<String, List<Ref>> links = resolveLinks(platform, original);
        if (links == null) {
            return new Preview(operation, Status.WAITING_FOR_LINK, null, null, original);
        }
        Item desired = new Item(ref, original.revision(), original.url(), original.fields(), links, original.media());
        if (!platform.capability(ref.entity(), Action.READ).supported()) {
            return new Preview(operation, Status.COVERAGE_UNAVAILABLE, null, null, desired);
        }
        Target target = platform.inspect(desired);
        Action action = target.existing() == null ? Action.RECREATE : Action.UPDATE;
        if (!hasSafeTarget(target, desired)) {
            return new Preview(operation, Status.CONFLICT, action, null, desired);
        }
        if (!canWrite(platform, action, desired)) {
            return new Preview(operation, Status.COVERAGE_UNAVAILABLE, action, target.existing(), desired);
        }

        Status ready = platform.capability(ref.entity(), action).writeMode() == WriteMode.BEST_EFFORT
                ? Status.READY_BEST_EFFORT : Status.READY;
        Preview preview = new Preview(operation, ready, action, target.existing(), desired);
        attempts.put(operation, new Attempt(preview, new Mutation(
                new OperationId(manifest.installation(), manifest.id(), operation), action, desired, target)));
        pending.put(ref, operation);
        return preview;
    }

    public synchronized Result confirm(BackupPlatform platform, Preview confirmation) {
        requireAccess(manifest.installation(), platform);
        Attempt attempt = attempts.get(confirmation.operation());
        if (attempt == null || !attempt.preview.equals(confirmation)) {
            throw new IllegalArgumentException("Restore preview unavailable");
        }
        Ref ref = attempt.mutation.desired().ref();
        switch (attempt.status) {
            case READY, READY_BEST_EFFORT -> write(platform, attempt);
            case THROTTLED -> {
                if (!clock.instant().isBefore(attempt.retryAt)) {
                    write(platform, attempt);
                }
            }
            case UNCERTAIN -> reconcile(platform, attempt);
            case VERIFYING -> verify(platform, attempt);
            default -> { }
        }
        if (List.of(Status.COMPLETE, Status.NEEDS_PREVIEW).contains(attempt.status)) {
            pending.remove(ref, confirmation.operation());
        }
        return new Result(attempt.status, ref, attempt.observed, attempt.retryAt);
    }

    private void write(BackupPlatform platform, Attempt attempt) {
        Mutation mutation = attempt.mutation;
        attempt.retryAt = null;
        if (!canWrite(platform, mutation.action(), mutation.desired())
                || !mutation.expected().equals(platform.inspect(mutation.desired()))) {
            attempt.status = Status.NEEDS_PREVIEW;
            return;
        }

        requireAccess(manifest.installation(), platform);
        WriteResult result;
        try {
            result = platform.write(mutation);
        } catch (RuntimeException failure) {
            attempt.status = Status.UNCERTAIN;
            return;
        }
        switch (result.outcome()) {
            case APPLIED -> applied(platform, attempt, result.appliedRef());
            case REJECTED -> attempt.status = Status.NEEDS_PREVIEW;
            case THROTTLED -> {
                Duration delay = result.retryAfter();
                if (delay == null || delay.isNegative() || delay.isZero()) {
                    delay = Duration.ofSeconds(1);
                }
                attempt.retryAt = clock.instant().plus(delay);
                attempt.status = Status.THROTTLED;
            }
            case UNCERTAIN -> attempt.status = Status.UNCERTAIN;
        }
    }

    private void reconcile(BackupPlatform platform, Attempt attempt) {
        Reconciliation result;
        try {
            result = platform.reconcile(attempt.mutation);
        } catch (RuntimeException failure) {
            return;
        }
        switch (result.effect()) {
            case APPLIED -> applied(platform, attempt, result.appliedRef());
            case NO_EFFECT -> attempt.status = Status.NEEDS_PREVIEW;
            case UNKNOWN -> { }
        }
    }

    private void applied(BackupPlatform platform, Attempt attempt, Ref applied) {
        Ref expected = attempt.mutation.expected().existing() == null ? null
                : attempt.mutation.expected().existing().ref();
        if (applied == null || applied.entity() != attempt.mutation.desired().ref().entity()
                || (expected != null && !expected.equals(applied))) {
            attempt.status = Status.UNCERTAIN;
            return;
        }
        attempt.applied = applied;
        attempt.status = Status.VERIFYING;
        verify(platform, attempt);
    }

    private void verify(BackupPlatform platform, Attempt attempt) {
        requireAccess(manifest.installation(), platform);
        try {
            attempt.observed = platform.read(attempt.applied).orElse(null);
        } catch (RuntimeException failure) {
            return;
        }
        Item actual = attempt.observed;
        if (actual == null) {
            return;
        }
        Item desired = attempt.mutation.desired();
        if (attempt.applied.equals(actual.ref()) && actual.fields().entrySet().containsAll(desired.fields().entrySet())
                && actual.links().entrySet().containsAll(desired.links().entrySet())
                && (desired.media() == null || (actual.media() != null && java.util.Arrays.equals(desired.media().bytes(), actual.media().bytes())))) {
            restored.put(desired.ref(), actual.ref());
            attempt.status = Status.COMPLETE;
        } else {
            attempt.status = Status.PARTIAL;
        }
    }

    private Map<String, List<Ref>> resolveLinks(BackupPlatform platform, Item original) {
        Map<String, List<Ref>> links = new LinkedHashMap<>();
        for (Map.Entry<String, List<Ref>> link : original.links().entrySet()) {
            List<Ref> resolved = new ArrayList<>();
            for (Ref ref : link.getValue()) {
                if (pending.containsKey(ref)) {
                    return null;
                }
                Ref destination = restored.getOrDefault(ref, ref);
                if (platform.read(destination).filter(item -> destination.equals(item.ref())).isEmpty()) {
                    return null;
                }
                resolved.add(destination);
            }
            links.put(link.getKey(), List.copyOf(resolved));
        }
        return links;
    }

    private boolean hasSafeTarget(Target target, Item desired) {
        Guard guard = target.guard();
        if (guard == null || !guard.keyConflicts().isEmpty()) {
            return false;
        }
        Item existing = target.existing();
        if (existing != null && (existing.revision() == null || existing.revision().isBlank())) {
            return false;
        }
        return desired.links().values().stream().flatMap(List::stream)
                .allMatch(ref -> !guard.linkRevisions().getOrDefault(ref, "").isBlank());
    }

    private boolean canWrite(BackupPlatform platform, Action action, Item desired) {
        Capability capability = platform.capability(desired.ref().entity(), action);
        boolean image = desired.ref().entity() == Entity.PRODUCT_IMAGE
                || desired.ref().entity() == Entity.CATEGORY_IMAGE;
        boolean modeAllowed = capability.writeMode() == WriteMode.GUARDED
                || (capability.writeMode() == WriteMode.BEST_EFFORT && acceptance != null);
        return capability.supported() && modeAllowed && capability.covers(desired)
                && (!image || desired.media() != null);
    }
}
