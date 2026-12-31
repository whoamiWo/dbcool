package com.nocobase.testsupport;

import java.util.Arrays;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * test profile 专用隔离 Redis（Testcontainers）。
 *
 * <p>生产代码的 refresh token、限流与 WebSocket 桥接均依赖真实 Redis，测试环境不得
 * 通过内存降级或关闭安全链路绕过。激活 test profile 时启动独立 Redis 容器，并覆盖
 * spring.data.redis.host / port，避免连接开发机 localhost:6379 或其他项目容器。
 *
 * <p>如需外部指定测试 Redis，可显式传入 -DTEST_REDIS_EXTERNAL_HOST=...（可选 TEST_REDIS_EXTERNAL_PORT）。
 */
public class TestRedisEnvironmentPostProcessor implements EnvironmentPostProcessor {

    private static final Object LOCK = new Object();
    private static GenericContainer<?> sharedRedis;

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!Arrays.asList(environment.getActiveProfiles()).contains("test")) {
            return;
        }
        String externalHost = System.getProperty("TEST_REDIS_EXTERNAL_HOST",
                environment.getProperty("TEST_REDIS_EXTERNAL_HOST"));
        if (externalHost != null && !externalHost.isBlank()) {
            String port = System.getProperty("TEST_REDIS_EXTERNAL_PORT",
                    environment.getProperty("TEST_REDIS_EXTERNAL_PORT", "6379"));
            environment.getPropertySources().addFirst(new MapPropertySource(
                    "testRedisExternal", Map.of("spring.data.redis.host", externalHost,
                            "spring.data.redis.port", Integer.parseInt(port))));
            return;
        }
        GenericContainer<?> redis = getOrStartSharedRedis();
        environment.getPropertySources().addFirst(new MapPropertySource(
                "testRedisContainer", Map.of(
                        "spring.data.redis.host", redis.getHost(),
                        "spring.data.redis.port", redis.getMappedPort(6379))));
    }

    private static GenericContainer<?> getOrStartSharedRedis() {
        synchronized (LOCK) {
            if (sharedRedis != null && sharedRedis.isRunning()) {
                return sharedRedis;
            }
            GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                    .withExposedPorts(6379);
            container.start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    container.stop();
                } catch (Exception ignored) {
                    // 退出清理失败不影响测试结果
                }
            }));
            sharedRedis = container;
            return container;
        }
    }
}
