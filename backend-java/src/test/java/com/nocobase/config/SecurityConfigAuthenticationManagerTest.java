package com.nocobase.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class SecurityConfigAuthenticationManagerTest {

    @Test
    void authenticationManagerDoesNotDelegateToSelfAndRejectsUnsupportedTokens() {
        SecurityConfig config = new SecurityConfig(null, null, null, null, null);
        AuthenticationManager manager = config.authenticationManager(null, null);
        assertThatThrownBy(() -> manager.authenticate(
                new UsernamePasswordAuthenticationToken("nobody", "wrong")))
                .isInstanceOf(BadCredentialsException.class);
    }
}
