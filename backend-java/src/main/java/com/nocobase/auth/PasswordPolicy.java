package com.nocobase.auth;

import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 统一密码复杂度策略（个人改密、管理员重置、创建用户共用）。
 *
 * <p>规则：至少 8 位、含字母与数字、不能是常见弱口令、不能与用户名相同。
 */
public final class PasswordPolicy {

    private static final Set<String> COMMON_WEAK = Set.of(
            "admin123", "password", "password123", "12345678", "123456789", "qwerty123", "abc12345", "11111111"
    );

    private PasswordPolicy() {}

    public static void validate(String rawPassword, String username) {
        if (rawPassword == null || rawPassword.length() < 8) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码长度至少 8 位");
        }
        if (rawPassword.length() > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码长度不能超过 72 位");
        }
        boolean hasLetter = rawPassword.chars().anyMatch(Character::isLetter);
        boolean hasDigit = rawPassword.chars().anyMatch(Character::isDigit);
        if (!hasLetter || !hasDigit) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码必须同时包含字母和数字");
        }
        String lower = rawPassword.toLowerCase();
        if (COMMON_WEAK.contains(lower)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码过于常见，请更换更安全的密码");
        }
        if (username != null && !username.isBlank()
                && (lower.equals(username.toLowerCase()) || lower.contains(username.toLowerCase()) && username.length() >= 4)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码不能包含用户名");
        }
    }
}
