package br.com.nuvemcustomfields.cashback;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class CashbackTokenEncryption {
    private final SecretKeySpec key;
    private final SecureRandom random;

    CashbackTokenEncryption(String encodedKey, SecureRandom random) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Chave de token Cashback inválida.");
        }
        if (bytes.length != 32) {
            throw new IllegalArgumentException("A chave de token Cashback deve ter 32 bytes.");
        }
        this.key = new SecretKeySpec(bytes, "AES");
        this.random = random;
    }

    String encrypt(String clientId, long storeId, String token) {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(context(clientId, storeId));
            byte[] ciphertext = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
            byte[] envelope = ByteBuffer.allocate(nonce.length + ciphertext.length)
                    .put(nonce).put(ciphertext).array();
            return "v1:" + Base64.getEncoder().encodeToString(envelope);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Falha ao proteger o token Cashback.");
        }
    }

    String decrypt(String clientId, long storeId, String envelope) {
        try {
            if (!envelope.startsWith("v1:")) {
                throw new IllegalArgumentException();
            }
            var bytes = ByteBuffer.wrap(Base64.getDecoder().decode(envelope.substring(3)));
            if (bytes.remaining() < 28) {
                throw new IllegalArgumentException();
            }
            byte[] nonce = new byte[12];
            bytes.get(nonce);
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(context(clientId, storeId));
            byte[] ciphertext = new byte[bytes.remaining()];
            bytes.get(ciphertext);
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalStateException("Credencial Cashback indisponível.");
        }
    }

    private static byte[] context(String clientId, long storeId) {
        return ("cashback:v1:" + clientId + ":" + storeId).getBytes(StandardCharsets.UTF_8);
    }
}
