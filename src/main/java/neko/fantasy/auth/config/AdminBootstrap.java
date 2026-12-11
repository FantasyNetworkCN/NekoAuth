package neko.fantasy.auth.config;

import neko.fantasy.auth.domain.Role;
import neko.fantasy.auth.domain.User;
import neko.fantasy.auth.repository.UserRepository;
import neko.fantasy.auth.setup.SetupState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;

@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final AuthProperties properties;
    private final UserRepository userRepository;

    public AdminBootstrap(AuthProperties properties, UserRepository userRepository) {
        this.properties = properties;
        this.userRepository = userRepository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Path pendingAdminMarker = SetupState.pendingAdminMarker(properties);
        if (!Files.isRegularFile(pendingAdminMarker)) {
            return;
        }

        BootstrapAdmin admin = readBootstrapAdmin(pendingAdminMarker);
        String normalizedUsername = admin.username().toLowerCase(Locale.ROOT);
        String normalizedEmail = admin.email().toLowerCase(Locale.ROOT);
        if (!normalizedUsername.matches("^[a-z0-9_]{3,32}$")) {
            throw new IllegalStateException("一次性管理员初始化标记中的用户名格式不正确");
        }
        if (!normalizedEmail.contains("@") || normalizedEmail.length() > 254) {
            throw new IllegalStateException("一次性管理员初始化标记中的邮箱格式不正确");
        }
        if (!admin.passwordHash().startsWith("$argon2") || admin.passwordHash().length() > 255) {
            throw new IllegalStateException("一次性管理员初始化标记中的密码哈希格式不正确");
        }

        Optional<User> usernameUser = userRepository.findByUsername(normalizedUsername);
        Optional<User> emailUser = userRepository.findByEmail(normalizedEmail);

        if (usernameUser.isPresent() && emailUser.isPresent()
                && !usernameUser.get().getId().equals(emailUser.get().getId())) {
            throw new IllegalStateException(
                    "初始化管理员冲突：用户名和邮箱分别属于不同账户，请清理冲突账户后重新启动");
        }

        User existing = usernameUser.or(() -> emailUser).orElse(null);
        boolean superAdminConflict = userRepository.findAllByRole(Role.SUPER_ADMIN).stream()
                .anyMatch(superAdmin -> existing == null
                        || !superAdmin.getId().equals(existing.getId()));
        if (superAdminConflict) {
            deleteMarker(pendingAdminMarker);
            log.warn("一次性管理员初始化已跳过：系统已有超管账户，不会创建新超管或降级现有超管");
            return;
        }

        User user = existing == null ? new User() : existing;
        user.setUsername(normalizedUsername);
        user.setEmail(normalizedEmail);
        user.setDisplayName(normalizedUsername);
        user.setPasswordHash(admin.passwordHash());
        user.setRole(Role.SUPER_ADMIN);
        user.setEnabled(true);
        userRepository.saveAndFlush(user);

        deleteAfterCommit(pendingAdminMarker);
        log.warn("已按一次性安装标记创建或同步超管账户 {}，标记已消费", normalizedUsername);
    }

    private static BootstrapAdmin readBootstrapAdmin(Path marker) {
        Properties values = new Properties();
        try (Reader reader = Files.newBufferedReader(marker)) {
            values.load(reader);
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取一次性管理员初始化标记 " + marker, exception);
        }

        String username = trim(values.getProperty("username"));
        String email = trim(values.getProperty("email"));
        String passwordHash = trim(values.getProperty("passwordHash"));
        if (username.isEmpty() || email.isEmpty() || passwordHash.isEmpty()) {
            throw new IllegalStateException("一次性管理员初始化标记不完整");
        }
        return new BootstrapAdmin(username, email, passwordHash);
    }

    private static void deleteAfterCommit(Path marker) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteMarker(marker);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteMarker(marker);
            }
        });
    }

    private static void deleteMarker(Path marker) {
        try {
            Files.deleteIfExists(marker);
        } catch (IOException exception) {
            log.warn("无法删除一次性管理员初始化标记 {}，请在下次启动前手动删除，避免再次覆盖管理员密码",
                    marker, exception);
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private record BootstrapAdmin(String username, String email, String passwordHash) {
    }
}
