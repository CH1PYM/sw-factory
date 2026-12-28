package cz.example.usage

import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.common.TopicPartition
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.graphql.test.tester.HttpGraphQlTester
import org.springframework.kafka.config.TopicBuilder
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.KafkaTemplate
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Import(TestcontainersConfiguration::class, TestJwtConfiguration::class, UsageFlowTests.Topics::class)
@SpringBootTest(properties = ["kafka.retry-max-elapsed=1s"])
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class UsageFlowTests(
	@Autowired private val graphQl: HttpGraphQlTester,
	@Autowired private val kafka: KafkaTemplate<String, String>,
	@Autowired private val consumers: ConsumerFactory<String, String>,
	@Autowired private val store: UsageStore,
	@Autowired private val partitions: UsagePartitions,
) {
	private val user = UUID.randomUUID().toString()
	private val subscriptionId = UUID.randomUUID()

	@Test
	fun `spotreba se secte a duplicity se nezapocitaji`() {
		activate(limitMb = 100)
		val record = usage(usedKb = 10 * 1024)
		repeat(3) { send(record) }
		send(usage(usedKb = 5 * 1024))

		awaitUsage(usedMb = 15)
		assertEquals(85, remainingMb(user))
	}

	@Test
	fun `dvakrat ulozena davka soucet nezmeni`() {
		activate(limitMb = 100)
		val record = UsageRecorded(UUID.randomUUID(), subscriptionId, 2048, Instant.now())
		store.add(listOf(record, record))
		store.add(listOf(record))

		assertEquals(2048, store.currentMonth(listOf(subscriptionId), user).single().usedKb)
	}

	@Test
	fun `vadne zaznamy jdou stranou a ostatni se zapocitaji`() {
		activate(limitMb = 100)
		val garbage = "neni JSON $subscriptionId"
		val tooOld = usage(usedKb = 1024, occurredAt = Instant.now().minus(Duration.ofDays(30)))
		listOf(usage(1024), garbage, usage(1024), tooOld, usage(1024)).forEach(::send)

		awaitUsage(usedMb = 3)
		assertEquals(setOf(garbage, tooOld), deadLetters())
	}

	@Test
	fun `cizi spotreba neni videt a zmena tarifu zmeni limit`() {
		activate(limitMb = 100)
		assertEquals(null, remainingMb("nekdo-jiny"))

		activate(limitMb = 500)
		await().atMost(TIMEOUT).until { remainingMb(user) == 500 }
	}

	@Test
	fun `oddily vznikaji dopredu a stare zmizi`() {
		val today = LocalDate.now(ZoneOffset.UTC)
		partitions.maintain(today.minusDays(200))
		val old = "usage_record_" + today.minusDays(200).toString().replace("-", "")
		assertTrue(old in partitions.existing())

		partitions.maintain(today)

		assertFalse(old in partitions.existing())
		assertTrue("usage_record_" + today.plusDays(7).toString().replace("-", "") in partitions.existing())
	}

	private fun activate(limitMb: Int) {
		val event = """{"eventId":"${UUID.randomUUID()}","type":"SubscriptionChanged","version":1,
			"data":{"subscriptionId":"$subscriptionId","ownerUserId":"$user","tariffCode":"START","dataLimitMb":$limitMb}}"""
		kafka.send("subscription.events.v1", subscriptionId.toString(), event).get()
		await().atMost(TIMEOUT).until { store.currentMonth(listOf(subscriptionId), user).any { it.limitMb == limitMb } }
	}

	private fun usage(usedKb: Long, occurredAt: Instant = Instant.now()) =
		"""{"recordId":"${UUID.randomUUID()}","subscriptionId":"$subscriptionId","usedKb":$usedKb,"occurredAt":"$occurredAt"}"""

	private fun send(message: String) {
		kafka.send("usage.recorded.v1", subscriptionId.toString(), message).get()
	}

	private fun awaitUsage(usedMb: Long) = await().atMost(TIMEOUT).untilAsserted {
		assertEquals(usedMb * 1024, store.currentMonth(listOf(subscriptionId), user).single().usedKb)
	}

	private fun remainingMb(user: String): Int? {
		val entity = graphQl.mutate().headers { it.setBearerAuth(user) }.build()
			.document("query(${'$'}r: [_Any!]!) { _entities(representations: ${'$'}r) { ... on MobileSubscription { usage { remainingMb } } } }")
			.variable("r", listOf(mapOf("__typename" to "MobileSubscription", "id" to subscriptionId.toString())))
			.execute().returnResponse().field("_entities[0]").getValue<Map<String, Map<String, Int>>>()
		return entity?.get("usage")?.get("remainingMb")
	}

	private fun deadLetters(): Set<String> = consumers.createConsumer("test-reader", "").use { consumer ->
		val partition = listOf(TopicPartition(DEAD_LETTER_TOPIC, 0))
		consumer.assign(partition)
		consumer.seekToBeginning(partition)
		val found = mutableSetOf<String>()
		val deadline = System.nanoTime() + TIMEOUT.toNanos()
		while (found.size < 2 && System.nanoTime() < deadline) {
			consumer.poll(Duration.ofMillis(200)).map { it.value() }.filterTo(found) { subscriptionId.toString() in it }
		}
		found
	}

	/** V provozu topicy zakládají jejich vlastníci, order-service a síť. */
	@TestConfiguration(proxyBeanMethods = false)
	class Topics {
		@Bean
		fun usageTopic(): NewTopic = TopicBuilder.name("usage.recorded.v1").partitions(12).build()

		@Bean
		fun subscriptionTopic(): NewTopic = TopicBuilder.name("subscription.events.v1").partitions(6).build()
	}

	private companion object {
		val TIMEOUT: Duration = Duration.ofSeconds(20)
	}
}
