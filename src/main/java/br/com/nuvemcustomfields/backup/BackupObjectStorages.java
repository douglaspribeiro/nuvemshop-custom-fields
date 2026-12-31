package br.com.nuvemcustomfields.backup;

import com.oracle.bmc.auth.ConfigFileAuthenticationDetailsProvider;
import com.oracle.bmc.auth.InstancePrincipalsAuthenticationDetailsProvider;
import com.oracle.bmc.model.BmcException;
import com.oracle.bmc.objectstorage.ObjectStorage;
import com.oracle.bmc.objectstorage.ObjectStorageClient;
import com.oracle.bmc.objectstorage.model.Bucket;
import com.oracle.bmc.objectstorage.requests.DeleteObjectRequest;
import com.oracle.bmc.objectstorage.requests.GetBucketRequest;
import com.oracle.bmc.objectstorage.requests.GetObjectRequest;
import com.oracle.bmc.objectstorage.requests.HeadObjectRequest;
import com.oracle.bmc.objectstorage.requests.PutObjectRequest;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Storage implementations selected by {@code backup.storage.provider}. Default NONE:
 * no client is built, no credential is read and every operation refuses. S3/OCI clients
 * are only constructed when a bucket is explicitly configured, and bucket privacy is
 * verified once before the first write (same posture as buyer uploads).
 */
@Component
public class BackupObjectStorages implements BackupObjectStorage {

    private final BackupProperties.Storage config;
    private final Map<String, byte[]> memory = new ConcurrentHashMap<>();
    private volatile S3Client s3;
    private volatile ObjectStorage oci;
    private volatile boolean privacyVerified;

    @org.springframework.beans.factory.annotation.Autowired
    public BackupObjectStorages(BackupProperties properties) {
        this.config = properties.storage();
    }

    BackupObjectStorages(BackupProperties.Storage config) {
        this.config = config;
    }

    @Override
    public boolean configured() {
        return config.configured();
    }

    @Override
    public String describe() {
        return config.provider() + (config.bucket().isBlank() ? "" : ":" + config.bucket())
                + "/" + config.prefix();
    }

    @Override
    public boolean putIfAbsent(String key, byte[] bytes, String contentType) {
        requireConfigured();
        return switch (config.provider()) {
            case MEMORY -> memory.putIfAbsent(key, bytes.clone()) == null;
            case S3 -> {
                if (exists(key)) yield false;
                verifyPrivacyOnce();
                s3().putObject(r -> r.bucket(config.bucket()).key(key).contentType(contentType)
                        .cacheControl("no-store").serverSideEncryption("AES256"),
                        RequestBody.fromBytes(bytes));
                yield true;
            }
            case OCI -> {
                if (exists(key)) yield false;
                verifyPrivacyOnce();
                oci().putObject(PutObjectRequest.builder().namespaceName(config.namespace())
                        .bucketName(config.bucket()).objectName(key).contentType(contentType)
                        .cacheControl("no-store").contentLength((long) bytes.length)
                        .putObjectBody(new ByteArrayInputStream(bytes)).build());
                yield true;
            }
            case NONE -> throw new IllegalStateException("backup storage is not configured");
        };
    }

    @Override
    public Optional<byte[]> get(String key) {
        requireConfigured();
        return switch (config.provider()) {
            case MEMORY -> Optional.ofNullable(memory.get(key)).map(byte[]::clone);
            case S3 -> {
                try (var in = s3().getObject(r -> r.bucket(config.bucket()).key(key))) {
                    yield Optional.of(in.readAllBytes());
                } catch (NoSuchKeyException missing) {
                    yield Optional.empty();
                } catch (IOException failure) {
                    throw new IllegalStateException("backup object read failed", failure);
                }
            }
            case OCI -> {
                try (var in = oci().getObject(GetObjectRequest.builder()
                        .namespaceName(config.namespace()).bucketName(config.bucket())
                        .objectName(key).build()).getInputStream()) {
                    yield Optional.of(in.readAllBytes());
                } catch (BmcException failure) {
                    if (failure.getStatusCode() == 404) yield Optional.empty();
                    throw failure;
                } catch (IOException failure) {
                    throw new IllegalStateException("backup object read failed", failure);
                }
            }
            case NONE -> throw new IllegalStateException("backup storage is not configured");
        };
    }

    @Override
    public boolean exists(String key) {
        requireConfigured();
        return switch (config.provider()) {
            case MEMORY -> memory.containsKey(key);
            case S3 -> {
                try {
                    s3().headObject(r -> r.bucket(config.bucket()).key(key));
                    yield true;
                } catch (S3Exception failure) {
                    if (failure.statusCode() == 404) yield false;
                    throw failure;
                }
            }
            case OCI -> {
                try {
                    oci().headObject(HeadObjectRequest.builder().namespaceName(config.namespace())
                            .bucketName(config.bucket()).objectName(key).build());
                    yield true;
                } catch (BmcException failure) {
                    if (failure.getStatusCode() == 404) yield false;
                    throw failure;
                }
            }
            case NONE -> throw new IllegalStateException("backup storage is not configured");
        };
    }

    @Override
    public void delete(String key) {
        requireConfigured();
        switch (config.provider()) {
            case MEMORY -> memory.remove(key);
            case S3 -> s3().deleteObject(r -> r.bucket(config.bucket()).key(key));
            case OCI -> {
                try {
                    oci().deleteObject(DeleteObjectRequest.builder().namespaceName(config.namespace())
                            .bucketName(config.bucket()).objectName(key).build());
                } catch (BmcException failure) {
                    if (failure.getStatusCode() != 404) throw failure;
                }
            }
            case NONE -> throw new IllegalStateException("backup storage is not configured");
        }
    }

    private void requireConfigured() {
        if (!configured()) {
            throw new IllegalStateException("backup storage is not configured (provider="
                    + config.provider() + ")");
        }
    }

    private void verifyPrivacyOnce() {
        if (privacyVerified) return;
        synchronized (this) {
            if (privacyVerified) return;
            if (config.provider() == BackupProperties.StorageProvider.S3) {
                var block = s3().getPublicAccessBlock(r -> r.bucket(config.bucket()))
                        .publicAccessBlockConfiguration();
                if (!Boolean.TRUE.equals(block.blockPublicAcls())
                        || !Boolean.TRUE.equals(block.ignorePublicAcls())
                        || !Boolean.TRUE.equals(block.blockPublicPolicy())
                        || !Boolean.TRUE.equals(block.restrictPublicBuckets())) {
                    throw new IllegalStateException("backup bucket is not private");
                }
            } else if (config.provider() == BackupProperties.StorageProvider.OCI) {
                var details = oci().getBucket(GetBucketRequest.builder()
                        .namespaceName(config.namespace()).bucketName(config.bucket()).build()).getBucket();
                if (details.getPublicAccessType() != Bucket.PublicAccessType.NoPublicAccess) {
                    throw new IllegalStateException("backup bucket is not private");
                }
            }
            privacyVerified = true;
        }
    }

    private S3Client s3() {
        if (s3 == null) {
            synchronized (this) {
                if (s3 == null) {
                    s3 = S3Client.builder().region(Region.of(config.region()))
                            .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(60))
                                    .apiCallAttemptTimeout(Duration.ofSeconds(25)))
                            .build();
                }
            }
        }
        return s3;
    }

    private ObjectStorage oci() {
        if (oci == null) {
            synchronized (this) {
                if (oci == null) {
                    try {
                        var builder = ObjectStorageClient.builder().region(config.region());
                        oci = switch (config.auth()) {
                            case "CONFIG_FILE" -> builder.build(
                                    new ConfigFileAuthenticationDetailsProvider(
                                            config.configFile(), config.profile()));
                            case "INSTANCE_PRINCIPAL" -> builder.build(
                                    InstancePrincipalsAuthenticationDetailsProvider.builder().build());
                            default -> throw new IllegalArgumentException(
                                    "Invalid backup.storage.auth: " + config.auth());
                        };
                    } catch (IOException failure) {
                        throw new IllegalStateException(
                                "Cannot load OCI backup storage authentication", failure);
                    }
                }
            }
        }
        return oci;
    }

    @PreDestroy
    public void close() throws Exception {
        if (s3 != null) s3.close();
        if (oci != null) oci.close();
    }
}
