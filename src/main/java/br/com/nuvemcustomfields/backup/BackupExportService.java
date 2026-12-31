package br.com.nuvemcustomfields.backup;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Downloadable copy (v1): ZIP with manifest.json, items.jsonl, deduplicated
 * media/{sha256}.{ext}, LEIA-ME with the honest coverage limits and signature.json
 * (SHA-256 per file + HMAC of the manifest), always encrypted with the merchant's
 * password. Import into a new store is v1.1 and intentionally has no endpoint here.
 * Export refuses without a configured signing key (fail-closed) and is audited with
 * ids/counts only. The archive is built in memory with a configured size cap.
 */
@Service
public class BackupExportService {

    private final BackupProperties properties;
    private final BackupSnapshotStore store;
    private final BackupObjectStorage storage;
    private final ObjectMapper json;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public BackupExportService(BackupProperties properties, BackupSnapshotStore store,
                               BackupObjectStorage storage, ObjectMapper json) {
        this(properties, store, storage, json, Clock.systemUTC());
    }

    BackupExportService(BackupProperties properties, BackupSnapshotStore store,
                        BackupObjectStorage storage, ObjectMapper json, Clock clock) {
        this.properties = properties;
        this.store = store;
        this.storage = storage;
        this.json = json;
        this.clock = clock;
    }

    public record Exported(String filename, byte[] encryptedBytes, long itemCount) { }

    public Exported export(long storeId, String snapshotId, char[] password) {
        BackupExportCrypto.requirePassword(password);
        if (!properties.export().configured()) {
            throw new IllegalStateException("backup export signing key is not configured");
        }
        if (!storage.configured()) {
            throw new IllegalStateException("backup storage is not configured");
        }
        var snapshot = store.snapshot(storeId, snapshotId)
                .filter(BackupSnapshotStore.Snapshot::restorable)
                .orElseThrow(() -> new IllegalArgumentException("snapshot unavailable for export"));
        List<BackupSnapshotStore.StoredItem> items = store.items(snapshotId);

        Map<String, byte[]> entries = new LinkedHashMap<>();
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("format", "nuvemcustomfields-backup");
        manifest.put("schemaVersion", 1);
        manifest.put("minReaderVersion", 1);
        manifest.put("snapshotId", snapshot.id());
        manifest.put("storeId", storeId);
        manifest.put("startedAt", String.valueOf(snapshot.startedAt()));
        manifest.put("finishedAt", String.valueOf(snapshot.finishedAt()));
        manifest.put("status", snapshot.status());
        manifest.put("coverageJson", snapshot.coverageJson());
        manifest.put("itemCount", items.size());
        manifest.put("limits", List.of(
                "categorias, produtos, variantes, fotos de produto, paginas e cupons",
                "foto de categoria e campo nativo nao tem rota na API e nao estao na copia",
                "pedidos, clientes, pagamentos, tema e frete nao estao na copia",
                "senha perdida torna o arquivo irrecuperavel, inclusive para o suporte"));
        byte[] manifestBytes = writeJsonBytes(manifest);
        entries.put("manifest.json", manifestBytes);

        StringBuilder jsonl = new StringBuilder();
        for (var item : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("entity", item.entity());
            row.put("id", item.externalId());
            row.put("revision", item.revision());
            row.put("url", item.url());
            row.put("fieldsJson", item.fieldsJson());
            row.put("linksJson", item.linksJson());
            row.put("mediaSha256", item.mediaSha256());
            row.put("mediaFilename", item.mediaFilename());
            jsonl.append(writeJson(row)).append('\n');
        }
        entries.put("items.jsonl", jsonl.toString().getBytes(StandardCharsets.UTF_8));
        entries.put("LEIA-ME.txt", readme().getBytes(StandardCharsets.UTF_8));

        List<String> seenMedia = new ArrayList<>();
        long total = entries.values().stream().mapToLong(bytes -> bytes.length).sum();
        for (var item : items) {
            if (item.mediaSha256() == null || seenMedia.contains(item.mediaSha256())) continue;
            seenMedia.add(item.mediaSha256());
            String key = store.mediaKey(storeId, item.mediaSha256()).orElseThrow(
                    () -> new IllegalStateException("backup media missing from index"));
            byte[] bytes = storage.get(key).orElseThrow(
                    () -> new IllegalStateException("backup media missing from bucket"));
            if (!NuvemshopBackupPlatform.sha256(bytes).equals(item.mediaSha256())) {
                throw new IllegalStateException("backup media integrity check failed");
            }
            total += bytes.length;
            if (total > properties.export().maxBytes()) {
                throw new IllegalStateException("backup export exceeds size limit");
            }
            entries.put("media/" + item.mediaSha256() + extension(item.mediaFilename()), bytes);
        }

        Map<String, Object> signature = new LinkedHashMap<>();
        Map<String, String> hashes = new LinkedHashMap<>();
        entries.forEach((name, bytes) -> hashes.put(name, NuvemshopBackupPlatform.sha256(bytes)));
        signature.put("sha256", hashes);
        signature.put("manifestHmacSha256", hmac(manifestBytes));
        entries.put("signature.json", writeJsonBytes(signature));

        byte[] zip = zip(entries);
        byte[] encrypted = BackupExportCrypto.encrypt(zip, password,
                properties.export().pbkdf2Iterations());
        store.audit(storeId, "EXPORT_DOWNLOADED", snapshotId, null, (long) items.size(),
                clock.instant());
        return new Exported("backup-loja-" + storeId + "-" + snapshot.id() + ".ncfbackup",
                encrypted, items.size());
    }

    private String hmac(byte[] manifestBytes) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.export().signingKey()
                    .getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(manifestBytes));
        } catch (Exception failure) {
            throw new IllegalStateException("backup export signing failed", failure);
        }
    }

    private static byte[] zip(Map<String, byte[]> entries) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(out)) {
                for (var entry : entries.entrySet()) {
                    zip.putNextEntry(new ZipEntry(entry.getKey()));
                    zip.write(entry.getValue());
                    zip.closeEntry();
                }
            }
            return out.toByteArray();
        } catch (Exception failure) {
            throw new IllegalStateException("backup export archive failed", failure);
        }
    }

    private static String extension(String filename) {
        if (filename == null) return "";
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) return "";
        String ext = filename.substring(dot).toLowerCase(java.util.Locale.ROOT);
        return ext.matches("\\.[a-z0-9]{1,8}") ? ext : "";
    }

    private static String readme() {
        return """
                Copia de seguranca da loja (NuvemCustomFields)
                ==============================================
                Este arquivo contem categorias, produtos, variantes, fotos de produto,
                paginas e cupons capturados da loja na data do manifesto.
                Nao contem pedidos, clientes, pagamentos, tema/codigo, frete/impostos,
                foto de categoria nem campos nativos (sem rota na API).
                A restauracao sobrescreve/recria itens selecionados e nao apaga itens
                criados depois da copia. Guarde a senha: sem ela o arquivo nao abre,
                nem pelo suporte.
                """;
    }

    private String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception failure) {
            throw new IllegalStateException("backup export json failed", failure);
        }
    }

    private byte[] writeJsonBytes(Object value) {
        return writeJson(value).getBytes(StandardCharsets.UTF_8);
    }
}
