package cz.example.customer_service

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.web.SecurityFilterChain

/** Identita uživatele z Keycloaku (claim `sub`). */
val Jwt.userId: String
	get() = checkNotNull(subject) { "Token nemá claim sub" }

/** Pro metody s `@EntityMapping`, které `@AuthenticationPrincipal` nepodporují. */
fun currentUserId(): String = (SecurityContextHolder.getContext().authentication?.principal as Jwt).userId

@Configuration
class SecurityConfig {

	@Bean
	fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
		http {
			authorizeHttpRequests {
				authorize("/actuator/health/**", permitAll)
				authorize(anyRequest, authenticated)
			}
			oauth2ResourceServer { jwt { } }
			csrf { disable() }
			sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
		}
		return http.build()
	}
}
