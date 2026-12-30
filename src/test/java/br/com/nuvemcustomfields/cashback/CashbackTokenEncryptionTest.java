package br.com.nuvemcustomfields.cashback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class CashbackTokenEncryptionTest {
    private final byte[] key = new byte[32];
    private final CashbackTokenEncryption encryption = new CashbackTokenEncryption(
            Base64.getEncoder().encodeToString(key), new SecureRandom());

    @Test
    void encryptsTokenWithRandomNonceAndBindsItToAppAndStore() throws Exception {
        String first = encryption.encrypt("721", 991L, "test-token");
        String second = encryption.encrypt("721", 991L, "test-token");

        assertThat(first).startsWith("v1:").doesNotContain("test-token").isNotEqualTo(second);
        assertThat(read(first, "cashback:v1:721:991")).isEqualTo("test-token");
        assertThat(encryption.decrypt("721", 991L, first)).isEqualTo("test-token");
        assertThatThrownBy(() -> encryption.decrypt("721", 992L, first))
                .isInstanceOf(IllegalStateException.class).hasNoCause();
        assertThatThrownBy(() -> encryption.decrypt("722", 991L, first))
                .isInstanceOf(IllegalStateException.class).hasNoCause();
        assertThatThrownBy(() -> read(first, "cashback:v1:722:991")).isInstanceOf(AEADBadTagException.class);
        assertThatThrownBy(() -> read(first, "cashback:v1:721:992")).isInstanceOf(AEADBadTagException.class);
    }

    @Test
    void refusesMissingOrMalformedKey() {
        assertThatThrownBy(() -> new CashbackTokenEncryption("", new SecureRandom()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CashbackTokenEncryption("???", new SecureRandom()))
                .isInstanceOf(IllegalArgumentException.class).hasNoCause();
    }

    private String read(String envelope, String context) throws GeneralSecurityException {
        byte[] bytes = Base64.getDecoder().decode(envelope.substring("v1:".length()));
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, Arrays.copyOf(bytes, 12)));
        cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(bytes, 12, bytes.length - 12), StandardCharsets.UTF_8);
    }
}
