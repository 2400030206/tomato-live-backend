package in.tomato.live.payment;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Pattern;

@Component
class WebhookVerifier {
    private static final Pattern HEADER = Pattern.compile("t=([0-9]{1,12}),[ \\t]*v1=([0-9a-fA-F]{64})");
    private static final long TOLERANCE_SECONDS = 300;
    private final SecretKeySpec key;

    WebhookVerifier(@Value("${tomato.payment-webhook-secret}") String secret) {
        key = secret.isBlank() ? null : new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    Instant verify(String header, byte[] body) {
        if (key == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Payment webhook is disabled");
        }
        var fields = HEADER.matcher(header == null ? "" : header);
        if (!fields.matches()) {
            throw invalid();
        }
        String timestamp = fields.group(1);
        long seconds = Long.parseLong(timestamp);
        if (Math.abs(Instant.now().getEpochSecond() - seconds) > TOLERANCE_SECONDS) {
            throw invalid();
        }
        try {
            // Mac is mutable. Each request needs its own instance.
            Mac mac = Mac.getInstance(key.getAlgorithm());
            mac.init(key);
            mac.update((timestamp + ".").getBytes(StandardCharsets.US_ASCII));
            if (!MessageDigest.isEqual(mac.doFinal(body), HexFormat.of().parseHex(fields.group(2)))) {
                throw invalid();
            }
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Cannot verify payment signature", ex);
        }
        return Instant.ofEpochSecond(seconds);
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired webhook signature");
    }
}
