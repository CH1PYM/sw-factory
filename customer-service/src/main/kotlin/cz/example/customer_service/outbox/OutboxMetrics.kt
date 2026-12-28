package cz.example.customer_service.outbox

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.binder.MeterBinder
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/** Stáří nejstarší čekající události. Roste-li, Kafka neběží nebo relay nestíhá. */
@Component
class OutboxMetrics(private val jdbc: JdbcClient) : MeterBinder {

	override fun bindTo(registry: MeterRegistry) {
		Gauge.builder("outbox.oldest.age", this) { it.oldestAgeSeconds() }.baseUnit("seconds").register(registry)
	}

	private fun oldestAgeSeconds(): Double =
		jdbc.sql("select coalesce(extract(epoch from now() - (select created_at from outbox_event order by seq limit 1)), 0)")
			.query(Double::class.java).single()
}
