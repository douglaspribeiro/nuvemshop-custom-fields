package br.com.nuvemcustomfields.restock;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class RestockPushTest {
    @Test void signsAudienceBoundPayloadlessChromeRequest() throws Exception {
        var generator=KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        var keys=generator.generateKeyPair();
        var json=new ObjectMapper();
        var push=new RestockPush(json,"public",Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()),"mailto:ops@example.test");
        var request=push.request("https://fcm.googleapis.com/wp/test");
        var header=request.headers().firstValue("Authorization").orElseThrow();
        String[] jwt=header.substring("vapid t=".length(),header.indexOf(", k=")).split("\\.");
        var claims=json.readTree(Base64.getUrlDecoder().decode(jwt[1]));
        assertThat(claims.path("aud").asText()).isEqualTo("https://fcm.googleapis.com");
        var signature=Signature.getInstance("SHA256withECDSAinP1363Format");
        signature.initVerify(keys.getPublic());
        signature.update((jwt[0]+"."+jwt[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(signature.verify(Base64.getUrlDecoder().decode(jwt[2]))).isTrue();
        assertThat(request.bodyPublisher().orElseThrow().contentLength()).isZero();
        assertThatThrownBy(()->RestockPush.endpoint("https://example.test/")).isInstanceOf(IllegalArgumentException.class);
    }
}
