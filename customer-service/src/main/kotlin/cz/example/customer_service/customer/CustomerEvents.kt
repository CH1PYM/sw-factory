package cz.example.customer_service.customer

import org.apache.kafka.clients.admin.NewTopic
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.kafka.config.TopicBuilder
import java.util.UUID

const val CUSTOMER_EVENTS_TOPIC = "customer.events.v1"

/** Bez jména a e-mailu: z Kafky se osobní údaje těžko mažou. */
data class CustomerRegistered(val customerId: UUID, val userId: String, val status: CustomerStatus)

@Configuration
class CustomerEventsConfig {

	@Bean
	fun customerEventsTopic(@Value("\${kafka.topic-replicas}") replicas: Int): NewTopic =
		TopicBuilder.name(CUSTOMER_EVENTS_TOPIC).partitions(6).replicas(replicas).build()
}
