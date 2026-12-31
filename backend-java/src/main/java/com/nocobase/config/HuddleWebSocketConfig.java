package com.nocobase.config;

import com.nocobase.auth.JwtService;
import com.nocobase.im.HuddleSignalingHandler;
import com.nocobase.realtime.StompHandshakeInterceptor;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * Huddle 原生 WebSocket 信令配置。
 *
 * <p>信令端点 {@code /ws/huddle}（原生 WS，不走 STOMP，鉴权由
 * {@link com.nocobase.config.SecurityConfig#securityFilterChain} 中的
 * "/ws/im/**" 放行规则 + {@link StompHandshakeInterceptor} 共享 JWT 校验）。
 *
 * <p>多副本部署时通过 Redis pub/sub（频道 {@link HuddleSignalingHandler#REDIS_CHANNEL}）
 * 跨实例转发信令，各副本收到远程消息后发给本机房间成员。
 */
@Configuration
@EnableWebSocket
public class HuddleWebSocketConfig implements WebSocketConfigurer {

    private final JwtService jwtService;
    private final HuddleSignalingHandler huddleSignalingHandler;
    private final SecurityConfig securityConfig;
    private final com.nocobase.auth.UserStatusService userStatusService;
    private final com.nocobase.auth.PasswordSecurityService passwordSecurityService;

    public HuddleWebSocketConfig(JwtService jwtService, HuddleSignalingHandler huddleSignalingHandler,
                                 SecurityConfig securityConfig,
                                 com.nocobase.auth.UserStatusService userStatusService,
                                 com.nocobase.auth.PasswordSecurityService passwordSecurityService) {
        this.jwtService = jwtService;
        this.huddleSignalingHandler = huddleSignalingHandler;
        this.securityConfig = securityConfig;
        this.userStatusService = userStatusService;
        this.passwordSecurityService = passwordSecurityService;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(huddleSignalingHandler, "/ws/huddle")
                .addInterceptors(new StompHandshakeInterceptor(jwtService, userStatusService, passwordSecurityService))
                // PHASE114 加固: 原为 "*" 任意源放行，现与 REST 同源白名单对齐
                .setAllowedOriginPatterns(securityConfig.allowedOrigins().toArray(new String[0]));
    }

    /**
     * 订阅 Redis Huddle 信令频道，将远程副本的消息交给
     * {@link HuddleSignalingHandler#onRemoteMessage(String)} 分发给本机房间成员。
     * 与 {@code RedisStompBridgeConfig} 同样的容器方式，不另起 Redis 连接配置。
     */
    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
            prefix = "app.websocket.redis-bridge", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public RedisMessageListenerContainer huddleBridgeListenerContainer(
            RedisConnectionFactory connectionFactory,
            HuddleSignalingHandler huddleSignalingHandler
    ) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(
                (message, pattern) -> {
                    byte[] body = message.getBody();
                    if (body != null) {
                        huddleSignalingHandler.onRemoteMessage(new String(body, StandardCharsets.UTF_8));
                    }
                },
                new ChannelTopic(HuddleSignalingHandler.REDIS_CHANNEL));
        return container;
    }
}
