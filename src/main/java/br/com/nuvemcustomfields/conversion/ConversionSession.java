package br.com.nuvemcustomfields.conversion;

import jakarta.servlet.http.HttpServletRequest;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

record ConversionSession(long storeId, String installationId, String csrf) implements Serializable {
    private static final String KEY = "conversionInstallationSession";

    static void start(HttpServletRequest request, long storeId, String installationId) {
        var previous = request.getSession(false);
        if (previous != null) {
            previous.invalidate();
        }
        request.getSession(true).setAttribute(KEY,
                new ConversionSession(storeId, installationId, UUID.randomUUID().toString()));
    }

    static ConversionSession require(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null && session.getAttribute(KEY) instanceof ConversionSession grant) {
            return grant;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    void requireCsrf(String submitted) {
        if (submitted == null || !MessageDigest.isEqual(
                csrf.getBytes(StandardCharsets.UTF_8), submitted.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }
}
