package br.com.nuvemcustomfields.backup;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * Merchant-password encryption for the downloadable copy (v1 requirement).
 * PBKDF2-HMAC-SHA256 (600k iterations by default, OWASP) + AES-256-GCM; Argon2id is
 * not in the JDK and no new dependency was added for this milestone -- the header
 * records the KDF so a future reader can migrate. There is no backdoor: a lost
 * password makes the file unrecoverable, including for support. The password array is
 * wiped by the caller; derived key material is wiped here.
 *
 * <p>Format: {@code NCFBKP1\n} + one-line JSON header + '\n' + AES-GCM ciphertext.
 */
public final class BackupExportCrypto {

    static final String MAGIC = "NCFBKP1";
    private static final SecureRandom RANDOM = new SecureRandom();

    private BackupExportCrypto() { }

    public static byte[] encrypt(byte[] plaintext, char[] password, int iterations) {
        requirePassword(password);
        byte[] salt = new byte[16];
        byte[] iv = new byte[12];
        RANDOM.nextBytes(salt);
        RANDOM.nextBytes(iv);
        byte[] key = derive(password, salt, iterations);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            byte[] ciphertext = cipher.doFinal(plaintext);
            String header = MAGIC + "\n{\"kdf\":\"PBKDF2-HMAC-SHA256\",\"iterations\":" + iterations
                    + ",\"salt\":\"" + Base64.getEncoder().encodeToString(salt)
                    + "\",\"iv\":\"" + Base64.getEncoder().encodeToString(iv)
                    + "\",\"cipher\":\"AES-256-GCM\"}\n";
            byte[] head = header.getBytes(StandardCharsets.UTF_8);
            byte[] out = new byte[head.length + ciphertext.length];
            System.arraycopy(head, 0, out, 0, head.length);
            System.arraycopy(ciphertext, 0, out, head.length, ciphertext.length);
            return out;
        } catch (Exception failure) {
            throw new IllegalStateException("backup export encryption failed", failure);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    /** Reader side (tests now, import in v1.1). Wrong password/tampering fails closed. */
    public static byte[] decrypt(byte[] file, char[] password) {
        requirePassword(password);
        String text = new String(file, 0, Math.min(file.length, 512), StandardCharsets.UTF_8);
        int firstBreak = text.indexOf('\n');
        int secondBreak = firstBreak < 0 ? -1 : text.indexOf('\n', firstBreak + 1);
        if (firstBreak < 0 || secondBreak < 0 || !MAGIC.equals(text.substring(0, firstBreak))) {
            throw new IllegalArgumentException("not a NuvemCustomFields backup file");
        }
        String header = text.substring(firstBreak + 1, secondBreak);
        int iterations = Integer.parseInt(header.replaceAll(".*\"iterations\":(\\d+).*", "$1"));
        byte[] salt = Base64.getDecoder().decode(
                header.replaceAll(".*\"salt\":\"([^\"]+)\".*", "$1"));
        byte[] iv = Base64.getDecoder().decode(
                header.replaceAll(".*\"iv\":\"([^\"]+)\".*", "$1"));
        int offset = (MAGIC + "\n" + header + "\n").getBytes(StandardCharsets.UTF_8).length;
        byte[] key = derive(password, salt, iterations);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            return cipher.doFinal(file, offset, file.length - offset);
        } catch (Exception failure) {
            throw new IllegalArgumentException(
                    "backup file cannot be opened (wrong password or corrupted file)", failure);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    public static void requirePassword(char[] password) {
        if (password == null || password.length < 12) {
            throw new IllegalArgumentException("backup password must have at least 12 characters");
        }
    }

    private static byte[] derive(char[] password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded();
        } catch (Exception failure) {
            throw new IllegalStateException("backup key derivation failed", failure);
        } finally {
            spec.clearPassword();
        }
    }
}
