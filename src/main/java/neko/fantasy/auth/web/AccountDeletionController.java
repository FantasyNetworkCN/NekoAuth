package neko.fantasy.auth.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import neko.fantasy.auth.dto.ApiResponses;
import neko.fantasy.auth.dto.AuthRequests;
import neko.fantasy.auth.security.ClientIpResolver;
import neko.fantasy.auth.security.UserPrincipal;
import neko.fantasy.auth.service.AccountDeletionService;
import neko.fantasy.auth.service.AuthCookieService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth/me")
public class AccountDeletionController {

    private final AccountDeletionService accountDeletion;
    private final AuthCookieService cookieService;
    private final ClientIpResolver clientIps;

    public AccountDeletionController(AccountDeletionService accountDeletion,
                                     AuthCookieService cookieService,
                                     ClientIpResolver clientIps) {
        this.accountDeletion = accountDeletion;
        this.cookieService = cookieService;
        this.clientIps = clientIps;
    }

    @PostMapping("/cancellation/code")
    public ApiResponses.VerificationCodeSent sendCode(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody AuthRequests.AccountCancellationCode request,
            HttpServletRequest servletRequest
    ) {
        return accountDeletion.sendVerificationCode(
                principal.id(), request.method(), request.captchaId(), request.captchaAnswer(),
                clientIps.resolve(servletRequest));
    }

    @DeleteMapping
    public ResponseEntity<Void> cancelAccount(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody AuthRequests.AccountCancellation request
    ) {
        accountDeletion.requestCancellation(
                principal.id(), request.method(), request.verificationCode());
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookieService.clearHeaders().toArray(String[]::new))
                .build();
    }
}
