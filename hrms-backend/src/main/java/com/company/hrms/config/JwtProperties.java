package com.company.hrms.config;

import lombok.Getter;
import lombok.Setter;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

import io.jsonwebtoken.io.Decoders;

import java.time.Duration;

@Getter
@Setter
@ConfigurationProperties(prefix = "security.jwt")
public class JwtProperties {

    private String secret;

    private Duration accessTokenExpiration = Duration.ofMinutes(15);

    private Duration refreshTokenIdleTimeout = Duration.ofMinutes(30);

    private Duration activityUpdateInterval = Duration.ofMinutes(5);

    private boolean cookieSecure = true;

    private String cookieSameSite = "Lax";

    // Backward compatibility helper
    public long getExpiration() {
        return accessTokenExpiration != null ? accessTokenExpiration.toMillis() : 900000L;
    }

    @PostConstruct
    void validateSecret() {
        if (!StringUtils.hasText(secret)) {
            throw new IllegalStateException("JWT_SECRET must be configured");
        }

        try {
            if (Decoders.BASE64.decode(secret).length < 32) {
                throw new IllegalStateException("JWT_SECRET must decode to at least 32 bytes");
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("JWT_SECRET must be valid Base64", e);
        }
    }
}
