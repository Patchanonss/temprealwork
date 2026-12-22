package io.meridian.merchant.operator;

import io.meridian.merchant.domain.DomainException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class OpsInterceptor implements WebMvcConfigurer {
    private final OperatorService operators;

    public OpsInterceptor(OperatorService operators) {
        this.operators = operators;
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
                OperatorPrincipal principal = operators.authenticate(
                        request.getHeader("Authorization"),
                        request.getHeader("X-Ops-Secret"));
                if (!principal.hasAny(access.roles())) {
                    throw new DomainException("forbidden", "Operator role cannot perform this action", 403);
                }
                request.setAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE, principal);
                return true;
            }
        });
    }
}
