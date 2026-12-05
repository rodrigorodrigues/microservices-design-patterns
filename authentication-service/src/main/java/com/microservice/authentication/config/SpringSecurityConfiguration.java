package com.microservice.authentication.config;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.microservice.authentication.common.model.Authentication;
import com.microservice.authentication.repository.WebauthnRegistrationRepository;
import com.microservice.authentication.service.CustomOidcUserService;
import com.microservice.authentication.service.GenerateToken;
import com.microservice.authentication.service.TokenResponse;
import com.microservice.web.common.util.CustomDefaultErrorAttributes;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.webmvc.error.DefaultErrorAttributes;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.data.mongodb.repository.config.EnableMongoRepositories;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.WebAuthnConfigurer;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.config.annotation.web.configurers.ott.OneTimeTokenLoginConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2AccessTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2RefreshTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.authentication.logout.LogoutSuccessHandler;
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.context.request.ServletWebRequest;

import static org.springframework.security.config.Customizer.withDefaults;

@Slf4j
@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
@EnableMongoRepositories(basePackageClasses = WebauthnRegistrationRepository.class)
public class SpringSecurityConfiguration {
    private final JsonMapper jsonMapper;

    private final CustomDefaultErrorAttributes customDefaultErrorAttributes;

    private final JwtDecoder jwtDecoder;

    private final CustomOidcUserService customOidcUserService;

    private final LogoutSuccessHandler logoutSuccessHandler;

    private final UserDetailsService userDetailsService;

    private final JavaMailSender javaMailSender;

    private final GenerateToken generateToken;

    // Where the browser lands after a successful form/Google login when no page was saved before it
    // (/react-webapp in production; the React app then reads the session through /api/authenticatedUser).
    @Value("${com.microservice.authentication.default-success-url:/}")
    private String defaultSuccessUrl;

    private OAuth2TokenGenerator<?> oauth2TokenGenerator;

    static final String[] WHITELIST = {
        // -- swagger ui
        "/v3/api-docs/**",
        "/swagger-resources",
        "/swagger-resources/**",
        "/configuration/ui",
        "/configuration/security",
        "/swagger-ui.html",
        "/webjars/**",
        "/*.js",
        "/*.css",
        "/*.html",
        "/favicon.ico",
        // other public endpoints of your API may be appended to this array
        "/actuator/info",
        "/actuator/health/**",
        "/actuator/prometheus",
        "/error",
        "/.well-known/**",
        "/api/refreshToken",
        "/api/csrf",
        "/ott/generate",
        "/webauthn/options",
        "/oauth2/**",
        "/connect/**",
        "/userInfo",
        "/login/**"
    };

    @Order(1)
    @Bean
    public SecurityFilterChain oauth2ServerSecurityFilterChain(HttpSecurity http) throws Exception {
        log.info("oauth2ServerSecurityFilterChain");
        OAuth2AuthorizationServerConfigurer authorizationServerConfigurer = new OAuth2AuthorizationServerConfigurer();
        RequestMatcher endpointMatchers = authorizationServerConfigurer.getEndpointsMatcher();

        http
            .securityMatcher(new OrRequestMatcher(endpointMatchers))
            // Redirect to the login page when not authenticated from the
            // authorization endpoint
            .exceptionHandling((exceptions) -> exceptions
                .defaultAuthenticationEntryPointFor(
                    new LoginUrlAuthenticationEntryPoint("/login"),
                    new MediaTypeRequestMatcher(MediaType.TEXT_HTML)
                ))
            .formLogin(withDefaults())
            .csrf(csrf -> csrf.ignoringRequestMatchers(endpointMatchers))
            .apply(authorizationServerConfigurer);
        return http
            // Accept access tokens for User Info and/or Client Registration
            .oauth2ResourceServer(resourceServer -> resourceServer.jwt(withDefaults()))
            .build();

//        OAuth2AuthorizationServerConfiguration.applyDefaultSecurity(http);
        /*http.with(OAuth2AuthorizationServerConfigurer.authorizationServer(), Customizer.withDefaults());

        http.getConfigurer(OAuth2AuthorizationServerConfigurer.class)
            .oidc(oidc -> oidc.clientRegistrationEndpoint(Customizer.withDefaults()));*/

        /*return http
            // Redirect to the login page when not authenticated from the
            // authorization endpoint
            .exceptionHandling((exceptions) -> exceptions
                .defaultAuthenticationEntryPointFor(
                    new LoginUrlAuthenticationEntryPoint("/login"),
                    new MediaTypeRequestMatcher(MediaType.TEXT_HTML)
                ))
            // Accept access tokens for User Info and/or Client Registration
            .oauth2ResourceServer(resourceServer -> resourceServer.jwt(withDefaults()))
            .build();*/
    }

    @Bean
    @Order(2)
    SecurityFilterChain authenticateSecurityFilterChain(HttpSecurity http) throws Exception {
        log.info("authenticateSecurityFilterChain");
        return http
            .securityMatcher("/api/**", "/", "/error", "/actuator/**")
            .authorizeHttpRequests(a -> a.requestMatchers(WHITELIST).permitAll()
                .requestMatchers("/actuator/**").hasRole("ADMIN")
                .anyRequest().authenticated())
            .formLogin(f -> f.loginProcessingUrl("/api/authenticate").permitAll()
                .successHandler(successHandler())
                .failureHandler(authenticationFailureHandler()))
            .logout(l -> l.logoutUrl("/api/logout")
                .deleteCookies("SESSIONID")
                .logoutSuccessHandler((request, response, authentication) -> {
                    response.setStatus(HttpStatus.OK.value());
                    response.getWriter().flush();
                })
                .logoutRequestMatcher(PathPatternRequestMatcher.pathPattern(HttpMethod.GET, "/api/logout"))
                .invalidateHttpSession(true))
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.NEVER)
                .sessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy()))
            .csrf(c -> c.csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
            // A 401 from an API call (e.g. the React app checking /api/authenticatedUser) must not become the page
            // the browser is sent to after the next Google/form login.
            .requestCache(c -> c.requestCache(new NullRequestCache()))
            .exceptionHandling(e -> e.authenticationEntryPoint(this::handleErrorResponse))
            .oauth2ResourceServer(o -> o.accessDeniedHandler(this::handleErrorResponse)
                .authenticationEntryPoint(this::handleErrorResponse)
                .jwt(jwtConfigurer -> jwtConfigurer.decoder(jwtDecoder).jwtAuthenticationConverter(jwtAuthenticationConverter())))
            .cors(withDefaults())
            .build();
    }

    @Bean
    @Order(3)
    public SecurityFilterChain loginSecurityFilterChain(HttpSecurity http,
        @Value("${TOKEN_HOST:http://localhost:9998}") String tokenHost,
        WebAuthnProperties webAuthnProperties,
        ClientRegistrationRepository clientRegistrationRepository)
        throws Exception {
        log.info("loginSecurityFilterChain");
        return http
            .securityMatcher("/ott/generate", "/webauthn/**", "/login/**", "/*.js", "/*.css", "/oauth2/**", "/connect/register")
            .authorizeHttpRequests((authorize) -> authorize
                .requestMatchers(WHITELIST).permitAll()
                .anyRequest().authenticated()
            )
            //.csrf(c -> c.ignoringRequestMatchers("/webauthn/**"))
            .csrf(c -> c.csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
            .oneTimeTokenLogin(oneTimeTokenLogin(tokenHost))
            .webAuthn(webAuthnConfigurer(webAuthnProperties))
            .oauth2Login(o -> o.successHandler(successHandler())
                .userInfoEndpoint(u -> u.oidcUserService(customOidcUserService))
                .authorizationEndpoint(a -> a.authorizationRequestResolver(offlineAccessRequestResolver(clientRegistrationRepository))))
            // Form login handles the redirect to the login page from the
            // authorization server filter chain
            .formLogin(c -> c.successHandler(successHandler())
                .failureHandler(authenticationFailureHandler()))
            .logout(l -> l.logoutSuccessUrl("/logout")
                .deleteCookies("SESSIONID")
                .logoutSuccessHandler(logoutSuccessHandler)
                .logoutRequestMatcher(PathPatternRequestMatcher.pathPattern(HttpMethod.GET, "/logout"))
                .invalidateHttpSession(true))
            .build();
    }

    /**
     * Google only issues a refresh_token on the *first* consent for a given user
     * (subsequent authorization_code exchanges without these params come back with
     * no refresh_token at all) - access_type=offline requests one, prompt=consent
     * forces the consent screen so it's actually reissued if the user already
     * granted access before this change shipped.
     */
    private OAuth2AuthorizationRequestResolver offlineAccessRequestResolver(ClientRegistrationRepository clientRegistrationRepository) {
        DefaultOAuth2AuthorizationRequestResolver resolver = new DefaultOAuth2AuthorizationRequestResolver(
            clientRegistrationRepository, OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI);
        resolver.setAuthorizationRequestCustomizer(customizer -> customizer.additionalParameters(params -> {
            params.put("access_type", "offline");
            params.put("prompt", "consent");
        }));
        return resolver;
    }

    private Customizer<WebAuthnConfigurer<HttpSecurity>> webAuthnConfigurer(WebAuthnProperties webAuthnProperties) {
        return c -> c
            .allowedOrigins(webAuthnProperties.allowedOrigins())
            .rpId(webAuthnProperties.rpId())
            .rpName(webAuthnProperties.rpName());
    }

    private Customizer<OneTimeTokenLoginConfigurer<HttpSecurity>> oneTimeTokenLogin(String tokenHost) {
        return c -> c.tokenGenerationSuccessHandler((request, response, oneTimeToken) -> {
            Authentication authentication = (Authentication) userDetailsService.loadUserByUsername(oneTimeToken.getUsername());
            var msg = String.format("go to %s/login/ott?token=%s", tokenHost, oneTimeToken.getTokenValue());
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom("noreply@spendingbetter.com");
            message.setTo(authentication.getEmail());
            message.setSubject("One Time Login");
            message.setText(msg);
            javaMailSender.send(message);

            System.out.println(msg);
            response.setContentType(MediaType.TEXT_PLAIN_VALUE);
            response.getWriter().print("you've got console mail!");
        });
    }

    @Bean
    public OAuth2TokenGenerator<?> tokenGenerator(JWKSource<SecurityContext> jwkSource, OAuth2TokenCustomizer<JwtEncodingContext> jwtTokenCustomizer, ObjectProvider<SpringSecurityConfiguration> configProvider) {
        // Set the token generator on the config after bean creation to avoid circular dependency
        SpringSecurityConfiguration config = configProvider.getIfAvailable();

        JwtEncoder jwtEncoder = new NimbusJwtEncoder(jwkSource);
        JwtGenerator jwtGenerator = new JwtGenerator(jwtEncoder);
        jwtGenerator.setJwtCustomizer(jwtTokenCustomizer);
        OAuth2AccessTokenGenerator accessTokenGenerator = new OAuth2AccessTokenGenerator();
        OAuth2RefreshTokenGenerator refreshTokenGenerator = new OAuth2RefreshTokenGenerator();
        OAuth2TokenGenerator<?> tokenGenerator = new DelegatingOAuth2TokenGenerator(jwtGenerator, accessTokenGenerator, refreshTokenGenerator);

        if (config != null) {
            config.oauth2TokenGenerator = tokenGenerator;
        }

        return tokenGenerator;
    }

    @Bean
    public RegisteredClientRepository registeredClientRepository(RegistrationProperties props) {
        RegisteredClient registrarClient = RegisteredClient.withId(UUID.randomUUID().toString())
            .clientId(props.registrarClientId())
            .clientSecret(props.registrarClientSecret())
            .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
            .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
            .clientSettings(ClientSettings.builder()
                .requireProofKey(false)
                .requireAuthorizationConsent(false)
                .build())
            .scope("client.create")
            .scope("client.read")
            .build();

        RegisteredClientRepository delegate = new InMemoryRegisteredClientRepository(registrarClient);
        return new CustomRegisteredClientRepository(delegate);
    }

    @ConfigurationProperties(prefix = "baeldung.security.server.registration")
    public record RegistrationProperties (
        String registrarClientId,
        String registrarClientSecret
    ) {}

    @ConfigurationProperties(prefix = "com.microservice.authentication.webauthn")
    public record WebAuthnProperties (
        String rpName,
        String rpId,
        Set<String> allowedOrigins
    ) {
        public WebAuthnProperties {
            if (rpName == null) {
                rpName = "Bootiful Passkeys";
            }
            if (rpId == null) {
                rpId = "localhost";
            }
            if (allowedOrigins == null) {
                allowedOrigins = Set.of("http://localhost:9998", "http://localhost:8080", "http://localhost:9000", "http://192.168.12:9000", "http://localhost:3000", "http://localhost:3003");
            }
        }
    }

    private void handleErrorResponse(HttpServletRequest request, HttpServletResponse response, Exception exception) throws IOException {
        log.error("Exception Handler - Error response", exception);
        HttpStatusCode status = customDefaultErrorAttributes.getHttpStatusError(exception);
        Map<String, Object> errorAttributes = customDefaultErrorAttributes.getErrorAttributes(new ServletWebRequest(request), ErrorAttributeOptions.defaults());
        errorAttributes.put("message", exception.getLocalizedMessage());
        errorAttributes.put("status", status.value());
        response.setStatus(status.value());
        response.addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().append(jsonMapper.writeValueAsString(errorAttributes));
    }

    private AuthenticationFailureHandler authenticationFailureHandler() {
        return (request, response, exception) -> {
            log.error("API - Error response", exception);
            request.setAttribute(DefaultErrorAttributes.class.getName() + ".ERROR", exception);
            if (validateApiPath(request)) {
                Map<String, Object> errorAttributes = customDefaultErrorAttributes.getErrorAttributes(new ServletWebRequest(request), ErrorAttributeOptions.defaults());
                response.setStatus(Integer.parseInt(errorAttributes.get("status").toString()));
                response.addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().append(jsonMapper.writeValueAsString(errorAttributes));
            } else {
                new SimpleUrlAuthenticationFailureHandler().onAuthenticationFailure(request, response, exception);
            }
        };
    }

    private boolean validateApiPath(HttpServletRequest request) {
        return StringUtils.isNotBlank(request.getPathInfo()) && request.getPathInfo().startsWith("/api/") ||
            StringUtils.isNotBlank(request.getServletPath()) && request.getServletPath().startsWith("/api/");
    }

    private AuthenticationSuccessHandler successHandler() {
        return (request, response, authentication) -> {
            log.info("successHandler called with authentication: {}", authentication.getClass().getName());
            OAuth2AccessToken token;

            // Generate token using OAuth2TokenGenerator to apply customizations
            try {
                if (oauth2TokenGenerator == null) {
                    log.warn("oauth2TokenGenerator is null, falling back to GenerateToken");
                    token = generateToken.generateToken(authentication);
                } else {
                    log.info("Using oauth2TokenGenerator to generate token");
                    log.info("Authentication type: {}, principal: {}", authentication.getClass().getName(), authentication.getPrincipal().getClass().getName());

                    DefaultOAuth2TokenContext.Builder tokenContextBuilder = DefaultOAuth2TokenContext.builder()
                        .tokenType(OAuth2TokenType.ACCESS_TOKEN)
                        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                        .principal(authentication);

                    OAuth2TokenContext tokenContext = tokenContextBuilder.build();
                    log.info("Token context created, calling generate...");
                    OAuth2Token generatedToken = oauth2TokenGenerator.generate(tokenContext);
                    log.info("Generated token: {}, type: {}", generatedToken, generatedToken != null ? generatedToken.getClass().getName() : "null");

                    if (generatedToken instanceof OAuth2AccessToken) {
                        token = (OAuth2AccessToken) generatedToken;
                        log.info("Successfully generated OAuth2AccessToken");
                    } else {
                        log.warn("Generated token is not OAuth2AccessToken, falling back");
                        token = generateToken.generateToken(authentication);
                    }
                }
            } catch (Exception e) {
                log.error("Failed to generate token using OAuth2TokenGenerator, falling back to GenerateToken", e);
                token = generateToken.generateToken(authentication);
            }

            // Set directly on the live HttpSession for this request (rather than looking it up
            // via sessionRepository.findById()) - Spring Session hasn't committed a brand-new
            // session to the store yet at this point mid-request, so findById() would miss it
            // and fall back to creating an unrelated orphan session that the browser's SESSION
            // cookie never actually points to.
            HttpSession httpSession = request.getSession();
            // The /api chain never creates sessions (SessionCreationPolicy.NEVER), so the form login could not save its
            // SecurityContext before this handler created the session. Save it now, or the next request that only
            // carries the session cookie (/api/authenticatedUser on page load) is anonymous and gets 401.
            httpSession.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, SecurityContextHolder.getContext());
            String sessionId = httpSession.getId();
            log.debug("sessionId: {}", sessionId);
            // Refresh token is opaque and self-issued (not Google's) - it's only
            // ever validated against what's stored in this same Redis-backed
            // session (see AuthenticatedUserController#refreshToken), so a random
            // UUID is sufficient; rotated on every refresh.
            String refreshToken = UUID.randomUUID().toString();
            httpSession.setAttribute("token", token);
            httpSession.setAttribute("refreshToken", refreshToken);
            if (validateApiPath(request)) {
                response.addHeader(HttpHeaders.AUTHORIZATION, String.format("%s %s", token.getTokenType().getValue(), token.getTokenValue()));
                response.addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
                response.addHeader("sessionId", sessionId);
                response.setStatus(HttpStatus.OK.value());
                response.getWriter().append(jsonMapper.writeValueAsString(TokenResponse.from(token, refreshToken)));
            } else {
                // Check if this is from Android OAuth2 flow or OAuth2 authentication
                String referer = request.getHeader("Referer");
                String userAgent = request.getHeader("User-Agent");
                boolean isOAuth2 = authentication instanceof org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;

                log.debug("Success handler - User-Agent: {}, Referer: {}, isOAuth2: {}", userAgent, referer, isOAuth2);

                // If coming from Android, OAuth2 login, or explicitly requesting Android callback
                if (userAgent != null && userAgent.toLowerCase().contains("android")) {
                    log.info("Redirecting to Android OAuth2 callback (isOAuth2: {}, userAgent: {})", isOAuth2, userAgent);
                    response.sendRedirect("/api/android/oauth2/callback");
                } else {
                    log.info("Using default success handler (default target: {})", defaultSuccessUrl);
                    SavedRequestAwareAuthenticationSuccessHandler handler = new SavedRequestAwareAuthenticationSuccessHandler();
                    handler.setDefaultTargetUrl(defaultSuccessUrl);
                    handler.onAuthenticationSuccess(request, response, authentication);
                }
            }
        };
    }

    private JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter jwtGrantedAuthoritiesConverter = new JwtGrantedAuthoritiesConverter();
        jwtGrantedAuthoritiesConverter.setAuthoritiesClaimName("authorities");
        jwtGrantedAuthoritiesConverter.setAuthorityPrefix("");
        JwtAuthenticationConverter jwtAuthenticationConverter = new JwtAuthenticationConverter();
        jwtAuthenticationConverter.setJwtGrantedAuthoritiesConverter(jwtGrantedAuthoritiesConverter);
        return jwtAuthenticationConverter;
    }
}
