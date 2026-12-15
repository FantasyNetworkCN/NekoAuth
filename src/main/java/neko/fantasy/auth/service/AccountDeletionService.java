package neko.fantasy.auth.service;

import neko.fantasy.auth.domain.User;
import neko.fantasy.auth.dto.ApiResponses;
import neko.fantasy.auth.exception.ApiException;
import neko.fantasy.auth.oauth.OAuthAuthorizationCodeRepository;
import neko.fantasy.auth.oauth.OAuthConsentRepository;
import neko.fantasy.auth.oauth.OAuthRefreshTokenRepository;
import neko.fantasy.auth.repository.EmailVerificationCodeRepository;
import neko.fantasy.auth.repository.EmailVerificationSendLimitRepository;
import neko.fantasy.auth.repository.KnownDeviceRepository;
import neko.fantasy.auth.repository.LoginChallengeRepository;
import neko.fantasy.auth.repository.RefreshTokenRepository;
import neko.fantasy.auth.repository.SmsRegistrationChallengeRepository;
import neko.fantasy.auth.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Service
public class AccountDeletionService {

    public static final Duration GRACE_PERIOD = Duration.ofDays(80);

    private static final Logger log = LoggerFactory.getLogger(AccountDeletionService.class);
    private static final int PURGE_BATCH_SIZE = 100;

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final OAuthRefreshTokenRepository oauthRefreshTokens;
    private final OAuthAuthorizationCodeRepository oauthAuthorizationCodes;
    private final OAuthConsentRepository oauthConsents;
    private final KnownDeviceRepository knownDevices;
    private final LoginChallengeRepository loginChallenges;
    private final EmailVerificationCodeRepository emailCodes;
    private final EmailVerificationSendLimitRepository emailSendLimits;
    private final SmsRegistrationChallengeRepository smsChallenges;
    private final EmailVerificationService emailVerification;
    private final SmsRegistrationService smsVerification;
    private final RegistrationCaptchaService captchas;
    private final AvatarService avatarService;
    private final TransactionTemplate transactionTemplate;

    public AccountDeletionService(
            UserRepository users,
            RefreshTokenRepository refreshTokens,
            OAuthRefreshTokenRepository oauthRefreshTokens,
            OAuthAuthorizationCodeRepository oauthAuthorizationCodes,
            OAuthConsentRepository oauthConsents,
            KnownDeviceRepository knownDevices,
            LoginChallengeRepository loginChallenges,
            EmailVerificationCodeRepository emailCodes,
            EmailVerificationSendLimitRepository emailSendLimits,
            SmsRegistrationChallengeRepository smsChallenges,
            EmailVerificationService emailVerification,
            SmsRegistrationService smsVerification,
            RegistrationCaptchaService captchas,
            AvatarService avatarService,
            PlatformTransactionManager transactionManager
    ) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.oauthRefreshTokens = oauthRefreshTokens;
        this.oauthAuthorizationCodes = oauthAuthorizationCodes;
        this.oauthConsents = oauthConsents;
        this.knownDevices = knownDevices;
        this.loginChallenges = loginChallenges;
        this.emailCodes = emailCodes;
        this.emailSendLimits = emailSendLimits;
        this.smsChallenges = smsChallenges;
        this.emailVerification = emailVerification;
        this.smsVerification = smsVerification;
        this.captchas = captchas;
        this.avatarService = avatarService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public ApiResponses.VerificationCodeSent sendVerificationCode(
            Long userId, String requestedMethod, String captchaId, String captchaAnswer, String clientIp
    ) {
        User user = requireEnabled(users.findById(userId).orElse(null));
        String method = normalizeMethod(requestedMethod);
        if ("email".equals(method)) {
            if (!StringUtils.hasText(user.getEmail())) {
                throw ApiException.conflict("EMAIL_NOT_BOUND", "当前账户未绑定邮箱");
            }
        } else if (!StringUtils.hasText(user.getPhone())) {
            throw ApiException.conflict("PHONE_NOT_BOUND", "当前账户未绑定手机号");
        }

        captchas.verifyAndConsume(captchaId, captchaAnswer);
        if ("email".equals(method)) {
            EmailVerificationService.CodeDelivery delivery =
                    emailVerification.sendAccountCancellationCode(user.getEmail(), user.getId());
            return new ApiResponses.VerificationCodeSent(
                    delivery.message(), delivery.expiresInSeconds(), delivery.resendAfterSeconds());
        }
        return smsVerification.sendAccountCancellationCode(
                user.getPhone(), clientIp, user.getId());
    }

    @Transactional
    public void requestCancellation(Long userId, String requestedMethod, String verificationCode) {
        User user = requireEnabledForUpdate(userId);
        if (user.hasPendingDeletion()) {
            throw ApiException.conflict(
                    "ACCOUNT_CANCELLATION_PENDING", "该账户已经提交注销申请");
        }

        String method = normalizeMethod(requestedMethod);
        if ("email".equals(method)) {
            if (!StringUtils.hasText(user.getEmail())) {
                throw ApiException.conflict("EMAIL_NOT_BOUND", "当前账户未绑定邮箱");
            }
            emailVerification.verifyAccountCancellationCode(
                    user.getEmail(), verificationCode, user.getId());
        } else {
            if (!StringUtils.hasText(user.getPhone())) {
                throw ApiException.conflict("PHONE_NOT_BOUND", "当前账户未绑定手机号");
            }
            smsVerification.verifyAccountCancellationCode(
                    user.getPhone(), verificationCode, user.getId());
        }

        Instant now = Instant.now();
        user.scheduleDeletion(now, now.plus(GRACE_PERIOD));
        user.incrementTokenVersion();
        users.saveAndFlush(user);

        refreshTokens.revokeAllForUser(userId, now);
        oauthRefreshTokens.revokeAllForUser(userId, now);
        loginChallenges.deleteAllByUserId(userId);
    }

    /**
     * 注销冷静期内完成一次新的登录后取消注销。调用方必须位于登录事务中。
     */
    @Transactional
    public boolean cancelPendingForLogin(User user) {
        if (user == null || user.getDeletionScheduledAt() == null) {
            return false;
        }
        User locked = users.findByIdForUpdate(user.getId())
                .filter(User::isEnabled)
                .orElseThrow(() -> ApiException.unauthorized(
                        "USER_NOT_FOUND", "用户不存在或已停用"));
        if (locked.getDeletionScheduledAt() == null) {
            return false;
        }
        Instant now = Instant.now();
        if (!locked.getDeletionScheduledAt().isAfter(now)) {
            throw ApiException.forbidden(
                    "ACCOUNT_DELETION_COMPLETED", "账号注销冷静期已结束，无法登录");
        }
        locked.cancelDeletion();
        users.saveAndFlush(locked);
        return true;
    }

    @Scheduled(fixedDelay = 60_000)
    public void purgeExpiredAccounts() {
        Instant now = Instant.now();
        List<Long> dueUserIds = users.findDueDeletionIds(now, PageRequest.of(0, PURGE_BATCH_SIZE));
        for (Long userId : dueUserIds) {
            try {
                transactionTemplate.executeWithoutResult(status -> purgeOne(userId, now));
            } catch (RuntimeException exception) {
                log.error("永久删除已注销账户失败，userId={}", userId, exception);
            }
        }
    }

    private void purgeOne(Long userId, Instant now) {
        User user = users.findByIdForUpdate(userId).orElse(null);
        if (user == null || user.getDeletionScheduledAt() == null
                || user.getDeletionScheduledAt().isAfter(now)) {
            return;
        }

        String email = user.getEmail();
        String phone = user.getPhone();
        String avatarFile = user.getAvatarFile();
        oauthAuthorizationCodes.deleteAllByUserId(userId);
        oauthRefreshTokens.deleteAllByUserId(userId);
        oauthConsents.deleteAllByUserId(userId);
        refreshTokens.deleteAllByUserId(userId);
        knownDevices.deleteAllByUserId(userId);
        loginChallenges.deleteAllByUserId(userId);
        if (StringUtils.hasText(email)) {
            emailCodes.deleteByEmail(email);
            emailSendLimits.deleteByEmail(email);
        }
        emailCodes.deleteByBindingUserId(userId);
        if (StringUtils.hasText(phone)) {
            smsChallenges.deleteByPhone(phone);
        }
        smsChallenges.deleteAllForUser(userId);

        avatarService.deleteStoredAvatarAfterCommit(avatarFile);
        users.delete(user);
        users.flush();
    }

    private User requireEnabledForUpdate(Long userId) {
        return requireEnabled(users.findByIdForUpdate(userId).orElse(null));
    }

    private static User requireEnabled(User user) {
        if (user == null || !user.isEnabled()) {
            throw ApiException.forbidden("ACCOUNT_UNAVAILABLE", "当前账户不可用");
        }
        return user;
    }

    private static String normalizeMethod(String method) {
        if ("email".equals(method) || "sms".equals(method)) {
            return method;
        }
        throw ApiException.badRequest("UNSUPPORTED_VERIFICATION_METHOD", "不支持的验证方式");
    }
}
