package io.meridian.merchant.identity;

import io.meridian.merchant.domain.DomainException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/auth/sessions")
public class SessionController {
    public record ExchangeRequest(String challengeToken) {}
    private final IdentityService identity;

    public SessionController(IdentityService identity) {
        this.identity = identity;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public IdentityService.SessionToken exchange(@RequestBody ExchangeRequest request, HttpServletRequest http) {
        return identity.exchange(
                request.challengeToken(),
                http.getHeader("User-Agent"),
                http.getHeader("X-Forwarded-For") != null ? http.getHeader("X-Forwarded-For") : http.getRemoteAddr());
    }

    @DeleteMapping("/current")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw new DomainException("unauthorized", "Valid session required", 401);
        }
        identity.logout(authorization.substring(7));
    }
}
