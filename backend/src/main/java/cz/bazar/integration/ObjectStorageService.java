package cz.bazar.integration;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Privátní objektové úložiště pro KYC dokumenty. V produkci MinIO/S3
 * ({@code app.storage.endpoint}), v testech lokální adresář. Objekty jsou vždy
 * ukládány jako ciphertext (šifrování řeší KycService před zápisem).
 */
@Service
public class ObjectStorageService {
  private final MinioClient minio;
  private final boolean remote;
  private final String bucket;
  private final Path localDir;

  public ObjectStorageService(
      @Value("${app.storage.endpoint:}") String endpoint,
      @Value("${app.storage.access-key:}") String accessKey,
      @Value("${app.storage.secret-key:}") String secretKey,
      @Value("${app.storage.bucket:kyc}") String bucket,
      @Value("${app.storage.local-dir:}") String localDir) {
    this.bucket = bucket;
    if (endpoint != null && !endpoint.isBlank()) {
      this.remote = true;
      this.minio = MinioClient.builder()
          .endpoint(endpoint)
          .credentials(accessKey == null ? "" : accessKey, secretKey == null ? "" : secretKey)
          .build();
      this.localDir = null;
      // MinIO může po startu kontejneru ještě nabíhat — zkusíme několikrát.
      Exception last = null;
      for (int i = 0; i < 30; i++) {
        try {
          if (!minio.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
            minio.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
          }
          last = null;
          break;
        } catch (Exception e) {
          last = e;
          try { Thread.sleep(1000); } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            break;
          }
        }
      }
      if (last != null) {
        throw new IllegalStateException("Nelze inicializovat KYC object storage: " + last.getMessage(), last);
      }
    } else {
      this.remote = false;
      this.minio = null;
      String dir = (localDir == null || localDir.isBlank())
          ? System.getProperty("java.io.tmpdir") + "/bazar-kyc-storage" : localDir;
      this.localDir = Path.of(dir);
      try {
        Files.createDirectories(this.localDir);
      } catch (Exception e) {
        throw new IllegalStateException("Nelze vytvořit lokální KYC storage: " + e.getMessage(), e);
      }
    }
  }

  public void put(String objectKey, byte[] data, String contentType) {
    if (remote) {
      try {
        minio.putObject(PutObjectArgs.builder()
            .bucket(bucket).object(objectKey)
            .stream(new ByteArrayInputStream(data), data.length, -1)
            .contentType(contentType == null ? "application/octet-stream" : contentType)
            .build());
      } catch (Exception e) {
        throw new IllegalStateException("Uložení KYC objektu selhalo: " + e.getMessage(), e);
      }
    } else {
      try {
        Path target = localDir.resolve(objectKey).normalize();
        if (!target.startsWith(localDir)) throw new IllegalArgumentException("Neplatný object key.");
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), "kyc-", ".tmp");
        Files.write(tmp, data);
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (Exception e) {
        throw new IllegalStateException("Uložení KYC objektu selhalo: " + e.getMessage(), e);
      }
    }
  }

  public byte[] get(String objectKey) {
    if (remote) {
      try (var stream = minio.getObject(GetObjectArgs.builder().bucket(bucket).object(objectKey).build())) {
        return stream.readAllBytes();
      } catch (Exception e) {
        throw new IllegalStateException("Načtení KYC objektu selhalo: " + e.getMessage(), e);
      }
    }
    try {
      Path target = localDir.resolve(objectKey).normalize();
      if (!target.startsWith(localDir)) throw new IllegalArgumentException("Neplatný object key.");
      return Files.readAllBytes(target);
    } catch (Exception e) {
      throw new IllegalStateException("Načtení KYC objektu selhalo: " + e.getMessage(), e);
    }
  }

  public void delete(String objectKey) {
    if (objectKey == null) return;
    if (remote) {
      try {
        minio.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(objectKey).build());
      } catch (Exception e) {
        throw new IllegalStateException("Smazání KYC objektu selhalo: " + e.getMessage(), e);
      }
    } else {
      try {
        Path target = localDir.resolve(objectKey).normalize();
        if (target.startsWith(localDir)) Files.deleteIfExists(target);
      } catch (Exception e) {
        throw new IllegalStateException("Smazání KYC objektu selhalo: " + e.getMessage(), e);
      }
    }
  }
}
