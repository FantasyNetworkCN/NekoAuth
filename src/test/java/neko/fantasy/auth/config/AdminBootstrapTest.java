package neko.fantasy.auth.config;

import neko.fantasy.auth.domain.Role;
import neko.fantasy.auth.domain.User;
import neko.fantasy.auth.repository.UserRepository;
import neko.fantasy.auth.service.UserPasswordEncoder;
import neko.fantasy.auth.setup.SetupState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminBootstrapTest {

    @TempDir
    private Path stateDirectory;

    @Test
    void installationMarkerSynchronizesExistingAdminCredentialsOnce() throws Exception {
        UserRepository userRepository = mock(UserRepository.class);
        User existing = new User();
        existing.setUsername("admin");
        existing.setEmail("old@example.com");
        existing.setPasswordHash("old-hash");
        existing.setRole(Role.USER);
        existing.setEnabled(false);
        when(userRepository.findByUsername("admin")).thenReturn(Optional.of(existing));
        when(userRepository.findByEmail("support@nekocore.cn")).thenReturn(Optional.empty());

        UserPasswordEncoder passwordEncoder = new UserPasswordEncoder();
        Path pendingMarker = writeMarker(
                "admin", "support@nekocore.cn", passwordEncoder.encode("NewPass123"));
        AdminBootstrap bootstrap = new AdminBootstrap(
                properties(),
                userRepository
        );

        bootstrap.run(null);

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getUsername()).isEqualTo("admin");
        assertThat(saved.getValue().getEmail()).isEqualTo("support@nekocore.cn");
        assertThat(saved.getValue().getDisplayName()).isEqualTo("admin");
        assertThat(saved.getValue().getRole()).isEqualTo(Role.SUPER_ADMIN);
        assertThat(saved.getValue().isEnabled()).isTrue();
        assertThat(passwordEncoder.matches("NewPass123", saved.getValue().getPasswordHash())).isTrue();
        assertThat(pendingMarker).doesNotExist();
    }

    @Test
    void missingAdminIsNotRecreatedWithoutInstallationMarker() {
        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.findByUsername("admin")).thenReturn(Optional.empty());
        when(userRepository.findByEmail("support@nekocore.cn")).thenReturn(Optional.empty());

        AdminBootstrap bootstrap = new AdminBootstrap(
                properties(),
                userRepository
        );

        bootstrap.run(null);

        verify(userRepository, never()).saveAndFlush(any(User.class));
    }

    @Test
    void installationMarkerCreatesAdminWhenNoAccountExists() throws Exception {
        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.findByUsername("admin")).thenReturn(Optional.empty());
        when(userRepository.findByEmail("support@nekocore.cn")).thenReturn(Optional.empty());

        UserPasswordEncoder passwordEncoder = new UserPasswordEncoder();
        Path pendingMarker = writeMarker(
                "admin", "support@nekocore.cn", passwordEncoder.encode("NewPass123"));
        AdminBootstrap bootstrap = new AdminBootstrap(
                properties(),
                userRepository
        );

        bootstrap.run(null);

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getRole()).isEqualTo(Role.SUPER_ADMIN);
        assertThat(passwordEncoder.matches("NewPass123", saved.getValue().getPasswordHash())).isTrue();
        assertThat(pendingMarker).doesNotExist();
    }

    @Test
    void installationMarkerDoesNotDemoteAnExistingSuperAdmin() throws Exception {
        UserRepository userRepository = mock(UserRepository.class);
        User existingSuperAdmin = user("owner", "owner@example.com", Role.SUPER_ADMIN);
        when(userRepository.findByUsername("intruder")).thenReturn(Optional.empty());
        when(userRepository.findByEmail("intruder@example.com")).thenReturn(Optional.empty());
        when(userRepository.findAllByRole(Role.SUPER_ADMIN)).thenReturn(List.of(existingSuperAdmin));

        UserPasswordEncoder passwordEncoder = new UserPasswordEncoder();
        Path pendingMarker = writeMarker(
                "intruder", "intruder@example.com", passwordEncoder.encode("NewPass123"));
        AdminBootstrap bootstrap = new AdminBootstrap(properties(), userRepository);

        bootstrap.run(null);

        verify(userRepository, never()).saveAndFlush(any(User.class));
        assertThat(existingSuperAdmin.getRole()).isEqualTo(Role.SUPER_ADMIN);
        assertThat(pendingMarker).doesNotExist();
    }

    private Path writeMarker(String username, String email, String passwordHash) throws Exception {
        Path pendingMarker = stateDirectory.resolve(SetupState.PENDING_ADMIN_MARKER);
        Files.writeString(pendingMarker, """
                username=%s
                email=%s
                passwordHash=%s
                """.formatted(username, email, passwordHash));
        return pendingMarker;
    }

    private static User user(String username, String email, Role role) {
        User user = new User();
        user.setUsername(username);
        user.setEmail(email);
        user.setPasswordHash("old-hash");
        user.setRole(role);
        return user;
    }

    private AuthProperties properties() {
        return new AuthProperties(
                null,
                null,
                null,
                null,
                null,
                new AuthProperties.Setup(stateDirectory.toString(), "test-token", true)
        );
    }
}
