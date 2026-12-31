package com.nocobase.auth;

import com.nocobase.audit.AuditService;
import java.time.Instant;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 独立提交登录失败计数，避免 401 回滚主登录事务。 */
@Service
public class LoginFailureService {

    private final UserRepository userRepository;
    private final AuditService auditService;

    public LoginFailureService(UserRepository userRepository, AuditService auditService) {
        this.userRepository = userRepository;
        this.auditService = auditService;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(UserEntity user, String reason) {
        userRepository.recordLoginFailure(user.getId(), PasswordSecurityService.MAX_FAILED_ATTEMPTS,
                Instant.now().plus(PasswordSecurityService.LOCK_DURATION));
        auditService.log(user.getTenantId(), user.getId().toString(), user.getUsername(),
                "auth.login.failed", "auth", user.getId().toString(),
                Map.of("username", user.getUsername(), "reason", reason));
    }
}
