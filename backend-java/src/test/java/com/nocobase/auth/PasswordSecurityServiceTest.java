package com.nocobase.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PasswordSecurityServiceTest {

    private final UserRepository userRepository = mock(UserRepository.class);
    private final PasswordSecurityService service = new PasswordSecurityService(null, userRepository);

    private UserEntity activeUser(String tenantId) {
        UserEntity u = new UserEntity();
        u.setId(UUID.randomUUID());
        u.setTenantId(tenantId);
        u.setEnabled(true);
        u.setStatus("ACTIVE");
        u.setMustChangePassword(false);
        u.setPasswordChangedAt(Instant.now().minusSeconds(3600));
        return u;
    }

    @Test
    void crossTenantOrMissingTenantOrMissingIat_isInvalidWithoutLoosening() {
        UUID userId = UUID.randomUUID();
        UserEntity user = activeUser("tenant_A");
        user.setId(userId);
        when(userRepository.findByIdAndTenantId(userId, "tenant_A")).thenReturn(Optional.of(user));

        assertThat(service.checkSession(userId, "tenant_A", new Date()).valid()).isTrue();
        // findByIdAndTenantId 对租户不匹配应返回空；即使仓储被错误桩返回别的租户用户，也必须二次拒绝
        when(userRepository.findByIdAndTenantId(userId, "tenant_B")).thenReturn(Optional.of(user));
        assertThat(service.checkSession(userId, "tenant_B", new Date()).valid()).isFalse();
        assertThat(service.checkSession(userId, "tenant_B",
                Date.from(Instant.now().minusSeconds(10))).valid()).isFalse();
        assertThat(service.checkSession(userId, null, new Date()).valid()).isFalse();
        assertThat(service.checkSession(userId, "  ", new Date()).valid()).isFalse();
        assertThat(service.checkSession(null, "tenant_A", new Date()).valid()).isFalse();
        assertThat(service.checkSession(userId, "tenant_A", null).valid()).isFalse();
    }

    @Test
    void nonExistentDisabledResignedOrLockedOutStatusUser_isInvalid() {
        UUID id = UUID.randomUUID();
        when(userRepository.findByIdAndTenantId(id, "t1")).thenReturn(Optional.empty());
        assertThat(service.checkSession(id, "t1", new Date()).valid()).isFalse();

        UserEntity disabled = activeUser("t1");
        disabled.setEnabled(false);
        when(userRepository.findByIdAndTenantId(disabled.getId(), "t1")).thenReturn(Optional.of(disabled));
        assertThat(service.checkSession(disabled.getId(), "t1", new Date()).valid()).isFalse();

        UserEntity resigned = activeUser("t1");
        resigned.setStatus("RESIGNED");
        when(userRepository.findByIdAndTenantId(resigned.getId(), "t1")).thenReturn(Optional.of(resigned));
        assertThat(service.checkSession(resigned.getId(), "t1", new Date()).valid()).isFalse();

        UserEntity disabledStatus = activeUser("t1");
        disabledStatus.setStatus("DISABLED");
        when(userRepository.findByIdAndTenantId(disabledStatus.getId(), "t1")).thenReturn(Optional.of(disabledStatus));
        assertThat(service.checkSession(disabledStatus.getId(), "t1", new Date()).valid()).isFalse();
    }

    @Test
    void passwordVersionAndMustChangePassword_followDatabaseTruth() {
        UserEntity u = activeUser("t1");
        Instant now = Instant.now().minusSeconds(5);
        u.setPasswordChangedAt(now);
        Date issuedBefore = Date.from(now.minusSeconds(2));
        Date issuedWithinTolerance = Date.from(now.minusMillis(500));
        when(userRepository.findByIdAndTenantId(u.getId(), "t1")).thenReturn(Optional.of(u));

        assertThat(service.checkSession(u.getId(), "t1", issuedBefore).valid()).isFalse();
        assertThat(service.checkSession(u.getId(), "t1", issuedWithinTolerance).valid()).isTrue();

        u.setMustChangePassword(true);
        PasswordSecurityService.SessionCheck forced = service.checkSession(u.getId(), "t1", new Date());
        assertThat(forced.valid()).isTrue();
        assertThat(forced.mustChangePassword()).isTrue();
    }

    @Test
    void databaseException_propagatesToCallerForFailClosedHandling() {
        UUID id = UUID.randomUUID();
        when(userRepository.findByIdAndTenantId(id, "t1")).thenThrow(new RuntimeException("db down"));
        assertThatThrownBy(() -> service.checkSession(id, "t1", new Date()))
                .hasMessageContaining("db down");
    }
}
