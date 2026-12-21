package io.meridian.financial.notification;

import io.meridian.financial.domain.DomainException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class WebhookTarget {
    private final Set<String> origins;

    public WebhookTarget(@Value("${meridian.webhook-allowed-origins}") String configured) {
        origins=Arrays.stream(configured.split(",")).map(String::strip).map(URI::create)
                .map(WebhookTarget::origin).collect(Collectors.toUnmodifiableSet());
        if (origins.isEmpty()) throw new IllegalArgumentException("At least one webhook origin required");
    }

    public String validate(String value) {
        try {
            if (value==null || value.length()>1000) throw new IllegalArgumentException();
            URI uri=URI.create(value);
            if (!origins.contains(origin(uri)) || uri.getRawPath()==null || uri.getRawPath().isBlank()) {
                throw new IllegalArgumentException();
            }
            return uri.toASCIIString();
        } catch (IllegalArgumentException e) {
            throw new DomainException("invalid_webhook_target","Webhook target must use a configured HTTP origin",400);
        }
    }

    private static String origin(URI uri) {
        if (uri.getHost()==null || uri.getUserInfo()!=null || uri.getFragment()!=null
                || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
            throw new IllegalArgumentException("Invalid webhook origin");
        }
        String scheme=uri.getScheme().toLowerCase(Locale.ROOT);
        int port=uri.getPort()==-1?(scheme.equals("https")?443:80):uri.getPort();
        return scheme+"://"+uri.getHost().toLowerCase(Locale.ROOT)+":"+port;
    }
}
