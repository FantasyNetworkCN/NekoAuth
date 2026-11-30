package neko.fantasy.auth.service;

import neko.fantasy.auth.exception.ApiException;
import neko.fantasy.auth.settings.SettingsService.SmsConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
class DypnsSmsClient {

    private static final Logger log = LoggerFactory.getLogger(DypnsSmsClient.class);
    private static final String API_VERSION = "2017-05-25";
    private static final URI ENDPOINT = URI.create("https://dypnsapi.aliyuncs.com/");
    private static final DateTimeFormatter TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private final ObjectMapper objectMapper;
    private final URI endpoint;
    private final HttpClient httpClient;

    @Autowired
    DypnsSmsClient(ObjectMapper objectMapper) {
        this(objectMapper, ENDPOINT, HTTP_CLIENT);
    }

    DypnsSmsClient(ObjectMapper objectMapper, URI endpoint, HttpClient httpClient) {
        this.objectMapper = objectMapper;
        this.endpoint = endpoint;
        this.httpClient = httpClient;
    }

    void send(SmsConfig config, String phone, String outId, String templateCode) {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("Action", "SendSmsVerifyCode");
        parameters.put("PhoneNumber", phone.substring(3));
        parameters.put("CountryCode", "86");
        parameters.put("SignName", config.signName());
        parameters.put("TemplateCode", templateCode);
        parameters.put("TemplateParam", templateParameters(config));
        putIfPresent(parameters, "SchemeName", config.schemeName());
        parameters.put("OutId", outId);
        parameters.put("CodeLength", "6");
        parameters.put("CodeType", "1");
        parameters.put("ValidTime", Long.toString(SmsRegistrationService.TTL.toSeconds()));
        parameters.put("Interval", Long.toString(SmsRegistrationService.COOLDOWN.toSeconds()));
        parameters.put("DuplicatePolicy", "1");
        parameters.put("ReturnVerifyCode", "false");
        try {
            Map<String, Object> body = call(config, parameters);
            String code = stringValue(body.get("Code"));
            if (Boolean.TRUE.equals(body.get("Success")) && "OK".equals(code)) {
                return;
            }
            throw sendFailure(code);
        } catch (ApiException exception) {
            throw exception;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw unavailable("send", "interrupted");
        } catch (Exception exception) {
            throw unavailable("send", exception.getClass().getSimpleName());
        }
    }

    boolean verify(SmsConfig config, String phone, String outId, String code) {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("Action", "CheckSmsVerifyCode");
        parameters.put("PhoneNumber", phone.substring(3));
        parameters.put("CountryCode", "86");
        putIfPresent(parameters, "SchemeName", config.schemeName());
        parameters.put("OutId", outId);
        parameters.put("VerifyCode", code);
        try {
            Map<String, Object> body = call(config, parameters);
            String responseCode = stringValue(body.get("Code"));
            if (Boolean.TRUE.equals(body.get("Success")) && "OK".equals(responseCode)) {
                Object model = body.get("Model");
                return model instanceof Map<?, ?> result
                        && "PASS".equals(stringValue(result.get("VerifyResult")))
                        && outId.equals(stringValue(result.get("OutId")));
            }
            throw unavailable("verify", responseCode);
        } catch (ApiException exception) {
            throw exception;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw unavailable("verify", "interrupted");
        } catch (Exception exception) {
            throw unavailable("verify", exception.getClass().getSimpleName());
        }
    }

    private Map<String, Object> call(SmsConfig config, Map<String, String> actionParameters)
            throws Exception {
        TreeMap<String, String> parameters = new TreeMap<>();
        parameters.put("AccessKeyId", config.accessKeyId());
        parameters.put("Action", actionParameters.get("Action"));
        parameters.put("Format", "json");
        parameters.put("SignatureMethod", "HMAC-SHA1");
        parameters.put("SignatureNonce", UUID.randomUUID().toString());
        parameters.put("SignatureVersion", "1.0");
        parameters.put("Timestamp", TIMESTAMP_FORMAT.format(Instant.now()));
        parameters.put("Version", API_VERSION);
        actionParameters.forEach((name, value) -> {
            if (!"Action".equals(name)) putIfPresent(parameters, name, value);
        });
        parameters.put("Signature", sign(parameters, "POST", config.accessKeySecret()));

        String form = parameters.entrySet().stream()
                .map(entry -> percentEncode(entry.getKey()) + "=" + percentEncode(entry.getValue()))
                .collect(Collectors.joining("&"));
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(5))
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                .header("User-Agent", "NekoAuth/1.0")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = httpClient.send(
                request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.body() == null || response.body().isBlank()) {
            throw new IllegalStateException("empty_response");
        }
        return objectMapper.readValue(response.body(), new TypeReference<Map<String, Object>>() { });
    }

    private String templateParameters(SmsConfig config) {
        var parameters = new LinkedHashMap<String, String>();
        parameters.put(config.codeParameter(), "##code##");
        if (config.minutesParameter() != null) {
            parameters.put(config.minutesParameter(), Long.toString(SmsRegistrationService.TTL.toMinutes()));
        }
        return objectMapper.writeValueAsString(parameters);
    }

    static String sign(Map<String, String> parameters, String method, String secret)
            throws GeneralSecurityException {
        String canonical = parameters.entrySet().stream()
                .filter(entry -> entry.getValue() != null && !entry.getValue().isEmpty())
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> percentEncode(entry.getKey()) + "=" + percentEncode(entry.getValue()))
                .collect(Collectors.joining("&"));
        String stringToSign = method + "&" + percentEncode("/") + "&" + percentEncode(canonical);
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec((secret + "&").getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        return Base64.getEncoder().encodeToString(
                mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8)));
    }

    static String percentEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }

    private static void putIfPresent(Map<String, String> parameters, String name, String value) {
        if (value != null) {
            parameters.put(name, value);
        }
    }

    private static String stringValue(Object value) {
        return value == null ? null : value.toString();
    }

    static ApiException sendFailure(String code) {
        if ("biz.FREQUENCY".equals(code) || "FREQUENCY_FAIL".equals(code)
                || "isv.BUSINESS_LIMIT_CONTROL".equals(code) || "BUSINESS_LIMIT_CONTROL".equals(code)) {
            return ApiException.tooManyRequests("SMS_CODE_RATE_LIMIT", "短信发送过于频繁，请稍后再试");
        }
        if ("MOBILE_NUMBER_ILLEGAL".equals(code)) {
            return ApiException.badRequest("PHONE_INVALID", "请输入有效的中国大陆手机号");
        }
        return unavailable("send", code);
    }

    private static ApiException unavailable(String operation, String code) {
        // 供应商异常可能携带请求内容。日志只记录操作和状态码。
        log.warn("阿里云短信接口调用失败，操作={}，状态={}", operation, code);
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SMS_SERVICE_UNAVAILABLE", "短信服务暂不可用，请稍后再试");
    }
}
