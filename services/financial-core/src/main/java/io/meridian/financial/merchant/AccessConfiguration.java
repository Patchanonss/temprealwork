package io.meridian.financial.merchant;

import io.meridian.financial.domain.DomainException;
import io.meridian.financial.identity.IdentityService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

@Configuration
public class AccessConfiguration implements WebMvcConfigurer {
    private final MerchantService merchants;
    private final IdentityService identity;
    private final byte[] opsSecret;
    private final boolean legacyMode;

    public AccessConfiguration(MerchantService merchants, IdentityService identity, @Value("${meridian.ops-secret}") String opsSecret,
                               @Value("${meridian.legacy-merchant-access:true}") boolean legacyMode) {
        if (opsSecret.isBlank()) throw new IllegalArgumentException("Operations secret is required");
        this.merchants = merchants;
        this.identity = identity;
        this.opsSecret = opsSecret.getBytes(StandardCharsets.UTF_8);
        this.legacyMode = legacyMode;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (!(handler instanceof HandlerMethod method)) return true;
                if (method.hasMethodAnnotation(OpsAccess.class) || method.getBeanType().isAnnotationPresent(OpsAccess.class)) {
                    requireOps(request.getHeader("X-Ops-Secret"));
                }
                MerchantAccess access = method.getMethodAnnotation(MerchantAccess.class);
                if (access != null) checkMerchant(request, access);
                return true;
            }
        });
    }

    private void requireOps(String supplied) {
        if (supplied == null || !MessageDigest.isEqual(opsSecret, supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new DomainException("unauthorized", "Operations credentials required", 401);
        }
    }

    private void checkMerchant(HttpServletRequest request, MerchantAccess access) {
        Object attribute = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (!(attribute instanceof Map<?, ?> variables) || !(variables.get("merchantId") instanceof String merchantId)) {
            throw new IllegalStateException("Merchant endpoint missing merchant path variable");
        }
        String authorization = request.getHeader("Authorization");
        if (authorization == null && access.legacy() && legacyMode && merchants.find(merchantId).isEmpty()) return;
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw new DomainException("unauthorized", "Merchant API key required", 401);
        }
        String token = authorization.substring(7);
        Merchant.Role role = token.startsWith("mds_") ? identity.authenticate(merchantId, token) : merchants.authenticate(merchantId, token);
        if (access.admin() && role != Merchant.Role.ADMIN || access.write() && role == Merchant.Role.READ_ONLY) {
            throw new DomainException("forbidden", "API key role cannot perform this operation", 403);
        }
    }
}
