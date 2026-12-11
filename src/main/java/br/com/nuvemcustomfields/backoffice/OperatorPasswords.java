package br.com.nuvemcustomfields.backoffice;

import javax.crypto.SecretKeyFactory;
import java.util.Arrays;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;

public final class OperatorPasswords {
    private static final int ITERATIONS = 600_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> COMMON = Set.of(
            "123456789012345", "1234567890123456", "0123456789012345",
            "passwordpassword", "password123456789", "qwertyuiopasdfgh",
            "qwerty1234567890", "administrator123", "adminadminadmin", "admin1234567890",
            "senhasenhasenha", "senha1234567890", "contraseña12345", "iloveyouiloveyou",
            "letmeinletmein123", "correcthorsebatterystaple");

    private OperatorPasswords() {}

    /** Gera um hash para provisionamento fora da aplicação, lendo a senha do terminal. */
    public static void main(String[] args) {
        if (args.length != 1 || !args[0].matches("[a-z0-9][a-z0-9._@-]{2,99}") || System.console() == null) {
            throw new IllegalArgumentException("Abra um terminal interativo e informe o usuário em minúsculas.");
        }
        char[] password = System.console().readPassword("Senha nominal: ");
        if (password == null) throw new IllegalArgumentException("Senha ausente.");
        try {
            System.out.println(hash(args[0], new String(password)));
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    public static String hash(String username, String password) {
        String normalized = password.strip().toLowerCase(Locale.ROOT).replaceAll("[\\s-]", "");
        if (password.codePointCount(0, password.length()) < 15 || password.length() > 256
                || COMMON.contains(normalized) || normalized.equals(username)
                || normalized.chars().distinct().count() < 4) {
            throw new IllegalArgumentException("Use uma senha forte de 15 a 256 caracteres.");
        }
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(derive(password, salt));
    }

    static boolean matches(String password, String hash) {
        if (password.length() > 256) return false;
        if (hash == null) {
            derive(password, new byte[16]);
            return false;
        }
        String[] parts = hash.split("\\$", -1);
        if (parts.length != 2) return false;
        return MessageDigest.isEqual(derive(password, Base64.getDecoder().decode(parts[0])),
                Base64.getDecoder().decode(parts[1]));
    }

    private static byte[] derive(String password, byte[] salt) {
        var spec = new PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Não foi possível verificar a credencial.", ex);
        } finally {
            spec.clearPassword();
        }
    }
}
