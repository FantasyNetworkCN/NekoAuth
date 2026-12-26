package neko.fantasy.auth;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import neko.fantasy.auth.domain.AuditLog;
import neko.fantasy.auth.domain.RefreshToken;
import neko.fantasy.auth.domain.Role;
import neko.fantasy.auth.domain.User;
import neko.fantasy.auth.repository.AuditLogRepository;
import neko.fantasy.auth.repository.RefreshTokenRepository;
import neko.fantasy.auth.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthFlowIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Test
    void productionOriginCanSubmitLoginRequest() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .header(HttpHeaders.ORIGIN, "https://auth.nekocore.cn")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"cors-probe@example.com","password":"WrongPass123"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN,
                        "https://auth.nekocore.cn"));
    }

    @Test
    void structuredDeviceProfileIsStoredAndReturnedWithSessions() throws Exception {
        String username = "device_" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult registration = mockMvc.perform(post("/api/auth/register")
                        .header("Sec-CH-UA-Platform", "\"Android\"")
                        .header("Sec-CH-UA-Platform-Version", "\"15.0.0\"")
                        .header("Sec-CH-UA-Model", "\"Pixel 9\"")
                        .header("Sec-CH-UA-Form-Factors", "\"Mobile\"")
                        .header("Sec-CH-UA-Arch", "\"arm64\"")
                        .header("Sec-CH-UA-Bitness", "\"64\"")
                        .header("Accept-Language", "zh-CN,zh;q=0.9")
                        .header("Via", "1.1 test-proxy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"%s",
                                  "email":"%s@gmail.com",
                                  "password":"Password123",
                                  "device":{
                                    "type":"mobile",
                                    "typeConfidence":"high",
                                    "formFactor":"Mobile",
                                    "platform":"Android",
                                    "platformVersion":"15",
                                    "platformConfidence":"high",
                                    "architecture":"arm64",
                                    "bitness":"64",
                                    "model":"Pixel 9",
                                    "modelSource":"client_hint",
                                    "browser":"Chrome",
                                    "browserVersion":"141.0",
                                    "screen":"1080×2400 px",
                                    "screenCss":"360×800",
                                    "screenAvailable":"360×780",
                                    "viewport":"360×760",
                                    "orientation":"portrait-primary",
                                    "colorDepth":24,
                                    "pixelRatio":3,
                                    "refreshRate":120,
                                    "multipleScreens":false,
                                    "displayMode":"browser",
                                    "timezone":"Asia/Shanghai",
                                    "languages":"zh-CN, en-US",
                                    "touch":true,
                                    "maxTouchPoints":5,
                                    "pointer":"coarse",
                                    "hover":false,
                                    "deviceMemory":8,
                                    "hardwareConcurrency":8,
                                    "gpuVendor":"Qualcomm",
                                    "gpuRenderer":"Adreno 750",
                                    "batteryLevel":0.73,
                                    "batteryCharging":false,
                                    "connectionType":"cellular",
                                    "effectiveType":"4g",
                                    "downlinkMbps":30.5,
                                    "rttMs":50,
                                    "saveData":false,
                                    "webdriver":false,
                                    "typeEvidence":"android_mobile",
                                    "platformEvidence":"client_hints",
                                    "source":"client_hints+capabilities"
                                  }
                                }
                                """.formatted(username, username)))
                .andExpect(status().isCreated())
                .andExpect(header().string("Accept-CH",
                        "Sec-CH-UA-Platform-Version, Sec-CH-UA-Model, Sec-CH-UA-Form-Factors, "
                                + "Sec-CH-UA-Arch, Sec-CH-UA-Bitness, Sec-CH-UA-Full-Version-List, "
                                + "Sec-CH-UA-WoW64"))
                .andReturn();

        Long userId = ((Number) JsonPath.read(
                registration.getResponse().getContentAsString(), "$.user.id")).longValue();
        String accessToken = JsonPath.read(
                registration.getResponse().getContentAsString(), "$.accessToken");
        Cookie refreshCookie = registration.getResponse().getCookie("refresh_token");
        assertThat(refreshCookie).isNotNull();

        mockMvc.perform(get("/api/auth/sessions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .cookie(refreshCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].current").value(true))
                .andExpect(jsonPath("$[0].location").value("本地"))
                .andExpect(jsonPath("$[0].device.type").value("mobile"))
                .andExpect(jsonPath("$[0].device.platform").value("Android"))
                .andExpect(jsonPath("$[0].device.platformVersion").value("15"))
                .andExpect(jsonPath("$[0].device.browser").value("Chrome"))
                .andExpect(jsonPath("$[0].device.model").doesNotExist())
                .andExpect(jsonPath("$[0].device.architecture").doesNotExist())
                .andExpect(jsonPath("$[0].device.screen").doesNotExist())
                .andExpect(jsonPath("$[0].device.timezone").doesNotExist())
                .andExpect(jsonPath("$[0].device.gpuRenderer").doesNotExist());

        RefreshToken stored = refreshTokenRepository
                .findAllByUserIdAndRevokedAtIsNullAndExpiresAtAfterOrderByCreatedAtDesc(userId, Instant.now())
                .getFirst();
        assertThat(stored.getDeviceInfo())
                .contains("\"gpuRenderer\":\"Adreno 750\"")
                .contains("\"clientHintPlatform\":\"Android\"")
                .contains("\"hintMismatch\":false")
                .contains("\"via\":true");
    }

    @Test
    void replayingOneBrowserRefreshTokenDoesNotRevokeOtherDevices() throws Exception {
        String username = "multi_" + UUID.randomUUID().toString().substring(0, 8);
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s@gmail.com","password":"Password123"}
                                """.formatted(username, username)))
                .andExpect(status().isCreated());

        MvcResult firstLogin = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"%s","password":"Password123"}
                                """.formatted(username)))
                .andExpect(status().isOk())
                .andReturn();
        MvcResult secondLogin = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"%s","password":"Password123"}
                                """.formatted(username)))
                .andExpect(status().isOk())
                .andReturn();

        Cookie firstCookie = firstLogin.getResponse().getCookie("refresh_token");
        Cookie secondCookie = secondLogin.getResponse().getCookie("refresh_token");
        assertThat(firstCookie).isNotNull();
        assertThat(secondCookie).isNotNull();

        mockMvc.perform(post("/api/auth/refresh").cookie(firstCookie))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/refresh").cookie(firstCookie))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("REFRESH_REUSED"));

        MvcResult secondRefresh = mockMvc.perform(post("/api/auth/refresh").cookie(secondCookie))
                .andExpect(status().isOk())
                .andReturn();
        String secondAccessToken = JsonPath.read(
                secondRefresh.getResponse().getContentAsString(), "$.accessToken");
        mockMvc.perform(get("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + secondAccessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(username));
    }

    @Test
    void registerLoginRefreshAndReuseDetectionWork() throws Exception {
        String username = "user_" + UUID.randomUUID().toString().substring(0, 8);
        String email = username + "@gmail.com";

        MvcResult registration = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s","password":"Password123"}
                                """.formatted(username, email)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.user.username").value(username))
                .andExpect(jsonPath("$.user.role").value("USER"))
                .andExpect(cookie().httpOnly("refresh_token", true))
                .andReturn();

        String accessToken = JsonPath.read(registration.getResponse().getContentAsString(), "$.accessToken");
        String createdAt = JsonPath.read(registration.getResponse().getContentAsString(), "$.user.createdAt");
        Cookie firstRefresh = registration.getResponse().getCookie("refresh_token");
        assertThat(accessToken).isNotBlank();
        assertThat(createdAt).endsWith("+08:00");
        assertThat(firstRefresh).isNotNull();

        mockMvc.perform(get("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email));

        mockMvc.perform(get("/api/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        MvcResult refresh = mockMvc.perform(post("/api/auth/refresh").cookie(firstRefresh))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn();
        Cookie secondRefresh = refresh.getResponse().getCookie("refresh_token");
        assertThat(secondRefresh).isNotNull();
        assertThat(secondRefresh.getValue()).isNotEqualTo(firstRefresh.getValue());

        mockMvc.perform(post("/api/auth/refresh").cookie(firstRefresh))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("REFRESH_REUSED"));

        mockMvc.perform(post("/api/auth/refresh").cookie(secondRefresh))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void accountRegionDefaultsToChinaAndCanBeChangedWithoutPhone() throws Exception {
        mockMvc.perform(get("/api/auth/regions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(249))
                .andExpect(jsonPath("$[0].code").value("CN"))
                .andExpect(jsonPath("$[0].name").value("中国"));

        String username = "region_" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult registration = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s@gmail.com","password":"Password123"}
                                """.formatted(username, username)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.region").value("CN"))
                .andReturn();
        String accessToken = JsonPath.read(
                registration.getResponse().getContentAsString(), "$.accessToken");

        mockMvc.perform(patch("/api/auth/me/region")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"region\":\"us\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.region").value("US"));
        mockMvc.perform(get("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.region").value("US"));

        mockMvc.perform(patch("/api/auth/me/region")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"region\":\"ZZ\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ACCOUNT_REGION_INVALID"));
        mockMvc.perform(patch("/api/auth/me/region")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"region\":\"USA\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fields.region").exists());
    }

    @Test
    void bootstrapAdminStartsWithTheUserIdBase() {
        User admin = userRepository.findByUsername("admin").orElseThrow();

        assertThat(admin.getId()).isEqualTo(1_000_000L);
    }

    @Test
    void adminCanChangeNicknameAndPublicNameUsesIt() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"admin","password":"AdminPass123"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.username").value("admin"))
                .andExpect(jsonPath("$.user.displayName").value("admin"))
                .andExpect(jsonPath("$.user.nickname").value("admin"))
                .andReturn();

        String accessToken = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");
        try {
            mockMvc.perform(patch("/api/auth/me")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"nickname\":\"AdminNick\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.username").value("admin"))
                    .andExpect(jsonPath("$.nickname").value("AdminNick"))
                    .andExpect(jsonPath("$.displayName").value("AdminNick"));

            mockMvc.perform(get("/api/auth/me")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.nickname").value("AdminNick"))
                    .andExpect(jsonPath("$.displayName").value("AdminNick"));
        } finally {
            mockMvc.perform(patch("/api/auth/me")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"nickname\":\"admin\"}"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void adminLoginCreatesAuditEntryWithResolvedLocation() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"admin","password":"AdminPass123"}
                                """))
                .andExpect(status().isOk())
                .andReturn();

        AuditLog log = latestAuditLog("管理员登录");
        assertThat(log.getActorId()).isEqualTo(1_000_000L);
        assertThat(log.getIpAddress()).isNotBlank();
        assertThat(log.getSourceLocation()).isEqualTo("本地");

        String accessToken = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");
        mockMvc.perform(get("/api/admin/audit-logs")
                        .queryParam("query", "admin")
                        .queryParam("size", "100")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].actionLabel").value("管理员登录"))
                .andExpect(jsonPath("$.content[0].sourceAddress").isNotEmpty())
                .andExpect(jsonPath("$.content[0].sourceLocation").value("本地"));
    }

    @Test
    void failedAdminLoginCreatesAuditEntryWithResolvedLocation() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"admin","password":"WrongPass123"}
                                """))
                .andExpect(status().isUnauthorized());

        AuditLog log = latestAuditLog("管理员登录失败");
        assertThat(log.getActorId()).isEqualTo(1_000_000L);
        assertThat(log.getDetails()).contains("账号或密码错误");
        assertThat(log.getIpAddress()).isNotBlank();
        assertThat(log.getSourceLocation()).isEqualTo("本地");
    }

    private AuditLog latestAuditLog(String action) {
        return auditLogRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt")).stream()
                .filter(log -> action.equals(log.getAction()))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void usersCanRegisterWithCustomNicknameAndChangeItLater() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String nickname = "猫娘_" + suffix;
        String email = "nekomusic_" + suffix + "@gmail.com";

        MvcResult registration = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"nickname":"%s","email":"%s","password":"abcdef"}
                                """.formatted(nickname, email)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.nickname").value(nickname))
                .andExpect(jsonPath("$.user.displayName").value(nickname))
                .andExpect(jsonPath("$.user.username").isNotEmpty())
                .andReturn();

        Number userId = JsonPath.read(registration.getResponse().getContentAsString(), "$.user.id");
        assertThat(userId.longValue()).isGreaterThanOrEqualTo(1_000_000L);

        User stored = userRepository.findByEmail(email).orElseThrow();
        assertThat(stored.getPasswordHash()).startsWith("$argon2i$v=19$m=65536,t=10,p=1$");

        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"%s","password":"abcdef"}
                                """.formatted(email)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.nickname").value(nickname))
                .andReturn();

        String accessToken = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");
        String updatedNickname = "改名_" + suffix;
        mockMvc.perform(patch("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"%s\"}".formatted(updatedNickname)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value(updatedNickname))
                .andExpect(jsonPath("$.displayName").value(updatedNickname));

        assertThat(userRepository.findByEmail(email).orElseThrow().getDisplayName())
                .isEqualTo(updatedNickname);
    }

    @Test
    void nicknamesContainingBannedWordsAreRejectedOnRegisterAndUpdate() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String email = "banned_" + suffix + "@gmail.com";

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"nickname":"0 0 1 工 程","email":"%s","password":"Password123"}
                                """.formatted(email)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_NICKNAME"))
                .andExpect(jsonPath("$.message").value("昵称包含违禁词"));

        assertThat(userRepository.findByEmail(email)).isEmpty();

        String nickname = "安全昵称_" + suffix;
        MvcResult registration = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"nickname":"%s","email":"%s","password":"Password123"}
                                """.formatted(nickname, email)))
                .andExpect(status().isCreated())
                .andReturn();

        String accessToken = JsonPath.read(registration.getResponse().getContentAsString(), "$.accessToken");
        mockMvc.perform(patch("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"001\\u200B工程\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_NICKNAME"))
                .andExpect(jsonPath("$.message").value("昵称包含违禁词"));

        assertThat(userRepository.findByEmail(email).orElseThrow().getDisplayName())
                .isEqualTo(nickname);
    }

    @Test
    void derivedNicknameAllowsDuplicatesAndLegacyBcryptUpgradesOnLogin() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String nickname = "duplicate_" + suffix;
        String firstEmail = nickname + "@gmail.com";
        String secondEmail = nickname + "@outlook.com";

        MvcResult first = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"abcdef"}
                                """.formatted(firstEmail)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.displayName").value(nickname))
                .andReturn();
        MvcResult second = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"abcdef"}
                                """.formatted(secondEmail)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.displayName").value(nickname))
                .andReturn();

        String firstUsername = JsonPath.read(first.getResponse().getContentAsString(), "$.user.username");
        String secondUsername = JsonPath.read(second.getResponse().getContentAsString(), "$.user.username");
        assertThat(firstUsername).isNotEqualTo(secondUsername);

        User legacy = new User();
        legacy.setUsername("legacy_" + suffix);
        legacy.setEmail("legacy_" + suffix + "@gmail.com");
        legacy.setDisplayName("旧版用户");
        legacy.setPasswordHash(new BCryptPasswordEncoder(12).encode("Password123"));
        userRepository.saveAndFlush(legacy);

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"%s","password":"Password123"}
                                """.formatted(legacy.getEmail())))
                .andExpect(status().isOk());

        assertThat(userRepository.findByEmail(legacy.getEmail()).orElseThrow().getPasswordHash())
                .startsWith("$argon2i$v=19$m=65536,t=10,p=1$");
    }

    @Test
    void loginValidationAndLogoutWork() throws Exception {
        String username = "user_" + UUID.randomUUID().toString().substring(0, 8);
        String email = username + "@gmail.com";

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s","password":"short"}
                                """.formatted(username, email)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fields.password").exists());

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","nickname":"123456789012345678901234567890123","email":"%s","password":"Password123"}
                                """.formatted(username, email)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fields.nickname").exists());

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s","password":"Password123"}
                                """.formatted(username, email)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"%s","password":"WrongPass123"}
                                """.formatted(email)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"%s","password":"Password123"}
                                """.formatted(username)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.lastLoginAt").exists())
                .andReturn();

        Cookie refreshCookie = login.getResponse().getCookie("refresh_token");
        String accessToken = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");

        mockMvc.perform(patch("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fields.nickname").exists());

        mockMvc.perform(patch("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"Updated User\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Updated User"));

        assertThat(userRepository.findByEmail(email).orElseThrow().getDisplayName())
                .isEqualTo("Updated User");

        mockMvc.perform(post("/api/auth/logout").cookie(refreshCookie))
                .andExpect(status().isNoContent())
                .andExpect(cookie().maxAge("refresh_token", 0));

        mockMvc.perform(post("/api/auth/refresh").cookie(refreshCookie))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void adminCanListUsersButCannotDisableSelf() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"admin\",\"password\":\"AdminPass123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("SUPER_ADMIN"))
                .andReturn();

        String accessToken = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");
        Number adminId = JsonPath.read(login.getResponse().getContentAsString(), "$.user.id");

        mockMvc.perform(get("/api/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.content[?(@.username == 'admin')]").exists());

        mockMvc.perform(patch("/api/admin/users/{id}", adminId.longValue())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CANNOT_DISABLE_SELF"));
    }

    @Test
    void adminCanFilterUsersByRoleGroup() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"admin\",\"password\":\"AdminPass123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String accessToken = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");

        String memberUsername = "filter_member_" + UUID.randomUUID().toString().substring(0, 8);
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s@gmail.com","password":"Password123"}
                                """.formatted(memberUsername, memberUsername)))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .param("query", memberUsername)
                        .param("role", "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.username == '%s')]".formatted(memberUsername)).exists());

        mockMvc.perform(get("/api/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .param("query", memberUsername)
                        .param("role", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());

        mockMvc.perform(get("/api/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .param("query", "admin")
                        .param("role", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.username == 'admin')]").exists());
    }

    @Test
    void testRoleHasUserPermissionsAndCanBeFiltered() throws Exception {
        MvcResult adminLogin = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"admin\",\"password\":\"AdminPass123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String adminToken = JsonPath.read(adminLogin.getResponse().getContentAsString(), "$.accessToken");

        String username = "test_role_" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult registration = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s@gmail.com","password":"Password123"}
                                """.formatted(username, username)))
                .andExpect(status().isCreated())
                .andReturn();
        Number userId = JsonPath.read(registration.getResponse().getContentAsString(), "$.user.id");

        mockMvc.perform(patch("/api/admin/users/{id}", userId.longValue())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"TEST\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("TEST"));

        assertThat(userRepository.findById(userId.longValue()).orElseThrow().getRole())
                .isEqualTo(Role.TEST);

        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"%s","password":"Password123"}
                                """.formatted(username)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("TEST"))
                .andReturn();
        String userToken = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");

        mockMvc.perform(get("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("TEST"));

        mockMvc.perform(get("/api/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(get("/api/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .param("query", username)
                        .param("role", "TEST"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.username == '%s')]".formatted(username)).exists());
    }

    @Test
    void regularAdminCannotGrantAdminRoleToAnotherUser() throws Exception {
        String adminUsername = "limited_admin_" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult adminRegistration = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s@gmail.com","password":"Password123"}
                                """.formatted(adminUsername, adminUsername)))
                .andExpect(status().isCreated())
                .andReturn();
        String adminToken = JsonPath.read(adminRegistration.getResponse().getContentAsString(), "$.accessToken");
        User admin = userRepository.findByUsername(adminUsername).orElseThrow();
        admin.setRole(Role.ADMIN);
        userRepository.saveAndFlush(admin);

        String targetUsername = "role_target_" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult targetRegistration = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s@gmail.com","password":"Password123"}
                                """.formatted(targetUsername, targetUsername)))
                .andExpect(status().isCreated())
                .andReturn();
        Number targetId = JsonPath.read(targetRegistration.getResponse().getContentAsString(), "$.user.id");

        mockMvc.perform(patch("/api/admin/users/{id}", targetId.longValue())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_CANNOT_GRANT_ADMIN"));

        assertThat(userRepository.findById(targetId.longValue()).orElseThrow().getRole())
                .isEqualTo(Role.USER);
    }

    @Test
    void changingPasswordInvalidatesAccessAndRefreshTokens() throws Exception {
        String username = "user_" + UUID.randomUUID().toString().substring(0, 8);
        String email = username + "@gmail.com";

        MvcResult registration = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s","password":"Password123"}
                                """.formatted(username, email)))
                .andExpect(status().isCreated())
                .andReturn();

        String accessToken = JsonPath.read(registration.getResponse().getContentAsString(), "$.accessToken");
        Cookie refreshCookie = registration.getResponse().getCookie("refresh_token");

        mockMvc.perform(post("/api/auth/password")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"Password123\",\"newPassword\":\"NewPassword456\"}"))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/auth/refresh").cookie(refreshCookie))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"identifier":"%s","password":"NewPassword456"}
                                """.formatted(username)))
                .andExpect(status().isOk());
    }

    @Test
    void sessionsCanBeListedAndRevoked() throws Exception {
        String username = "user_" + UUID.randomUUID().toString().substring(0, 8);
        String email = username + "@gmail.com";

        MvcResult registration = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s","password":"Password123"}
                                """.formatted(username, email)))
                .andExpect(status().isCreated())
                .andReturn();

        String accessToken = JsonPath.read(registration.getResponse().getContentAsString(), "$.accessToken");
        Cookie refreshCookie = registration.getResponse().getCookie("refresh_token");

        MvcResult sessions = mockMvc.perform(get("/api/auth/sessions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .cookie(refreshCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].current").value(true))
                .andReturn();

        Number sessionId = JsonPath.read(sessions.getResponse().getContentAsString(), "$[0].id");
        mockMvc.perform(delete("/api/auth/sessions/{id}", sessionId.longValue())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .cookie(refreshCookie))
                .andExpect(status().isNoContent())
                .andExpect(cookie().maxAge("refresh_token", 0));

        mockMvc.perform(post("/api/auth/refresh").cookie(refreshCookie))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutWithOnlySharedSessionCookieRevokesBrowserSessionFamily() throws Exception {
        String username = "shared_logout_" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult registration = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s@gmail.com","password":"Password123"}
                                """.formatted(username, username)))
                .andExpect(status().isCreated())
                .andReturn();

        Cookie sharedCookie = registration.getResponse().getCookie("nekoauth_sso_session");
        assertThat(sharedCookie).isNotNull();

        mockMvc.perform(post("/api/auth/logout").cookie(sharedCookie))
                .andExpect(status().isNoContent())
                .andExpect(cookie().maxAge("nekoauth_sso_session", 0));

        mockMvc.perform(post("/api/auth/shared-session").cookie(sharedCookie))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void sharedSessionFollowsBrowserSessionRevocation() throws Exception {
        String username = "shared_" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult registration = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s@gmail.com","password":"Password123"}
                                """.formatted(username, username)))
                .andExpect(status().isCreated())
                .andReturn();

        String accessToken = JsonPath.read(
                registration.getResponse().getContentAsString(), "$.accessToken");
        Cookie refreshCookie = registration.getResponse().getCookie("refresh_token");
        Cookie sharedCookie = registration.getResponse().getCookie("nekoauth_sso_session");
        assertThat(sharedCookie).isNotNull();

        mockMvc.perform(post("/api/auth/shared-session").cookie(sharedCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(username))
                .andExpect(jsonPath("$.region").value("CN"));

        mockMvc.perform(delete("/api/auth/sessions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .cookie(refreshCookie))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/auth/shared-session").cookie(sharedCookie))
                .andExpect(status().isUnauthorized());
    }
}
