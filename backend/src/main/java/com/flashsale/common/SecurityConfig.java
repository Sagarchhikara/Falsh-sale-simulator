package com.flashsale.common;

import java.util.List;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.servlet.HandlerExceptionResolver;

@Configuration
class SecurityConfig {

	/** Every request passes through this chain before it reaches a controller. */
	@Bean
	SecurityFilterChain security(HttpSecurity http,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
		return http
				.cors(Customizer.withDefaults())
				// CSRF attacks rely on cookies the browser sends by itself. Our token is added by code, so they can't work.
				.csrf(csrf -> csrf.disable())
				.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(requests -> requests
						.requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login").permitAll()
						.requestMatchers(HttpMethod.GET, "/api/sales", "/api/sales/*").permitAll()
						.requestMatchers(HttpMethod.POST, "/api/races").permitAll()
						.requestMatchers(HttpMethod.GET, "/api/races/*").permitAll()
						// Protected by its signature, not by a login
						.requestMatchers(HttpMethod.POST, "/api/webhooks/payments").permitAll()
						.requestMatchers("/actuator/health/**").permitAll()
						.requestMatchers(HttpMethod.POST, "/api/sales/*/reserve").hasRole("BUYER")
						.requestMatchers("/api/orders/**", "/api/tickets/*").hasRole("BUYER")
						.requestMatchers("/api/admin/**").hasRole("ADMIN")
						.anyRequest().authenticated())
				.oauth2ResourceServer(server -> server
						.jwt(jwt -> jwt.jwtAuthenticationConverter(roleFromToken()))
						.authenticationEntryPoint((request, response, e) -> errors.resolveException(request, response, null, e)))
				// Sends 401 and 403 through ErrorHandler, so they look like every other error.
				.exceptionHandling(handling -> handling
						.authenticationEntryPoint((request, response, e) -> errors.resolveException(request, response, null, e))
						.accessDeniedHandler((request, response, e) -> errors.resolveException(request, response, null, e)))
				.build();
	}

	/** Reads our "role" claim, so role ADMIN in the token satisfies hasRole("ADMIN") above. */
	private static JwtAuthenticationConverter roleFromToken() {
		var authorities = new JwtGrantedAuthoritiesConverter();
		authorities.setAuthoritiesClaimName("role");
		authorities.setAuthorityPrefix("ROLE_");
		var converter = new JwtAuthenticationConverter();
		converter.setJwtGrantedAuthoritiesConverter(authorities);
		return converter;
	}

	@Bean
	SecretKey jwtKey(@Value("${JWT_SECRET:}") String secret) {
		return Secrets.hmacKey("JWT_SECRET", secret);
	}

	@Bean
	JwtEncoder jwtEncoder(SecretKey jwtKey) {
		return NimbusJwtEncoder.withSecretKey(jwtKey).build();
	}

	@Bean
	JwtDecoder jwtDecoder(SecretKey jwtKey) {
		return NimbusJwtDecoder.withSecretKey(jwtKey).build();
	}

	@Bean
	PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

	@Bean
	CorsConfigurationSource corsConfigurationSource(
			@Value("${FRONTEND_ORIGIN:http://localhost:5173}") String frontendOrigin) {
		var cors = new CorsConfiguration();
		cors.setAllowedOrigins(List.of(frontendOrigin));
		cors.setAllowedMethods(List.of("GET", "POST", "PUT"));
		cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key"));
		var source = new UrlBasedCorsConfigurationSource();
		source.registerCorsConfiguration("/**", cors);
		return source;
	}
}
