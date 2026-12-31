package com.nocobase.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/** 密码安全判定；鉴权始终读取数据库中的当前密码版本，并强制核对租户归属。 */
@Service
public class PasswordSecurityService {

    public static final int MAX_FAILED_ATTEMPTS = 5;
    public static final Duration LOCK_DURATION = Duration.ofMinutes(15);

    private final UserRepository userRepository;

    public record SessionCheck(boolean valid, boolean mustChangePassword) {}

    public PasswordSecurityService(StringRedisTemplate redis, UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    /**
     * 每次鉴权都校验用户存在、属于 token 声明的 tenantId、账号在职启用、密码版本未过期。
     * 数据库异常由调用方 fail-closed；任何不匹配均判为会话无效。
     */
    public SessionCheck checkSession(UUID userId, String tenantId, java.util.Date issuedAt) {
        if (userId == null || tenantId == null || tenantId.isBlank() || issuedAt == null) {
            return new SessionCheck(false, false);
        }
        UserEntity user = userRepository.findByIdAndTenantId(userId, tenantId).orElse(null);
        if (user == null || !tenantId.equals(user.getTenantId()) || !user.isActiveEmployee()) {
            return new SessionCheck(false, false);
        }
        Instant changedAt = user.getPasswordChangedAt();
        // JWT iat 只有秒级精度，允许不足 1 秒的精度截断差，超过则视为改密前签发的旧会话。
        if (changedAt != null && issuedAt.toInstant().isBefore(changedAt.minusNanos(999_999_999))) {
            return new SessionCheck(false, false);
        }
        return new SessionCheck(true, user.isMustChangePassword());
    }

    /** 检查账号是否因连续密码错误处于锁定期，返回剩余秒数（0 表示未锁定）。 */
    public long remainingLockSeconds(UserEntity user) {
        Instant until = user.getLockedUntil();
        if (until == null) return 0;
        long secs = Duration.between(Instant.now(), until).getSeconds();
        return secs > 0 ? secs : 0;
    }
}
