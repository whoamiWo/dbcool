package com.nocobase.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.nocobase.audit.AuditLogEntity;
import com.nocobase.audit.AuditLogRepository;
import com.nocobase.audit.AuditService;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Tag("pg")
@Testcontainers(disabledWithoutDocker = true)
class LoginFailureServicePgIT {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void failedLoginSurvivesRollbackOfCallingLoginTransaction() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean("dataSource", DataSource.class, () -> dataSource());
            context.register(Config.class);
            context.refresh();
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            jdbc.execute("CREATE TABLE users (id UUID PRIMARY KEY, username VARCHAR(64) NOT NULL, "
                    + "password_hash TEXT, password_set BOOLEAN NOT NULL DEFAULT TRUE, tenant_id VARCHAR(64) NOT NULL, "
                    + "display_name TEXT, email TEXT, enabled BOOLEAN NOT NULL DEFAULT TRUE, created_at TIMESTAMPTZ NOT NULL, "
                    + "department_id UUID, position TEXT, manager_id UUID, phone TEXT, avatar_url TEXT, employee_no TEXT, "
                    + "status TEXT, joined_at TIMESTAMPTZ, external_source TEXT, external_id TEXT, disable_reason TEXT, "
                    + "must_change_password BOOLEAN NOT NULL DEFAULT FALSE, password_changed_at TIMESTAMPTZ, "
                    + "failed_login_attempts INT NOT NULL DEFAULT 0, locked_until TIMESTAMPTZ)");
            jdbc.execute("CREATE TABLE audit_log (id UUID PRIMARY KEY, tenant_id VARCHAR(64) NOT NULL, "
                    + "user_id VARCHAR(64) NOT NULL, username VARCHAR(64), action VARCHAR(32) NOT NULL, "
                    + "resource VARCHAR(64) NOT NULL, resource_id VARCHAR(64), payload_json TEXT, ip VARCHAR(45), "
                    + "user_agent VARCHAR(255), created_at TIMESTAMPTZ NOT NULL)");
            UUID userId = UUID.randomUUID();
            jdbc.update("INSERT INTO users (id, username, password_hash, tenant_id, enabled, created_at) "
                    + "VALUES (?, 'alice', 'hash', 'tenant_pg', TRUE, NOW())", userId);
            UserEntity user = context.getBean(UserRepository.class).findById(userId).orElseThrow();
            LoginFailureService service = context.getBean(LoginFailureService.class);
            TransactionTemplate outer = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));

            for (int i = 0; i < 5; i++) {
                outer.execute(status -> {
                    service.record(user, "bad_password");
                    status.setRollbackOnly();
                    return null;
                });
            }

            Map<String, Object> persisted = jdbc.queryForMap(
                    "SELECT failed_login_attempts, locked_until FROM users WHERE id = ?", userId);
            assertThat(((Number) persisted.get("failed_login_attempts")).intValue()).isZero();
            assertThat(persisted.get("locked_until")).isNotNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action='auth.login.failed'",
                    Integer.class)).isEqualTo(5);
        }
    }

    private static DataSource dataSource() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        return ds;
    }

    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = {UserRepository.class, AuditLogRepository.class})
    static class Config {
        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan("com.nocobase.auth", "com.nocobase.audit");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            Map<String, Object> properties = new HashMap<>();
            properties.put("hibernate.hbm2ddl.auto", "none");
            properties.put("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect");
            factory.setJpaPropertyMap(properties);
            return factory;
        }

        @Bean
        PlatformTransactionManager transactionManager(LocalContainerEntityManagerFactoryBean factory) {
            return new JpaTransactionManager(factory.getObject());
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        AuditService auditService(AuditLogRepository repository) {
            return new AuditService(repository, new com.fasterxml.jackson.databind.ObjectMapper());
        }

        @Bean
        LoginFailureService loginFailureService(UserRepository repository, AuditService audit) {
            return new LoginFailureService(repository, audit);
        }
    }
}
