package io.meridian.risk.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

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
                OpsAccess access = method.getMethodAnnotation(OpsAccess.class);
                if (access == null) access = method.getBeanType().getAnnotation(OpsAccess.class);
                if (access == null) return true;
                OperatorPrincipal principal = auth.authorize(
                        request.getHeader("Authorization"),
                        request.getHeader("X-Ops-Secret"),
                        access.roles());
                request.setAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE, principal);
                return true;
            }
        });
    }
}
