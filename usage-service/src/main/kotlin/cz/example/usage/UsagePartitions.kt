package cz.example.usage

import jakarta.annotation.PostConstruct
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.time.ZoneOffset.UTC

@Configuration
@EnableScheduling
class SchedulingConfig

/** Zakládá denní oddíly dopředu a staré zahazuje celé. `drop table` je na rozdíl od `delete` okamžitý. */
@Component
class UsagePartitions(
	private val jdbc: JdbcClient,
	private val transaction: TransactionTemplate,
	@Value("\${usage.late-days}") private val lateDays: Long,
	@Value("\${usage.retention-days}") private val retentionDays: Long,
) {

	@PostConstruct
	@Scheduled(cron = "0 0 * * * *")
	fun maintain() = maintain(LocalDate.now(UTC))

	fun maintain(today: LocalDate) = transaction.executeWithoutResult {
		// Víc instancí služby se nesmí potkat při zakládání stejného oddílu.
		jdbc.sql("select pg_advisory_xact_lock(hashtext('usage_record_partitions'))").query { _, _ -> 0 }.list()
		for (offset in -lateDays..DAYS_AHEAD) {
			val day = today.plusDays(offset)
			jdbc.sql(
				"""
				create table if not exists ${partitionName(day)} partition of usage_record
				for values from ('$day 00:00+00') to ('${day.plusDays(1)} 00:00+00')
				""",
			).update()
		}
		val oldest = partitionName(today.minusDays(retentionDays))
		existing().filter { it < oldest }.forEach { jdbc.sql("drop table $it").update() }
	}

	fun existing(): List<String> =
		jdbc.sql("select inhrelid::regclass::text from pg_inherits where inhparent = 'usage_record'::regclass order by 1")
			.query { rs, _ -> rs.getString(1) }.list()

	private fun partitionName(day: LocalDate) = "usage_record_" + day.toString().replace("-", "")

	private companion object {
		const val DAYS_AHEAD = 7L
	}
}
