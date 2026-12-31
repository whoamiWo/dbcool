package com.nocobase.config;

import com.nocobase.apikey.ApiKeyFilter;
import com.nocobase.auth.JwtAuthFilter;
import com.nocobase.auth.MdcFilter;
import com.nocobase.ratelimit.GlobalRateLimitFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Spring Security 6 配置.
 *
 * <p>Week 4:启用 JWT 过滤器,CORS 放开,部分端点免认证.
 */
@Configuration
@EnableMethodSecurity(prePostEnabled = true, proxyTargetClass = true)
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    /** Week 42 D5.2: API Key 鉴权过滤器，先于 JWT 尝试。 */
    private final ApiKeyFilter apiKeyFilter;
    /** PHASE 60 R1: 全局限流过滤器，早于认证返回 401。 */
    private final GlobalRateLimitFilter globalRateLimitFilter;
    private final com.nocobase.quota.TenantQuotaFilter tenantQuotaFilter;


    /** PHASE114: 统一 CORS/WS 允许来源，读取 app.cors.allowed-origins（默认 dev 本地） */
    @Value("${app.cors.allowed-origins:http://localhost:5173,http://localhost:3000,http://localhost}")
    private String allowedOriginsRaw;

    /** PHASE10: OIDC 登录成功处理器（仅 OIDC 完整配置且 discovery 成功时注册，否则为 null）。 */
    private final com.nocobase.auth.oidc.OidcLoginSuccessHandler oidcSuccessHandler;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
            oidcClientRegistrationRepository;

    private boolean isOidcReady() {
        if (oidcSuccessHandler == null || oidcClientRegistrationRepository == null) {
            return false;
        }
        try {
            return oidcClientRegistrationRepository
                    .findByRegistrationId(com.nocobase.auth.oidc.OidcConfig.REGISTRATION_ID) != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    public SecurityConfig(JwtAuthFilter jwtAuthFilter, ApiKeyFilter apiKeyFilter,
                          GlobalRateLimitFilter globalRateLimitFilter,
                          com.nocobase.quota.TenantQuotaFilter tenantQuotaFilter,
                          @org.springframework.beans.factory.annotation.Autowired(required = false)
                                  com.nocobase.auth.oidc.OidcLoginSuccessHandler oidcSuccessHandler) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.apiKeyFilter = apiKeyFilter;
        this.globalRateLimitFilter = globalRateLimitFilter;
        this.tenantQuotaFilter = tenantQuotaFilter;
        this.oidcSuccessHandler = oidcSuccessHandler;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * 构建 Spring Security 内部 {@link org.springframework.security.authentication.AuthenticationManager}。
     *
     * <p><b>切勿</b>写成 {@code return config.getAuthenticationManager()}：本项目账密登录由
     * {@code AuthService} 直接校验，容器里没有 Spring {@code AuthenticationProvider} Bean，
     * {@code AuthenticationConfiguration} 构建出 null 后会回退按类型查找唯一的
     * {@code AuthenticationManager} Bean —— 即本 Bean 自身，形成代理自引用，首次认证调用即
     * 无限自委托 {@code StackOverflowError}（OIDC 回调 /login/oauth2/code/* 实测触发 401/500）。
     *
     * <p>这里显式以 {@code OAuth2LoginConfigurer} 注入的 OAuth2/OIDC 登录 Provider 构造独立的
     * {@code ProviderManager}，无 OIDC Provider 时同样安全拒绝，不引用自身。
     */
    @Bean
    @org.springframework.context.annotation.Primary
    public org.springframework.security.authentication.AuthenticationManager authenticationManager(
            @org.springframework.beans.factory.annotation.Autowired(required = false)
            org.springframework.security.oauth2.client.authentication.OAuth2LoginAuthenticationProvider oAuth2LoginAuthenticationProvider,
            @org.springframework.beans.factory.annotation.Autowired(required = false)
            org.springframework.security.oauth2.client.oidc.authentication.OidcAuthorizationCodeAuthenticationProvider oidcAuthorizationCodeAuthenticationProvider) {
        java.util.List<org.springframework.security.authentication.AuthenticationProvider> providers =
                new java.util.ArrayList<>();
        if (oAuth2LoginAuthenticationProvider != null) {
            providers.add(oAuth2LoginAuthenticationProvider);
        }
        if (oidcAuthorizationCodeAuthenticationProvider != null) {
            providers.add(oidcAuthorizationCodeAuthenticationProvider);
        }
        if (providers.isEmpty()) {
            // ProviderManager 禁止空列表；未启用 OIDC 时所有 Spring Security 内部认证一律拒绝
            //（账密登录走 AuthService 自有校验，不经此 AuthenticationManager）。
            providers.add(new org.springframework.security.authentication.AuthenticationProvider() {
                @Override
                public org.springframework.security.core.Authentication authenticate(
                        org.springframework.security.core.Authentication authentication)
                        throws org.springframework.security.core.AuthenticationException {
                    throw new org.springframework.security.authentication.BadCredentialsException("未配置可用的认证方式");
                }

                @Override
                public boolean supports(Class<?> authentication) {
                    return true;
                }
            });
        }
        org.springframework.security.authentication.ProviderManager manager =
                new org.springframework.security.authentication.ProviderManager(providers);
        manager.setEraseCredentialsAfterAuthentication(true);
        return manager;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // 公开端点
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/refresh").permitAll()
                        // OIDC 一次性 code 本身即交换凭证；服务层校验 TTL 并原子消费。
                        .requestMatchers(HttpMethod.POST, "/api/auth/oidc/exchange").permitAll()
                        // OIDC 可用性探测与授权码流程入口/回调（IdP 302 回调无 JWT）。
                        .requestMatchers(HttpMethod.GET, "/api/auth/oidc/config").permitAll()
                        .requestMatchers(HttpMethod.GET, "/oauth2/authorization/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/login/oauth2/code/**").permitAll()
                        .requestMatchers("/api/health").permitAll()
                        .requestMatchers("/api/health/**").permitAll()
                        // 钉钉嵌入:扫码登录与服务端回调无法携带 JWT,必须匿名放行。
                        // Stage 1 安全收口:审批回调的 HMAC-SHA256 签名校验(含 5 分钟时间窗 + 常量时间比较)
                        // 在 DingTalkController.approvalCallback 内完成,签名无效返 401(见 L187-256)。
                        // SecurityConfig 仅负责链路可达,不做裸放行。
                        .requestMatchers(HttpMethod.POST, "/api/dingtalk/login").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/dingtalk/auth-url").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/dingtalk/auth-url").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/dingtalk/approval-callback").permitAll()
                        // PHASE62: 第三方 webhook 回调端点必须匿名放行 ——
                        // Slack / 飞书 / 钉钉 / 企微 / Mattermost 的回调请求**不可能**携带我方 JWT,
                        // 若不放行则全部 401,入站链路在生产上形同虚设(实测:不带 token → 401)。
                        // 安全防线**不在**这里,而在各 Controller 内的签名校验:
                        //   - Slack    : SlackController:129 verifySignature(HMAC-SHA256 + 5 分钟窗)
                        //   - 钉钉     : DingTalkController events(HMAC-SHA256 + Base64)
                        //   - Mattermost: token 校验,且 require-token 默认 true(fail-close)
                        // 签名无效一律 401,故放行不等于裸奔。
                        .requestMatchers(HttpMethod.POST, "/api/slack/events").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/feishu/events").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/mattermost/webhook/incoming").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/wecom/callback").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/dingtalk/events").permitAll()
                        // B4 钉钉 AI 卡片按钮回调：钉钉服务器发起，无 JWT，靠 HMAC 验签兜底
                        .requestMatchers(HttpMethod.POST, "/api/dingtalk/ai-card/callback").permitAll()
                        // Wave4 待办池 #6a：工作流 webhook 触发 —— 外部系统无 JWT，
                        // 鉴权靠 URL 中的随机 token 与 trigger_json.token 常量时间比较（未命中 404）。
                        // 另有 GlobalRateLimitFilter 限流兜底（回调入站维度）。
                        .requestMatchers(HttpMethod.POST, "/api/workflows/webhook/*").permitAll()
                        // Actuator: 生产 profile 下仅 health 匿名，其他需要认证。
                        // /actuator/health/** 同时放行：readiness/liveness 探针
                        // （K8s probes enabled）与分组健康端点同属只读健康信息；
                        // show-details=when_authorized 保证匿名只拿到聚合状态。
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        // PHASE104 审计修正：Prometheus 的 scrape 是匿名 HTTP GET，无法携带 JWT。
                        // 实测 /actuator/prometheus 返回 401 → Prometheus 抓取目标永远 down，
                        // 5xx / P99 告警规则取不到数据，整个监控链路空转。
                        // 此处**仅**放行 metrics 端点；/actuator/env、/actuator/heapdump 等
                        // 敏感端点仍由下一行 /actuator/** 要求认证。
                        .requestMatchers("/actuator/prometheus").permitAll()
                        .requestMatchers("/actuator/**").authenticated()
                        // 统一实时消息总线:WS 握手无法携带 Authorization 头,
                        // 鉴权交由 StompHandshakeInterceptor 在握手阶段完成。
                        // 注意只放行 /ws/im/** —— 不放行 /ws/**,避免既有 /ws/alerts
                        // (原生端点,自身无鉴权)被一并暴露。
                        .requestMatchers("/ws/im/**").permitAll()
                        // Huddle WebRTC 信令:原生 WS,同样无法携带 Authorization 头,
                        // 握手鉴权由 StompHandshakeInterceptor 统一完成。
                        .requestMatchers("/ws/huddle").permitAll()
                        // PHASE10: 公开表单填写（免登录）—— 外部用户凭 share_token 访问。
                        // 安全防线不在链路放行，而在 FormService.getByShareToken 的
                        // token 查表校验：无效/已撤销一律 404（不返回 403，
                        // 避免泄露表单是否存在）。与钉钉/飞书回调同一放行原则。
                        .requestMatchers(HttpMethod.GET, "/api/forms/public/*").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/forms/public/*/submit").permitAll()
                        // Swagger / OpenAPI — 仅 dev profile 放行，生产默认关闭
                        // PHASE95 R4: /v3/api-docs 在 docker/profile 已关闭
                        .requestMatchers("/swagger-ui/**", "/swagger-ui.html",
                                        "/swagger-resources/**", "/webjars/**").permitAll()
                        // 其他全部需要认证
                        .anyRequest().authenticated()
                )
                .exceptionHandling(ex -> ex
                        // 只有 AuthenticationException / AccessDeniedException 才走这里
                        // 业务异常 (ResponseStatusException) 由 Spring MVC 的 @ControllerAdvice 处理
                        .authenticationEntryPoint((req, res, e) -> {
                            res.setStatus(401);
                            res.setContentType("application/json");
                            res.getWriter().write("{\"code\":1001,\"message\":\"未认证\",\"data\":{}}");
                        })
                        .accessDeniedHandler((req, res, e) -> {
                            res.setStatus(403);
                            res.setContentType("application/json");
                            res.getWriter().write("{\"code\":1002,\"message\":\"无权限\",\"data\":{}}");
                        })
                )
                .addFilterBefore(globalRateLimitFilter, UsernamePasswordAuthenticationFilter.class)
                // Week 42 D5.2: API Key filter 先于 JWT — 外部系统用 X-Api-Key
                .addFilterBefore(apiKeyFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
                // PHASE92：租户配额必须在**认证之后**才能拿到 tenantId
                // （放在 JwtAuthFilter 之前会因 SecurityContext 为空而整段跳过，
                //  表现为"配额写了但从不生效"）。
                // 注意：addFilterAfter 必须写在 addFilterBefore(jwtAuthFilter, …)
                // **之后** —— 否则 JwtAuthFilter 尚未注册 order，启动直接失败：
                // "The Filter class …JwtAuthFilter does not have a registered order"。
                .addFilterAfter(tenantQuotaFilter, JwtAuthFilter.class)
                // PHASE 56 P1-1: MDC 必须在 JWT 鉴权之后,才能从 SecurityContext
                // 读到 AuthenticatedUser 并注入 tenantId/userId 到日志 MDC。
                .addFilterAfter(new MdcFilter(), JwtAuthFilter.class);


        // PHASE10: OIDC 通用 SSO —— 仅在已配置且处理器可用时启用。
        // 未配置（app.oidc.enabled=false 或缺少 client-id）或 discovery 失败时完全不注册，
        // 保证既有账密 / 钉钉 / 飞书登录链路不受影响。
        // 注意：切勿调用 .loginPage("/oauth2/authorization/...")——OAuth2LoginConfigurer.loginPage()
        // 会同时覆盖 loginProcessingUrl（默认 /login/oauth2/code/*）与授权入口，导致 IdP 回调不被处理。
        if (isOidcReady()) {
            http.oauth2Login(oauth2 -> oauth2
                    .loginPage("/oauth2/authorization/nocobase-oidc")
                    .loginProcessingUrl("/login/oauth2/code/*")
                    .successHandler(oidcSuccessHandler));
            org.slf4j.LoggerFactory.getLogger(SecurityConfig.class)
                    .info("[SecurityConfig] OIDC 登录已启用（入口 /oauth2/authorization/nocobase-oidc，"
                            + "回调 /login/oauth2/code/nocobase-oidc → 一次性 code 交换本地 JWT）");
        }

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(allowedOrigins());
        config.setAllowedMethods(java.util.List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(java.util.List.of("*"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    /** PHASE114: 解析逗号分隔的允许来源列表，供 REST CORS 与 WebSocket 端点共用。 */
    public java.util.List<String> allowedOrigins() {
        return java.util.Arrays.stream(allowedOriginsRaw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }
}
