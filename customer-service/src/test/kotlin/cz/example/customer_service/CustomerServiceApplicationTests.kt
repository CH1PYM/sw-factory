package cz.example.customer_service

import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

@Import(TestcontainersConfiguration::class, TestJwtConfiguration::class)
@SpringBootTest
class CustomerServiceApplicationTests {

	@Test
	fun contextLoads() {
	}

}
