package neko.fantasy.auth.service;

import neko.fantasy.auth.dto.ApiResponses;
import neko.fantasy.auth.exception.ApiException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class AccountRegionService {

    public static final String DEFAULT_REGION = "CN";
    private static final String RESOURCE = "account-regions.tsv";
    private static final Map<String, String> REGION_NAMES = loadRegions();
    private static final List<ApiResponses.AccountRegionOption> REGION_OPTIONS = REGION_NAMES.entrySet().stream()
            .map(entry -> new ApiResponses.AccountRegionOption(entry.getKey(), entry.getValue()))
            .toList();
    private static final Map<String, String> PHONE_PREFIX_REGIONS = Map.of(
            "+86", "CN"
    );

    public String normalize(String rawRegion) {
        String region = rawRegion == null ? "" : rawRegion.trim().toUpperCase(Locale.ROOT);
        if (!REGION_NAMES.containsKey(region)) {
            throw ApiException.badRequest("ACCOUNT_REGION_INVALID", "请选择有效的账号地区");
        }
        return region;
    }

    public String regionForPhone(String normalizedPhone) {
        String phone = normalizedPhone == null ? "" : normalizedPhone.trim();
        return PHONE_PREFIX_REGIONS.entrySet().stream()
                .filter(entry -> phone.startsWith(entry.getKey()))
                .max(Map.Entry.comparingByKey((left, right) -> Integer.compare(left.length(), right.length())))
                .map(Map.Entry::getValue)
                .orElseThrow(() -> ApiException.badRequest(
                        "PHONE_REGION_UNSUPPORTED", "暂不支持该手机号区号对应的账号地区"));
    }

    public String displayName(String region) {
        String code = region == null ? "" : region.trim().toUpperCase(Locale.ROOT);
        return REGION_NAMES.getOrDefault(code, code);
    }

    public List<ApiResponses.AccountRegionOption> options() {
        return REGION_OPTIONS;
    }

    private static Map<String, String> loadRegions() {
        Map<String, String> regions = new LinkedHashMap<>();
        try (var reader = new BufferedReader(new InputStreamReader(
                new ClassPathResource(RESOURCE).getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] parts = line.split("\\t", 2);
                if (parts.length != 2 || parts[0].length() != 2 || parts[1].isBlank()) {
                    throw new IllegalStateException("账号地区资源格式无效：" + line);
                }
                regions.put(parts[0], parts[1]);
            }
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取账号地区资源：" + RESOURCE, exception);
        }
        if (!DEFAULT_REGION.equals(regions.keySet().stream().findFirst().orElse(null))) {
            throw new IllegalStateException("账号地区资源必须以 CN 中国 开头");
        }
        return Collections.unmodifiableMap(regions);
    }
}
