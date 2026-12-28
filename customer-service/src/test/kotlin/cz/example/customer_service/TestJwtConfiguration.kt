package cz.example.customer_service

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder

/** V testech je tokenem přímo jméno uživatele: `Authorization: Bearer jana`. */
@TestConfiguration(proxyBeanMethods = false)
class TestJwtConfiguration {

	@Bean
	fun jwtDecoder() = JwtDecoder { token -> Jwt.withTokenValue(token).header("alg", "none").subject(token).build() }
}
