package io.meridian.financial.identity;

import io.meridian.financial.domain.DomainException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/auth/sessions")
public class SessionController {
    public record ExchangeRequest(String challengeToken) {}
    private final IdentityService identity;

    public SessionController(IdentityService identity) { this.identity=identity; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public IdentityService.SessionToken exchange(@RequestBody ExchangeRequest request) {
        return identity.exchange(request.challengeToken());
    }

    @DeleteMapping("/current")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestHeader(value="Authorization",required=false) String authorization) {
        if (authorization==null || !authorization.startsWith("Bearer ")) {
            throw new DomainException("unauthorized","Valid session required",401);
        }
        identity.logout(authorization.substring(7));
    }
}
