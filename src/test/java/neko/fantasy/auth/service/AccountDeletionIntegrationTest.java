package neko.fantasy.auth.service;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import neko.fantasy.auth.domain.User;
import neko.fantasy.auth.repository.SmsRegistrationChallengeRepository;
import neko.fantasy.auth.repository.UserRepository;
import neko.fantasy.auth.settings.MailSecurity;
import neko.fantasy.auth.settings.MailService;
import neko.fantasy.auth.settings.SettingsRequests;
import neko.fantasy.auth.settings.SettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:account_cancellation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@AutoConfigureMockMvc
class AccountDeletionIntegrationTest {

    private static final String PASSWORD = "Password123";

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired UserPasswordEncoder passwords;
    @Autowired RegistrationCaptchaService captchas;
    @Autowired SettingsService settings;
    @Autowired AccountDeletionService accountDeletion;
    @Autowired SmsRegistrationChallengeRepository smsChallenges;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean MailService mail;
    @MockitoBean DypnsSmsClient sms;

    @BeforeEach
    void configureDelivery() {
        settings.update(new SettingsRequests.Update("NekoAuth", true, List.of("gmail.com"),
                new SettingsRequests.Smtp(true, "smtp.example.test", 587, "", null, false, MailSecurity.STARTTLS,
                        false, "auth@example.test", "NekoAuth", 10000, 10000, 10000),
                new SettingsRequests.Sms(true, "test-key", "test-secret", false,
                        "test-sign", "test-template", null, null, null)));
    }

    @Test
    void emailCancellationRevokesSessionsAndLoginWithinGracePeriodCancelsIt() throws Exception {
        String username = "cancel_email";
        String email = "cancel-email@gmail.com";
        Long userId = createAccount(username, email, null);
        MvcResult firstLogin = login(email).andExpect(status().isOk()).andReturn();
        MvcResult secondLogin = login(email).andExpect(status().isOk()).andReturn();
        String firstToken = JsonPath.read(firstLogin.getResponse().getContentAsString(), "$.accessToken");
        String secondToken = JsonPath.read(secondLogin.getResponse().getContentAsString(), "$.accessToken");
        Cookie firstCookie = firstLogin.getResponse().getCookie("refresh_token");
        Cookie secondCookie = secondLogin.getResponse().getCookie("refresh_token");
        assertThat(firstCookie).isNotNull();
        assertThat(secondCookie).isNotNull();

        var captcha = captchas.issue();
        sendCancellationCode(firstToken, "email", captcha)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resendAfterSeconds").value(60));

        var code = ArgumentCaptor.forClass(String.class);
        verify(mail).sendAccountCancellationCode(
                eq(email), any(SettingsService.SmtpConfig.class), code.capture(), any(Duration.class));

        mvc.perform(post("/api/auth/password/reset").contentType(MediaType.APPLICATION_JSON).content("""
                {"email":"%s","code":"%s","newPassword":"NewPassword123"}
                """.formatted(email, code.getValue())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EMAIL_VERIFICATION_INVALID"));

        String wrongCode = "000000".equals(code.getValue()) ? "111111" : "000000";
        deleteAccount(firstToken, "email", wrongCode)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EMAIL_VERIFICATION_INVALID"));
        assertThat(users.findById(userId).orElseThrow().hasPendingDeletion()).isFalse();

        deleteAccount(firstToken, "email", code.getValue())
                .andExpect(status().isNoContent())
                .andExpect(cookie().maxAge("refresh_token", 0));

        User pending = users.findById(userId).orElseThrow();
        assertThat(pending.getDeletionRequestedAt()).isNotNull();
        assertThat(pending.getDeletionScheduledAt()).isNotNull();
        assertThat(Duration.between(
                pending.getDeletionRequestedAt(), pending.getDeletionScheduledAt()))
                .isEqualTo(AccountDeletionService.GRACE_PERIOD);

        mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + firstToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + secondToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/refresh").cookie(firstCookie))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/refresh").cookie(secondCookie))
                .andExpect(status().isUnauthorized());

        login(email, "WrongPassword123")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        assertThat(users.findById(userId).orElseThrow().hasPendingDeletion()).isTrue();

        login(email)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletionCancelled").value(true));
        User restored = users.findById(userId).orElseThrow();
        assertThat(restored.getDeletionRequestedAt()).isNull();
        assertThat(restored.getDeletionScheduledAt()).isNull();

        login(email)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletionCancelled").doesNotExist());
    }

    @Test
    void smsCancellationUsesTemplate100001AndAccountScopedCode() throws Exception {
        String username = "cancel_sms";
        String localPhone = "13900009001";
        String phone = "+86" + localPhone;
        Long userId = createAccount(username, null, phone);
        MvcResult login = login(localPhone).andExpect(status().isOk()).andReturn();
        String token = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");

        sendCancellationCode(token, "email", captchas.issue())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_BOUND"));

        sendCancellationCode(token, "sms", captchas.issue())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resendAfterSeconds").value(60));
        var outId = ArgumentCaptor.forClass(String.class);
        verify(sms).send(any(SettingsService.SmsConfig.class), eq(phone), outId.capture(), eq("100001"));

        when(sms.verify(any(SettingsService.SmsConfig.class), eq(phone), eq(outId.getValue()), eq("123456")))
                .thenReturn(true);
        deleteAccount(token, "sms", "123456")
                .andExpect(status().isNoContent());

        User pending = users.findById(userId).orElseThrow();
        assertThat(pending.getDeletionScheduledAt()).isAfter(Instant.now().plus(AccountDeletionService.GRACE_PERIOD)
                .minusSeconds(5));
        assertThat(smsChallenges.findById(phone).orElseThrow().getOutId()).isNull();
    }

    @Test
    void expiredGracePeriodBlocksLoginAndPurgeRemovesAccountData() throws Exception {
        String username = "cancel_purge";
        String email = "cancel-purge@gmail.com";
        Long userId = createAccount(username, email, null);
        MvcResult login = login(email).andExpect(status().isOk()).andReturn();
        String token = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");

        User account = users.findById(userId).orElseThrow();
        Instant now = Instant.now();
        account.scheduleDeletion(now.minus(Duration.ofDays(81)), now.minus(Duration.ofDays(1)));
        users.saveAndFlush(account);

        login(email)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DELETION_COMPLETED"));
        assertThat(users.findById(userId)).isPresent();
        assertThat(count("refresh_tokens", userId)).isPositive();
        assertThat(count("known_devices", userId)).isPositive();

        accountDeletion.purgeExpiredAccounts();

        assertThat(users.findById(userId)).isEmpty();
        assertThat(count("refresh_tokens", userId)).isZero();
        assertThat(count("known_devices", userId)).isZero();
        assertThat(count("login_challenges", userId)).isZero();

        User future = new User();
        future.setUsername("cancel_future");
        future.setEmail("cancel-future@gmail.com");
        future.setDisplayName("future");
        future.setPasswordHash(passwords.encode(PASSWORD));
        Instant futureNow = Instant.now();
        future.scheduleDeletion(futureNow, futureNow.plus(Duration.ofHours(1)));
        future = users.saveAndFlush(future);
        Long futureId = future.getId();

        accountDeletion.purgeExpiredAccounts();
        assertThat(users.findById(futureId)).isPresent();
    }

    private Long createAccount(String username, String email, String phone) {
        User user = new User();
        user.setUsername(username);
        user.setEmail(email);
        user.setPhone(phone);
        user.setDisplayName(username);
        user.setPasswordHash(passwords.encode(PASSWORD));
        return users.saveAndFlush(user).getId();
    }

    private ResultActions login(String identifier) throws Exception {
        return login(identifier, PASSWORD);
    }

    private ResultActions login(String identifier, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("""
                {"identifier":"%s","password":"%s"}
                """.formatted(identifier, password)));
    }

    private ResultActions sendCancellationCode(
            String token, String method, RegistrationCaptchaService.IssuedCaptcha captcha
    ) throws Exception {
        return mvc.perform(post("/api/auth/me/cancellation/code")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"method":"%s","captchaId":"%s","captchaAnswer":"%s"}
                        """.formatted(method, captcha.id(), captcha.answer())));
    }

    private ResultActions deleteAccount(String token, String method, String code) throws Exception {
        return mvc.perform(delete("/api/auth/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"method":"%s","verificationCode":"%s"}
                        """.formatted(method, code)));
    }

    private int count(String table, Long userId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from " + table + " where user_id = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }
}
