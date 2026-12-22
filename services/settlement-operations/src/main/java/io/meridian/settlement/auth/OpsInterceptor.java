package io.meridian.settlement.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Map;

@Configuration
public class OpsInterceptor implements WebMvcConfigurer {
    private final MerchantAuthClient auth;

    public OpsInterceptor(MerchantAuthClient auth) {
        this.auth = auth;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (!(handler instanceof HandlerMethod method)) return true;
                OpsAccess ops = method.getMethodAnnotation(OpsAccess.class);
                if (ops == null) ops = method.getBeanType().getAnnotation(OpsAccess.class);
                if (ops != null) {
                    OperatorPrincipal principal = auth.authorizeOps(
                            request.getHeader("Authorization"),
                            request.getHeader("X-Ops-Secret"),
                            ops.roles());
                    request.setAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE, principal);
                }
                if (method.hasMethodAnnotation(MerchantReadAccess.class)) {
                    Object attr = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
                    if (attr instanceof Map<?, ?> vars && vars.get("merchantId") instanceof String merchantId) {
                        auth.authorizeMerchant(merchantId, request.getHeader("Authorization"));
                    }
                }
                return true;
            }
        });
    }
}
