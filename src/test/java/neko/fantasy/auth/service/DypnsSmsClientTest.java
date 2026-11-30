package neko.fantasy.auth.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DypnsSmsClientTest {

    @ParameterizedTest
    @ValueSource(strings = {"biz.FREQUENCY", "FREQUENCY_FAIL", "isv.BUSINESS_LIMIT_CONTROL", "BUSINESS_LIMIT_CONTROL"})
    void mapsProviderFrequencyErrorsToTooManyRequests(String providerCode) {
        var failure = DypnsSmsClient.sendFailure(providerCode);

        assertThat(failure.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(failure.getCode()).isEqualTo("SMS_CODE_RATE_LIMIT");
    }

    @Test
    void createsAlibabaCloudRpcSignature() throws Exception {
        var parameters = new java.util.TreeMap<String, String>();
        parameters.put("AccessKeyId", "test-access-key");
        parameters.put("Action", "SendSmsVerifyCode");
        parameters.put("Format", "json");
        parameters.put("PhoneNumber", "13800138000");
        parameters.put("SignatureMethod", "HMAC-SHA1");
        parameters.put("SignatureNonce", "abc123");
        parameters.put("SignatureVersion", "1.0");
        parameters.put("TemplateParam", "{\"code\":\"##code##\"}");
        parameters.put("Timestamp", "2026-01-01T00:00:00Z");
        parameters.put("Version", "2017-05-25");

        assertThat(DypnsSmsClient.sign(parameters, "POST", "test-secret"))
                .isEqualTo("QKIOF2OECcDGvQkoP2LqAZ0gq2c=");
    }

    @Test
    void percentEncodesRpcValuesUsingAlibabaCloudRules() {
        assertThat(DypnsSmsClient.percentEncode("a+b *~/"))
                .isEqualTo("a%2Bb%20%2A~%2F");
    }
}
