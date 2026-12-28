package cz.example.order.messaging

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Component
class ProcessedEvents(private val jdbc: JdbcClient) {

	/** Vrátí false, když už událost byla zpracovaná. Záznam vzniká ve stejné transakci jako její účinek. */
	@Transactional(propagation = Propagation.MANDATORY)
	fun markProcessed(eventId: UUID): Boolean =
		jdbc.sql("insert into processed_event (event_id) values (:id) on conflict do nothing").param("id", eventId).update() == 1

	/** Musí přežít déle, než jak dlouho Kafka drží zprávy (výchozí retence je 7 dní). */
	@Scheduled(cron = "0 0 3 * * *")
	fun deleteOld() {
		jdbc.sql("delete from processed_event where processed_at < now() - interval '30 days'").update()
	}
}
