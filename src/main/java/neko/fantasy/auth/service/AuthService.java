package neko.fantasy.auth.service;

import jakarta.servlet.http.HttpServletRequest;
import neko.fantasy.auth.config.AuthProperties;
import neko.fantasy.auth.domain.EmailVerificationPurpose;
import neko.fantasy.auth.domain.KnownDevice;
import neko.fantasy.auth.domain.RefreshToken;
import neko.fantasy.auth.domain.Role;
import neko.fantasy.auth.domain.User;
import neko.fantasy.auth.dto.ApiResponses;
import neko.fantasy.auth.dto.AuthRequests;
import neko.fantasy.auth.exception.ApiException;
import neko.fantasy.auth.oauth.OAuthRefreshTokenRepository;
import neko.fantasy.auth.repository.RefreshTokenRepository;
import neko.fantasy.auth.repository.UserRepository;
import neko.fantasy.auth.security.JwtService;
import neko.fantasy.auth.security.ClientIpResolver;
import neko.fantasy.auth.settings.SettingsService;
import neko.fantasy.auth.util.NicknameValidator;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class AuthService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Duration STALE_SESSION_RETENTION = Duration.ofDays(30);

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final OAuthRefreshTokenRepository oauthRefreshTokenRepository;
    private final UserPasswordEncoder passwordEncoder;
    private final PasswordPolicy passwordPolicy;
    private final JwtService jwtService;
    private final AuthProperties properties;
    private final LoginRateLimiter rateLimiter;
    private final SettingsService settingsService;
    private final EmailVerificationService emailVerificationService;
    private final SmsRegistrationService smsRegistrationService;
    private final DeviceProfileService deviceProfiles;
    private final DeviceTrustService deviceTrust;
    private final LoginRiskService loginRisk;
    private final LoginChallengeService loginChallenges;
    private final AuthCookieService cookies;
    private final ClientIpResolver clientIps;
    private final IpGeoService ipGeo;
    private final AuditLogService auditLogs;
    private final AccountDeletionService accountDeletion;
    private final AccountRegionService accountRegions;
    private final String dummyPasswordHash;

    public AuthService(UserRepository userRepository, RefreshTokenRepository refreshTokenRepository,
                       OAuthRefreshTokenRepository oauthRefreshTokenRepository,
                       UserPasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy,
                       JwtService jwtService, AuthProperties properties,
                       LoginRateLimiter rateLimiter, SettingsService settingsService,
                       EmailVerificationService emailVerificationService, SmsRegistrationService smsRegistrationService,
                       DeviceProfileService deviceProfiles, DeviceTrustService deviceTrust,
                       LoginRiskService loginRisk, LoginChallengeService loginChallenges,
                       AuthCookieService cookies, ClientIpResolver clientIps, IpGeoService ipGeo,
                       AuditLogService auditLogs, AccountDeletionService accountDeletion,
                       AccountRegionService accountRegions) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.oauthRefreshTokenRepository = oauthRefreshTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.passwordPolicy = passwordPolicy;
        this.jwtService = jwtService;
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.settingsService = settingsService;
        this.emailVerificationService = emailVerificationService;
        this.smsRegistrationService = smsRegistrationService;
        this.deviceProfiles = deviceProfiles;
        this.deviceTrust = deviceTrust;
        this.loginRisk = loginRisk;
        this.loginChallenges = loginChallenges;
        this.cookies = cookies;
        this.clientIps = clientIps;
        this.ipGeo = ipGeo;
        this.auditLogs = auditLogs;
        this.accountDeletion = accountDeletion;
        this.accountRegions = accountRegions;
        this.dummyPasswordHash = passwordEncoder.encode("dummy-password-42");
    }

    @Transactional
    public AuthResult register(AuthRequests.Register request, HttpServletRequest servletRequest) {
        User user = registerAccount(request);
        return createSession(user, servletRequest, user.getLastLoginAt(), request.device(), null, false);
    }

    @Transactional
    public AuthResult registerByPhone(AuthRequests.PhoneRegister request, HttpServletRequest servletRequest) {
        smsRegistrationService.requireEnabled();
        String phone = SmsRegistrationService.normalizePhone(request.phone());
        passwordPolicy.validate(request.password());
        String username = generateUsername();
        String nickname = trimToNull(request.nickname());
        String displayName = nickname == null ? username : nickname;
        validateNickname(displayName);
        smsRegistrationService.requireAvailable(phone);
        smsRegistrationService.verifyAndConsume(phone, request.verificationCode());
        User user = persistAccount(username, displayName, null, phone, request.password());
        return createSession(user, servletRequest, user.getLastLoginAt(), request.device(), null, false);
    }

    /**
     * 创建账号但不签发浏览器会话；供注册接口与安装/管理流程复用。
     */
    @Transactional
    public User registerAccount(AuthRequests.Register request) {
        return createAccount(request.username(), request.nickname(), request.email(), request.password(),
                request.verificationCode(), true, true);
    }

    /**
     * 管理后台创建普通用户：仍由 NekoAuth 保存密码与身份，但跳过邮箱验证码。
     * 管理员权限已在调用方后台校验。
     */
    @Transactional
    public User createAccountForAdmin(String rawEmail, String password, String nickname) {
        return createAccount(null, nickname, rawEmail, password, null, false, false);
    }

    private User createAccount(String rawUsername, String rawNickname, String rawEmail, String password,
                               String verificationCode, boolean requireVerificationCode,
                               boolean enforceRegistrationPolicy) {
        passwordPolicy.validate(password);
        String requestedUsername = trimToNull(rawUsername);
        String username = requestedUsername == null
                ? generateUsername()
                : requestedUsername.toLowerCase(Locale.ROOT);
        String nickname = trimToNull(rawNickname);
        String email = normalizeEmail(rawEmail);
        String displayName = nickname == null ? defaultDisplayName(email) : nickname;
        validateNickname(displayName);
        if (enforceRegistrationPolicy) {
            settingsService.requireRegistrationAllowed(email);
        }

        if (userRepository.existsByUsername(username)) {
            throw ApiException.conflict("USERNAME_TAKEN", "该用户名已被使用");
        }
        if (userRepository.existsByEmail(email)) {
            throw ApiException.conflict("EMAIL_TAKEN", "该邮箱已被注册");
        }

        if (requireVerificationCode && emailVerificationService.isRequired()) {
            emailVerificationService.verifyAndConsume(
                    email, verificationCode, EmailVerificationPurpose.REGISTRATION);
        }

        return persistAccount(username, displayName, email, null, password);
    }

    private User persistAccount(String username, String displayName, String email, String phone, String password) {
        User user = new User();
        user.setUsername(username);
        user.setEmail(email);
        user.setPhone(phone);
        user.setDisplayName(displayName);
        user.setRegion(phone == null
                ? AccountRegionService.DEFAULT_REGION
                : accountRegions.regionForPhone(phone));
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setLastLoginAt(Instant.now());
        return userRepository.saveAndFlush(user);
    }

    @Transactional
    public LoginOutcome login(AuthRequests.Login request, HttpServletRequest servletRequest) {
        String clientKey = clientKey(servletRequest);
        rateLimiter.check(clientKey);

        User user;
        try {
            user = authenticateAccount(request.identifier(), request.password());
        } catch (ApiException exception) {
            rateLimiter.recordFailure(clientKey);
            recordAdminLoginFailure(request.identifier(), exception, servletRequest);
            throw exception;
        }

        int recentFailures = rateLimiter.failures(clientKey);
        ApiResponses.DeviceInfo device = deviceProfiles.capture(request.device(), servletRequest);
        boolean deviceTokenPresent = cookies.readDevice(servletRequest).isPresent();
        KnownDevice knownDevice = deviceTrust.find(user, servletRequest);
        LoginRiskService.RiskEvaluation risk = loginRisk.evaluate(
                user, device, deviceTokenPresent, knownDevice, recentFailures, servletRequest);
        rateLimiter.recordSuccess(clientKey);

        if (risk.blocked()) {
            recordAdminLoginFailure(user, "登录环境风险过高，已拒绝登录", servletRequest);
            throw ApiException.forbidden("LOGIN_RISK_BLOCKED", "当前登录环境存在风险，请稍后再试");
        }
        String deviceInfoJson = deviceProfiles.toJson(device);
        if (risk.stepUpRequired()) {
            LoginChallengeService.CreatedChallenge challenge = loginChallenges.create(
                    user, user.getLastLoginAt(), risk, deviceInfoJson, servletRequest);
            return new LoginOutcome(null, challenge.view());
        }
        boolean deletionCancelled = accountDeletion.cancelPendingForLogin(user);
        AuthResult result = createSession(
                user, servletRequest, user.getLastLoginAt(), deviceInfoJson, risk, false,
                deletionCancelled);
        recordAdminLogin(user, false, servletRequest);
        return new LoginOutcome(result, null);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public ApiResponses.LoginStepUp resendLoginChallenge(
            AuthRequests.LoginStepUpResend request, HttpServletRequest servletRequest) {
        return loginChallenges.resend(request.challengeId(), request.method(), servletRequest);
    }

    @Transactional
    public AuthResult completeLoginChallenge(
            AuthRequests.LoginStepUpVerify request, HttpServletRequest servletRequest) {
        LoginChallengeService.VerifiedLogin verified = loginChallenges.verifyAndConsume(
                request.challengeId(), request.code());
        User user = userRepository.findById(verified.userId())
                .filter(User::isEnabled)
                .orElseThrow(() -> ApiException.unauthorized(
                        "USER_NOT_FOUND", "用户不存在或已停用"));
        LoginRiskService.RiskEvaluation risk = new LoginRiskService.RiskEvaluation(
                verified.riskScore(), verified.riskLevel(), splitReasons(verified.riskReasons()),
                false, false);
        boolean deletionCancelled = accountDeletion.cancelPendingForLogin(user);
        AuthResult result = createSession(user, servletRequest, verified.authenticatedAt(),
                verified.deviceInfoJson(), risk, true, deletionCancelled);
        recordAdminLogin(user, true, servletRequest);
        return result;
    }

    /**
     * 校验账号口令并刷新最后登录时间，但不创建任何会话。
     * 供 Auth 自身登录接口复用，不创建浏览器会话。
     */
    @Transactional
    public User authenticateAccount(String rawIdentifier, String password) {
        String identifier = rawIdentifier.trim();
        User user = findLoginAccount(identifier).orElse(null);

        String passwordHash = user == null ? dummyPasswordHash : user.getPasswordHash();
        boolean passwordMatches = passwordEncoder.matches(password, passwordHash);
        if (user == null || !passwordMatches) {
            throw ApiException.unauthorized("INVALID_CREDENTIALS", "账号或密码错误");
        }
        if (!user.isEnabled()) {
            throw ApiException.forbidden("ACCOUNT_DISABLED", "该账户已被停用");
        }
        Instant now = Instant.now();
        if (user.isDeletionDue(now)) {
            throw ApiException.forbidden(
                    "ACCOUNT_DELETION_COMPLETED", "账号注销冷静期已结束，无法登录");
        }

        if (passwordEncoder.needsUpgrade(user.getPasswordHash())) {
            user.setPasswordHash(passwordEncoder.encode(password));
        }
        user.setLastLoginAt(now);
        return userRepository.saveAndFlush(user);
    }

    private Optional<User> findLoginAccount(String identifier) {
        if (identifier.contains("@")) {
            return userRepository.findByEmail(normalizeEmail(identifier));
        }
        if (SmsRegistrationService.isPhone(identifier)) {
            String phone = SmsRegistrationService.normalizePhone(identifier);
            if (identifier.startsWith("+86")) {
                return userRepository.findByPhone(phone);
            }
            // Keep existing numeric usernames reachable. +86 always selects the phone account.
            return userRepository.findByUsername(identifier).or(() -> userRepository.findByPhone(phone));
        }
        return userRepository.findByUsername(identifier.toLowerCase(Locale.ROOT));
    }

    @Transactional(noRollbackFor = ApiException.class)
    public AuthResult refresh(String rawRefreshToken, HttpServletRequest servletRequest) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw ApiException.unauthorized("REFRESH_REQUIRED", "登录状态已失效，请重新登录");
        }

        Instant now = Instant.now();
        RefreshToken stored = refreshTokenRepository.findByTokenHashForUpdate(hashToken(rawRefreshToken))
                .orElseThrow(() -> ApiException.unauthorized("INVALID_REFRESH", "登录状态已失效，请重新登录"));

        if (stored.getRevokedAt() != null) {
            String familyId = stored.getFamilyId() == null ? stored.getTokenHash() : stored.getFamilyId();
            refreshTokenRepository.revokeFamily(familyId, now);
            throw ApiException.unauthorized("REFRESH_REUSED", "检测到异常登录会话，请重新登录");
        }
        if (!stored.getExpiresAt().isAfter(now) || !stored.getUser().isEnabled()) {
            stored.setRevokedAt(now);
            throw ApiException.unauthorized("REFRESH_EXPIRED", "登录状态已过期，请重新登录");
        }

        stored.setRevokedAt(now);
        stored.setLastUsedAt(now);

        User user = stored.getUser();
        Instant authenticatedAt = stored.getAuthTime() == null
                ? (user.getLastLoginAt() == null ? now : user.getLastLoginAt())
                : stored.getAuthTime();
        String newRawToken = randomToken();
        String familyId = stored.getFamilyId() == null ? stored.getTokenHash() : stored.getFamilyId();
        RefreshToken refreshed = new RefreshToken(
                user,
                hashToken(newRawToken),
                authenticatedAt,
                now.plus(properties.jwt().refreshTtl()),
                clientIp(servletRequest),
                truncate(servletRequest.getHeader("User-Agent"), 512),
                stored.getDeviceInfo(),
                familyId
        );
        refreshed.setRisk(stored.getRiskScore(), stored.getRiskLevel(), stored.getRiskReasons());
        refreshed.setLoginLocation(stored.getLoginCountryCode(), stored.getLoginCountryName(),
                stored.getLoginRegion(), stored.getLoginCity(), stored.getLoginLatitude(),
                stored.getLoginLongitude(), stored.getLoginAsn(), stored.getLoginAsnOrganization());
        refreshTokenRepository.save(refreshed);

        return authResult(user, newRawToken, authenticatedAt, familyId, null);
    }

    @Transactional
    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        refreshTokenRepository.findByTokenHash(hashToken(rawRefreshToken))
                .filter(token -> token.getRevokedAt() == null)
                .ifPresent(token -> revokeSessionFamily(token, Instant.now()));
    }

    /** 第一方子域通过父域共享会话句柄解析当前登录用户。 */
    @Transactional(readOnly = true)
    public Optional<User> findUserBySsoSession(String sessionFamilyId) {
        if (sessionFamilyId == null || sessionFamilyId.isBlank()) {
            return Optional.empty();
        }
        return refreshTokenRepository
                .findFirstByFamilyIdAndRevokedAtIsNullAndExpiresAtAfterOrderByCreatedAtDesc(
                        sessionFamilyId, Instant.now())
                .map(RefreshToken::getUser)
                .filter(User::isEnabled);
    }

    /** 第一方子域退出时撤销整个浏览器会话族。 */
    @Transactional
    public void revokeSsoSession(String sessionFamilyId) {
        if (sessionFamilyId != null && !sessionFamilyId.isBlank()) {
            revokeSessionFamily(sessionFamilyId, Instant.now());
        }
    }

    @Transactional(readOnly = true)
    public ApiResponses.User me(Long userId) {
        return ApiResponses.User.from(requireUser(userId));
    }

    @Transactional
    public ApiResponses.User updateProfile(Long userId, AuthRequests.UpdateProfile request) {
        User user = requireUser(userId);
        String nickname = request.nickname().trim();
        validateNickname(nickname);
        user.setDisplayName(nickname);
        return ApiResponses.User.from(userRepository.saveAndFlush(user));
    }

    @Transactional
    public ApiResponses.User updateAccountRegion(Long userId, AuthRequests.UpdateAccountRegion request) {
        User user = requireUser(userId);
        String requested = accountRegions.normalize(request.region());
        if (user.getPhone() != null) {
            String locked = accountRegions.regionForPhone(user.getPhone());
            if (!locked.equals(requested)) {
                throw ApiException.conflict(
                        "ACCOUNT_REGION_LOCKED",
                        "已绑定手机号，账号地区已锁定为" + accountRegions.displayName(locked));
            }
            user.setRegion(locked);
        } else {
            user.setRegion(requested);
        }
        return ApiResponses.User.from(userRepository.saveAndFlush(user));
    }

    public List<ApiResponses.AccountRegionOption> accountRegions() {
        return accountRegions.options();
    }

    @Transactional
    public void updateNicknameByEmail(String rawEmail, AuthRequests.UpdateProfile request) {
        User user = userRepository.findByEmail(normalizeEmail(rawEmail))
                .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "用户不存在"));
        updateProfile(user.getId(), request);
    }

    @Transactional
    public void changePassword(Long userId, AuthRequests.ChangePassword request) {
        passwordPolicy.validate(request.newPassword());
        User user = requireUser(userId);
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw ApiException.badRequest("INVALID_CURRENT_PASSWORD", "当前密码不正确");
        }
        if (passwordEncoder.matches(request.newPassword(), user.getPasswordHash())) {
            throw ApiException.badRequest("PASSWORD_UNCHANGED", "新密码不能与当前密码相同");
        }
        replacePassword(user, request.newPassword());
    }

    @Transactional
    public void changePasswordByEmail(String rawEmail, AuthRequests.ChangePassword request) {
        User user = userRepository.findByEmail(normalizeEmail(rawEmail))
                .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "用户不存在"));
        changePassword(user.getId(), request);
    }

    /**
     * 管理员重置普通用户密码。管理员权限由调用它的管理后台校验；这里只负责统一改密与撤销会话。
     */
    @Transactional
    public void setPasswordByEmail(String rawEmail, String newPassword) {
        passwordPolicy.validate(newPassword);
        User user = userRepository.findByEmail(normalizeEmail(rawEmail))
                .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "用户不存在"));
        replacePassword(user, newPassword);
    }

    private void replacePassword(User user, String newPassword) {
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.incrementTokenVersion();
        userRepository.saveAndFlush(user);
        revokeSessionsAndOAuthGrants(user.getId());
        deviceTrust.revokeTrust(user.getId());
    }

    public EmailVerificationService.CodeDelivery sendPasswordResetCode(String email) {
        return emailVerificationService.sendPasswordResetCode(email);
    }

    @Transactional
    public void resetPassword(AuthRequests.ResetPassword request) {
        passwordPolicy.validate(request.newPassword());
        String email = normalizeEmail(request.email());
        emailVerificationService.verifyAndConsume(
                email, request.code(), EmailVerificationPurpose.PASSWORD_RESET);

        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> ApiException.badRequest(
                        "PASSWORD_RESET_INVALID", "邮箱或验证码不正确"));
        resetVerifiedPassword(user, request.newPassword());
    }

    @Transactional
    public void resetPasswordByPhone(AuthRequests.ResetPhonePassword request) {
        passwordPolicy.validate(request.newPassword());
        String phone = SmsRegistrationService.normalizePhone(request.phone());
        User user = userRepository.findByPhone(phone).filter(User::isEnabled)
                .orElseThrow(() -> ApiException.badRequest(
                        "SMS_CODE_INVALID", "短信验证码不正确或已过期"));
        smsRegistrationService.verifyPasswordResetCode(phone, request.code(), user.getId());
        resetVerifiedPassword(user, request.newPassword());
    }

    private void resetVerifiedPassword(User user, String newPassword) {
        if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            throw ApiException.badRequest("PASSWORD_UNCHANGED", "新密码不能与当前密码相同");
        }

        replacePassword(user, newPassword);
    }

    @Transactional(readOnly = true)
    public List<ApiResponses.Session> sessions(Long userId, String currentRefreshToken) {
        String currentHash = currentRefreshToken == null || currentRefreshToken.isBlank()
                ? null : hashToken(currentRefreshToken);
        return refreshTokenRepository
                .findAllByUserIdAndRevokedAtIsNullAndExpiresAtAfterOrderByCreatedAtDesc(userId, Instant.now())
                .stream()
                .map(token -> {
                    ApiResponses.DeviceInfo device = deviceProfiles.fromJson(token.getDeviceInfo());
                    return new ApiResponses.Session(
                            token.getId(), sessionLocation(token), token.getIpAddress(), token.getUserAgent(),
                            device == null ? null : device.summary(), token.getCreatedAt(),
                            token.getLastUsedAt(), token.getExpiresAt(), token.getTokenHash().equals(currentHash));
                })
                .toList();
    }

    private String sessionLocation(RefreshToken token) {
        String country = token.getLoginCountryName();
        String region = token.getLoginRegion();
        if (country == null || country.isBlank()) {
            IpGeoService.IpLocation resolved = ipGeo.resolve(token.getIpAddress());
            country = resolved.countryName();
            region = resolved.region();
        }
        if ("本地".equals(country)) return "本地";
        if (country == null || country.isBlank()) return "未知位置";
        if (region == null || region.isBlank() || country.contains(region)) return country;
        return country + " · " + region;
    }

    /**
     * 读取浏览器当前有效的登录会话。供 OIDC 登出关联 {@code id_token_hint} 与
     * 当前浏览器用户使用；不刷新会话，也不延长有效期。
     */
    @Transactional(readOnly = true)
    public Optional<ActiveSession> findActiveSession(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return Optional.empty();
        }
        Instant now = Instant.now();
        return refreshTokenRepository.findByTokenHash(hashToken(rawRefreshToken))
                .filter(token -> token.isActive(now))
                .filter(token -> token.getUser().isEnabled())
                .map(token -> new ActiveSession(
                        token.getUser().getId(), token.getAuthTime(), token.getId()));
    }

    @Transactional
    public boolean revokeSession(Long userId, Long sessionId, String currentRefreshToken) {
        RefreshToken token = refreshTokenRepository.findByIdAndUserId(sessionId, userId)
                .orElseThrow(() -> ApiException.notFound("SESSION_NOT_FOUND", "会话不存在"));
        if (token.getRevokedAt() != null) {
            return false;
        }
        revokeSessionFamily(token, Instant.now());
        String currentHash = currentRefreshToken == null || currentRefreshToken.isBlank()
                ? null : hashToken(currentRefreshToken);
        return token.getTokenHash().equals(currentHash);
    }

    @Transactional
    public void revokeAllSessions(Long userId) {
        revokeSessionsAndOAuthGrants(userId);
    }

    private void revokeSessionsAndOAuthGrants(Long userId) {
        Instant now = Instant.now();
        refreshTokenRepository.revokeAllForUser(userId, now);
        oauthRefreshTokenRepository.revokeAllForUser(userId, now);
    }

    private void revokeSessionFamily(RefreshToken token, Instant now) {
        if (token.getFamilyId() == null || token.getFamilyId().isBlank()) {
            token.setRevokedAt(now);
            return;
        }
        revokeSessionFamily(token.getFamilyId(), now);
    }

    private void revokeSessionFamily(String familyId, Instant now) {
        refreshTokenRepository.revokeFamily(familyId, now);
        oauthRefreshTokenRepository.revokeByAuthSessionFamilyId(familyId, now);
    }

    @Scheduled(cron = "0 23 4 * * *")
    @Transactional
    public void deleteStaleSessions() {
        refreshTokenRepository.deleteStale(Instant.now().minus(STALE_SESSION_RETENTION));
    }

    private AuthResult createSession(User user, HttpServletRequest request, Instant authenticatedAt,
                                     AuthRequests.DeviceProfile device,
                                     LoginRiskService.RiskEvaluation risk, boolean verifiedByStepUp) {
        ApiResponses.DeviceInfo captured = deviceProfiles.capture(device, request);
        return createSession(user, request, authenticatedAt, deviceProfiles.toJson(captured),
                risk, verifiedByStepUp);
    }

    private AuthResult createSession(User user, HttpServletRequest request, Instant authenticatedAt,
                                     String deviceInfoJson, LoginRiskService.RiskEvaluation risk,
                                     boolean verifiedByStepUp) {
        return createSession(user, request, authenticatedAt, deviceInfoJson, risk, verifiedByStepUp, false);
    }

    private AuthResult createSession(User user, HttpServletRequest request, Instant authenticatedAt,
                                     String deviceInfoJson, LoginRiskService.RiskEvaluation risk,
                                     boolean verifiedByStepUp, boolean deletionCancelled) {
        String rawToken = randomToken();
        String familyId = UUID.randomUUID().toString();
        ApiResponses.DeviceInfo device = deviceProfiles.fromJson(deviceInfoJson);
        DeviceTrustService.DeviceResolution deviceResolution = deviceTrust.record(
                user, request, device, verifiedByStepUp);
        String ipAddress = clientIp(request);
        IpGeoService.IpLocation location = ipGeo.resolve(ipAddress);
        RefreshToken refreshToken = new RefreshToken(
                user,
                hashToken(rawToken),
                authenticatedAt,
                Instant.now().plus(properties.jwt().refreshTtl()),
                ipAddress,
                truncate(request.getHeader("User-Agent"), 512),
                deviceInfoJson,
                familyId
        );
        if (risk != null) {
            refreshToken.setRisk(risk.score(), risk.level(), risk.reasonText());
        }
        refreshToken.setLoginLocation(location.countryCode(), location.countryName(),
                location.region(), location.city(), location.latitude(), location.longitude(),
                location.asn(), location.organization());
        refreshTokenRepository.save(refreshToken);
        return authResult(user, rawToken, authenticatedAt, familyId,
                deviceResolution.newToken(), deletionCancelled);
    }

    private AuthResult authResult(User user, String rawRefreshToken, Instant authenticatedAt,
                                  String sessionId, String deviceToken) {
        return authResult(user, rawRefreshToken, authenticatedAt, sessionId, deviceToken, false);
    }

    private AuthResult authResult(User user, String rawRefreshToken, Instant authenticatedAt,
                                  String sessionId, String deviceToken, boolean deletionCancelled) {
        JwtService.IssuedToken accessToken = jwtService.issue(user, authenticatedAt, sessionId);
        long expiresIn = Math.max(0, Duration.between(Instant.now(), accessToken.expiresAt()).toSeconds());
        ApiResponses.Auth auth = new ApiResponses.Auth(
                accessToken.value(), "Bearer", expiresIn, ApiResponses.User.from(user),
                deletionCancelled ? Boolean.TRUE : null);
        return new AuthResult(auth, rawRefreshToken, sessionId, deviceToken, deletionCancelled);
    }

    private User requireUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("USER_NOT_FOUND", "用户不存在"));
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String defaultDisplayName(String email) {
        int separator = email.indexOf('@');
        String localPart = (separator > 0 ? email.substring(0, separator) : email).strip();
        if (localPart.isEmpty()) {
            localPart = "Neko";
        }
        if (localPart.codePointCount(0, localPart.length()) <= 20) {
            return localPart;
        }
        return localPart.substring(0, localPart.offsetByCodePoints(0, 20));
    }

    private String generateUsername() {
        for (int attempt = 0; attempt < 16; attempt++) {
            byte[] random = new byte[8];
            SECURE_RANDOM.nextBytes(random);
            String candidate = "neko_" + HexFormat.of().formatHex(random);
            if (!userRepository.existsByUsername(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Unable to allocate a unique username");
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static void validateNickname(String nickname) {
        String error = NicknameValidator.validate(nickname);
        if (error != null) {
            throw ApiException.badRequest("INVALID_NICKNAME", error);
        }
    }

    private static List<String> splitReasons(String value) {
        if (value == null || value.isBlank()) return List.of();
        return java.util.Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(reason -> !reason.isEmpty())
                .toList();
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String hashToken(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String clientIp(HttpServletRequest request) {
        return truncate(clientIps.resolve(request), 64);
    }

    private String clientKey(HttpServletRequest request) {
        return clientIp(request);
    }

    private void recordAdminLogin(User user, boolean verifiedByStepUp, HttpServletRequest request) {
        if (!isAdmin(user)) return;
        String details = verifiedByStepUp
                ? "管理员完成二次验证后登录后台"
                : "管理员通过密码验证登录后台";
        auditLogs.record(user.getId(), user.getUsername(), "管理员登录", user.getId(),
                user.getUsername(), details, clientIp(request));
    }

    private void recordAdminLoginFailure(String identifier, ApiException exception,
                                         HttpServletRequest request) {
        User user = findLoginAccount(identifier).orElse(null);
        if (!isAdmin(user)) return;
        String details = "ACCOUNT_DISABLED".equals(exception.getCode())
                ? "管理员登录失败：账户已停用"
                : "管理员登录失败：账号或密码错误";
        recordAdminLoginFailure(user, details, request);
    }

    private void recordAdminLoginFailure(User user, String details, HttpServletRequest request) {
        if (!isAdmin(user)) return;
        auditLogs.record(user.getId(), user.getUsername(), "管理员登录失败", user.getId(),
                user.getUsername(), details, clientIp(request));
    }

    private static boolean isAdmin(User user) {
        return user != null && (user.getRole() == Role.ADMIN || user.getRole() == Role.SUPER_ADMIN);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    public record AuthResult(ApiResponses.Auth auth, String refreshToken, String sessionId,
                             String deviceToken, boolean deletionCancelled) {
        public AuthResult(ApiResponses.Auth auth, String refreshToken, String sessionId) {
            this(auth, refreshToken, sessionId, null, false);
        }

        public AuthResult(ApiResponses.Auth auth, String refreshToken, String sessionId,
                          String deviceToken) {
            this(auth, refreshToken, sessionId, deviceToken, false);
        }
    }

    public record LoginOutcome(AuthResult auth, ApiResponses.LoginStepUp stepUp) {
    }

    public record ActiveSession(Long userId, Instant authenticatedAt, Long sessionId) {
    }
}
