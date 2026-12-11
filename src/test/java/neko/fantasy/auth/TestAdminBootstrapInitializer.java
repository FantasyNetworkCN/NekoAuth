package neko.fantasy.auth;

import neko.fantasy.auth.service.UserPasswordEncoder;
import neko.fantasy.auth.setup.SetupState;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

public class TestAdminBootstrapInitializer
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext applicationContext) {
        Path stateDirectory = Path.of("target/test-setup-state");
        Properties values = new Properties();
        values.setProperty("username", "admin");
        values.setProperty("email", "admin@example.com");
        values.setProperty("passwordHash", new UserPasswordEncoder().encode("AdminPass123"));
        StringWriter writer = new StringWriter();
        try {
            values.store(writer, null);
            Files.createDirectories(stateDirectory);
            Files.writeString(stateDirectory.resolve(SetupState.PENDING_ADMIN_MARKER), writer.toString());
        } catch (IOException exception) {
            throw new IllegalStateException("无法准备测试管理员初始化标记", exception);
        }
    }
}
