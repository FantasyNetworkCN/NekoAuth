package neko.fantasy.auth.settings;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import neko.fantasy.auth.exception.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Properties;

@Service
public class MailService {

    private static final Logger log = LoggerFactory.getLogger(MailService.class);

    private final SettingsService settingsService;

    public MailService(SettingsService settingsService) {
        this.settingsService = settingsService;
    }

    public void sendTest(String recipient) {
        SettingsService.SmtpConfig config = settingsService.getSmtpConfig();
        send(config, recipient, config.serviceName() + " SMTP 测试", """
                这是一封来自 %s 的 SMTP 测试邮件。

                如果你收到这封邮件，说明后台保存的 SMTP 服务器、认证信息和发件地址均可正常使用。
                """.formatted(config.serviceName()));
    }

    public void sendRegistrationCode(String recipient, SettingsService.SmtpConfig config,
                                     String code, Duration ttl) {
        send(config, recipient, "[" + config.serviceName() + "] 注册验证码", """
                你的注册验证码是：

                %s

                验证码 %d 分钟内有效且只能使用一次。请勿将验证码转发给他人。
                如果这不是你本人操作，请忽略这封邮件。
                """.formatted(code, ttl.toMinutes()));
    }

    public void sendPasswordResetCode(String recipient, SettingsService.SmtpConfig config,
                                      String code, Duration ttl) {
        send(config, recipient, "[" + config.serviceName() + "] 重置密码验证码", """
                你的重置密码验证码是：

                %s

                验证码 %d 分钟内有效且只能使用一次。重置密码会退出所有已登录设备，
                并撤销已授权的应用会话。请勿将验证码转发给他人。
                如果这不是你本人操作，请忽略这封邮件。
                """.formatted(code, ttl.toMinutes()));
    }

    public void sendBindingCode(String recipient, SettingsService.SmtpConfig config,
                                String code, Duration ttl) {
        send(config, recipient, "[" + config.serviceName() + "] 邮箱绑定验证码", """
                你的邮箱绑定验证码是：

                %s

                验证码 %d 分钟内有效且只能使用一次。请勿将验证码转发给他人。
                如果这不是你本人操作，请忽略这封邮件。
                """.formatted(code, ttl.toMinutes()));
    }

    public void sendLoginStepUpCode(String recipient, SettingsService.SmtpConfig config,
                                    String code, Duration ttl) {
        send(config, recipient, "[" + config.serviceName() + "] 新设备登录验证码", """
                你的新设备登录验证码是：

                %s

                验证码 %d 分钟内有效且只能使用一次。你的账户刚刚通过密码验证，
                但当前登录环境或网络与此前不同，因此需要完成这一步确认。
                如果这不是你本人操作，请立即修改密码并退出所有设备。
                """.formatted(code, ttl.toMinutes()));
    }

    public void sendAccountCancellationCode(String recipient, SettingsService.SmtpConfig config,
                                            String code, Duration ttl) {
        send(config, recipient, "[" + config.serviceName() + "] 账号注销验证码", """
                你的账号注销验证码是：

                %s

                验证码 %d 分钟内有效且只能使用一次。验证成功后，账号将立即退出所有已登录设备，
                并进入 80 天注销冷静期；冷静期内重新登录会取消注销，80 天后账号及关联资料将被永久删除。
                请勿将验证码转发给他人。如果这不是你本人操作，请忽略这封邮件。
                """.formatted(code, ttl.toMinutes()));
    }

    private void send(SettingsService.SmtpConfig config, String recipient,
                      String subject, String text) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(config.host());
        sender.setPort(config.port());
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
        if (config.authEnabled()) {
            sender.setUsername(config.username());
            sender.setPassword(config.password());
        }

        Properties properties = sender.getJavaMailProperties();
        properties.put("mail.transport.protocol", "smtp");
        properties.put("mail.smtp.auth", Boolean.toString(config.authEnabled()));
        properties.put("mail.smtp.connectiontimeout", Integer.toString(config.connectionTimeoutMs()));
        properties.put("mail.smtp.timeout", Integer.toString(config.readTimeoutMs()));
        properties.put("mail.smtp.writetimeout", Integer.toString(config.writeTimeoutMs()));
        if (config.security() == MailSecurity.STARTTLS) {
            properties.put("mail.smtp.starttls.enable", "true");
            properties.put("mail.smtp.starttls.required", "true");
        } else if (config.security() == MailSecurity.SSL) {
            properties.put("mail.smtp.ssl.enable", "true");
            properties.put("mail.smtp.ssl.checkserveridentity", "true");
        }

        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(
                    message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(new InternetAddress(
                    config.fromEmail(), config.fromName(), StandardCharsets.UTF_8.name()));
            helper.setTo(recipient);
            helper.setSubject(subject);
            helper.setText(text);
            sender.send(message);
        } catch (MailException | MessagingException | UnsupportedEncodingException exception) {
            log.warn("SMTP 邮件发送失败", exception);
            throw new ApiException(
                    HttpStatus.BAD_GATEWAY,
                    "MAIL_SEND_FAILED",
                    "邮件发送失败：" + conciseMessage(exception));
        }
    }

    private static String conciseMessage(Exception exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        String singleLine = message.replaceAll("\\s+", " ").trim();
        return singleLine.length() > 240 ? singleLine.substring(0, 240) + "…" : singleLine;
    }
}
