package br.com.nuvemcustomfields.restock;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class RestockPush {
    private static final Base64.Encoder URL64 = Base64.getUrlEncoder().withoutPadding();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json;
    final String publicKey;
    private final String subject, privateKey;
    RestockPush(ObjectMapper json, @Value("${restock.push.public-key:}") String publicKey,
            @Value("${restock.push.private-key:}") String privateKey, @Value("${restock.push.subject:}") String subject) {
        this.json = json;
        this.publicKey = publicKey;
        this.privateKey = privateKey;
        this.subject = subject;
    }
    boolean configured() { return !publicKey.isBlank() && !privateKey.isBlank() && !subject.isBlank(); }

    static URI endpoint(String raw) {
        if (raw == null || raw.length() > 2048) throw new IllegalArgumentException();
        URI uri = URI.create(raw);
        if (!"https".equals(uri.getScheme()) || uri.getUserInfo() != null || uri.getPort() != -1
                || !"fcm.googleapis.com".equals(uri.getHost()) || uri.getFragment() != null
                || !uri.getPath().startsWith("/")) throw new IllegalArgumentException();
        return uri;
    }

    // The subscription belongs to a worker scoped to one request. No payload or contact data travels via FCM.
    int send(String raw) throws Exception {
        return http.send(request(raw),HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    HttpRequest request(String raw) throws Exception {
        URI uri = endpoint(raw);
        var claims = Map.of("aud","https://" + uri.getHost(),"exp",Instant.now().plusSeconds(3600).getEpochSecond(),"sub",subject);
        String head = URL64.encodeToString("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8));
        String unsigned = head + "." + URL64.encodeToString(json.writeValueAsBytes(claims));
        var key = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKey)));
        var signer = Signature.getInstance("SHA256withECDSAinP1363Format");
        signer.initSign(key);
        signer.update(unsigned.getBytes(StandardCharsets.US_ASCII));
        String token = unsigned + "." + URL64.encodeToString(signer.sign());
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).header("TTL","3600")
                .header("Authorization","vapid t=" + token + ", k=" + publicKey)
                .POST(HttpRequest.BodyPublishers.noBody()).build();
    }
}
