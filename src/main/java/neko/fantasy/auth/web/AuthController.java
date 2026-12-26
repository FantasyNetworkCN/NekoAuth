package neko.fantasy.auth.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import neko.fantasy.auth.dto.ApiResponses;
import neko.fantasy.auth.dto.AuthRequests;
import neko.fantasy.auth.exception.ApiException;
import neko.fantasy.auth.security.UserPrincipal;
import neko.fantasy.auth.security.ClientIpResolver;
import neko.fantasy.auth.service.AuthCookieService;
import neko.fantasy.auth.service.AuthService;
import neko.fantasy.auth.service.EmailVerificationService;
import neko.fantasy.auth.service.RegistrationCaptchaService;
import neko.fantasy.auth.service.SmsRegistrationService;
import neko.fantasy.auth.settings.SettingsService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final AuthCookieService cookieService;
    private final EmailVerificationService emailVerificationService;
    private final RegistrationCaptchaService captchaService;
    private final SmsRegistrationService smsRegistrationService;
    private final SettingsService settingsService;
    private final ClientIpResolver clientIps;

    public AuthController(AuthService authService, AuthCookieService cookieService,
                          EmailVerificationService emailVerificationService,
                          RegistrationCaptchaService captchaService, SmsRegistrationService smsRegistrationService,
                          SettingsService settingsService, ClientIpResolver clientIps) {
        this.authService = authService;
        this.cookieService = cookieService;
        this.emailVerificationService = emailVerificationService;
        this.captchaService = captchaService;
        this.smsRegistrationService = smsRegistrationService;
        this.settingsService = settingsService;
        this.clientIps = clientIps;
    }

    @PostMapping("/register/phone")
    public ResponseEntity<ApiResponses.Auth> registerByPhone(
            @Valid @RequestBody AuthRequests.PhoneRegister request,
            HttpServletRequest servletRequest
    ) {
        return authResponse(HttpStatus.CREATED, authService.registerByPhone(request, servletRequest));
    }

    @PostMapping("/register/phone/code")
    public ApiResponses.VerificationCodeSent phoneRegistrationCode(
            @Valid @RequestBody AuthRequests.PhoneRegistrationCode request, HttpServletRequest servletRequest
    ) {
        smsRegistrationService.requireEnabled();
        captchaService.verifyAndConsume(request.captchaId(), request.captchaAnswer());
        return smsRegistrationService.send(request.phone(), clientIps.resolve(servletRequest));
    }

    @PostMapping("/register")
    public ResponseEntity<ApiResponses.Auth> register(
            @Valid @RequestBody AuthRequests.Register request,
            HttpServletRequest servletRequest
    ) {
        return authResponse(HttpStatus.CREATED, authService.register(request, servletRequest));
    }

    @PostMapping("/register/code")
    public ApiResponses.VerificationCodeSent registrationCode(
            @Valid @RequestBody AuthRequests.RegistrationCode request
    ) {
        captchaService.verifyAndConsume(request.captchaId(), request.captchaAnswer());
        EmailVerificationService.CodeDelivery delivery =
                emailVerificationService.sendRegistrationCode(request.email());
        return new ApiResponses.VerificationCodeSent(
                delivery.message(), delivery.expiresInSeconds(), delivery.resendAfterSeconds());
    }

    @GetMapping("/register/captcha")
    public ApiResponses.RegistrationCaptcha registrationCaptcha() {
        RegistrationCaptchaService.IssuedCaptcha captcha = captchaService.issue();
        return new ApiResponses.RegistrationCaptcha(
                captcha.id(), captcha.image(), captcha.expiresInSeconds());
    }

    @GetMapping("/regions")
    public List<ApiResponses.AccountRegionOption> accountRegions() {
        return authService.accountRegions();
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(
            @Valid @RequestBody AuthRequests.Login request,
            HttpServletRequest servletRequest
    ) {
        AuthService.LoginOutcome outcome = authService.login(request, servletRequest);
        if (outcome.stepUp() != null) {
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(outcome.stepUp());
        }
        return authResponse(HttpStatus.OK, outcome.auth());
    }

    @PostMapping("/login/challenge/verify")
    public ResponseEntity<ApiResponses.Auth> verifyLoginChallenge(
            @Valid @RequestBody AuthRequests.LoginStepUpVerify request,
            HttpServletRequest servletRequest
    ) {
        return authResponse(HttpStatus.OK,
                authService.completeLoginChallenge(request, servletRequest));
    }

    @PostMapping("/login/challenge/resend")
    public ApiResponses.LoginStepUp resendLoginChallenge(
            @Valid @RequestBody AuthRequests.LoginStepUpResend request,
            HttpServletRequest servletRequest
    ) {
        return authService.resendLoginChallenge(request, servletRequest);
    }

    @PostMapping("/refresh")
    public ResponseEntity<ApiResponses.Auth> refresh(
            HttpServletRequest request, HttpServletResponse response) {
        try {
            AuthService.AuthResult result = authService.refresh(
                    cookieService.read(request).orElse(null), request);
            return authResponse(HttpStatus.OK, result);
        } catch (ApiException exception) {
            cookieService.clearHeaders().forEach(value ->
                    response.addHeader(HttpHeaders.SET_COOKIE, value));
            throw exception;
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        // 两个 Cookie 的生命周期和作用域不同：即使刷新令牌过期、丢失或已经被撤销，
        // 也必须按父域共享会话再撤销一次，确保第一方子域不会继续保持登录态。
        authService.logout(cookieService.read(request).orElse(null));
        cookieService.readSsoSession(request).ifPresent(authService::revokeSsoSession);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookieService.clearHeaders().toArray(String[]::new))
                .build();
    }

    @GetMapping("/me")
    public ApiResponses.User me(@AuthenticationPrincipal UserPrincipal principal) {
        return authService.me(principal.id());
    }

    @PatchMapping("/me")
    public ApiResponses.User updateProfile(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody AuthRequests.UpdateProfile request
    ) {
        return authService.updateProfile(principal.id(), request);
    }

    @PatchMapping("/me/region")
    public ApiResponses.User updateAccountRegion(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody AuthRequests.UpdateAccountRegion request
    ) {
        return authService.updateAccountRegion(principal.id(), request);
    }

    @PostMapping("/password")
    public ResponseEntity<Void> changePassword(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody AuthRequests.ChangePassword request
    ) {
        authService.changePassword(principal.id(), request);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookieService.clearHeaders().toArray(String[]::new))
                .build();
    }

    @PostMapping("/password/reset-code")
    public ApiResponses.VerificationCodeSent passwordResetCode(
            @Valid @RequestBody AuthRequests.PasswordResetCode request
    ) {
        captchaService.verifyAndConsume(request.captchaId(), request.captchaAnswer());
        EmailVerificationService.CodeDelivery delivery =
                authService.sendPasswordResetCode(request.email());
        return new ApiResponses.VerificationCodeSent(
                delivery.message(), delivery.expiresInSeconds(), delivery.resendAfterSeconds());
    }

    @GetMapping("/password/reset-options")
    public ApiResponses.PasswordResetOptions passwordResetOptions() {
        return new ApiResponses.PasswordResetOptions(settingsService.isSmsVerificationEnabled());
    }

    @PostMapping("/password/phone/reset-code")
    public ApiResponses.VerificationCodeSent phonePasswordResetCode(
            @Valid @RequestBody AuthRequests.PhoneRegistrationCode request, HttpServletRequest servletRequest) {
        captchaService.verifyAndConsume(request.captchaId(), request.captchaAnswer());
        return smsRegistrationService.sendPasswordResetCode(request.phone(), clientIps.resolve(servletRequest));
    }

    @PostMapping("/password/phone/reset")
    public ResponseEntity<Void> resetPasswordByPhone(@Valid @RequestBody AuthRequests.ResetPhonePassword request) {
        authService.resetPasswordByPhone(request);
        return clearSessionCookies();
    }

    @PostMapping("/password/reset")
    public ResponseEntity<Void> resetPassword(
            @Valid @RequestBody AuthRequests.ResetPassword request
    ) {
        authService.resetPassword(request);
        return clearSessionCookies();
    }

    private ResponseEntity<Void> clearSessionCookies() {
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookieService.clearHeaders().toArray(String[]::new))
                .build();
    }

    @GetMapping("/sessions")
    public List<ApiResponses.Session> sessions(@AuthenticationPrincipal UserPrincipal principal,
                                               HttpServletRequest request) {
        return authService.sessions(principal.id(), cookieService.read(request).orElse(null));
    }

    @DeleteMapping("/sessions/{id}")
    public ResponseEntity<Void> revokeSession(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            HttpServletRequest request
    ) {
        boolean current = authService.revokeSession(
                principal.id(), id, cookieService.read(request).orElse(null));
        if (current) {
            return ResponseEntity.noContent()
                    .header(HttpHeaders.SET_COOKIE, cookieService.clearHeaders().toArray(String[]::new))
                    .build();
        }
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/sessions")
    public ResponseEntity<Void> revokeAllSessions(
            @AuthenticationPrincipal UserPrincipal principal
    ) {
        authService.revokeAllSessions(principal.id());
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookieService.clearHeaders().toArray(String[]::new))
                .build();
    }

    private ResponseEntity<ApiResponses.Auth> authResponse(
            HttpStatus status, AuthService.AuthResult result) {
        List<String> cookies = new ArrayList<>(
                cookieService.createHeaders(result.refreshToken(), result.sessionId()));
        if (result.deviceToken() != null && !result.deviceToken().isBlank()) {
            cookies.add(cookieService.createDevice(result.deviceToken()).toString());
        }
        return ResponseEntity.status(status)
                .header(HttpHeaders.SET_COOKIE,
                        cookies.toArray(String[]::new))
                .body(result.auth());
    }
}
