package cz.example.usage

import org.springframework.jdbc.core.ConnectionCallback
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

data class UsageRecorded(val recordId: UUID, val subscriptionId: UUID, val usedKb: Long, val occurredAt: Instant)

data class MonthlyUsage(val subscriptionId: UUID, val usedKb: Long, val limitMb: Int)

@Repository
class UsageStore(private val jdbcTemplate: JdbcTemplate, private val jdbc: JdbcClient) {

	/**
	 * Celá dávka jedním příkazem. Do součtu jdou jen záznamy, které se opravdu vložily,
	 * takže opakovaně doručená dávka součet nezmění. Řazení brání vzájemnému zablokování.
	 */
	fun add(records: List<UsageRecorded>) {
		if (records.isEmpty()) return
		jdbcTemplate.execute(
			ConnectionCallback { connection ->
				connection.prepareStatement(ADD_SQL).use { statement ->
					statement.setArray(1, connection.createArrayOf("uuid", records.map { it.recordId }.toTypedArray()))
					statement.setArray(2, connection.createArrayOf("uuid", records.map { it.subscriptionId }.toTypedArray()))
					statement.setArray(3, connection.createArrayOf("bigint", records.map { it.usedKb }.toTypedArray()))
					statement.setArray(4, connection.createArrayOf("timestamptz", records.map { it.occurredAt.toString() }.toTypedArray()))
					statement.executeUpdate()
				}
			},
		)
	}

	fun currentMonth(subscriptionIds: Collection<UUID>, ownerUserId: String): List<MonthlyUsage> =
		jdbc.sql(
			"""
			select s.subscription_id, s.data_limit_mb as limit_mb, coalesce(u.used_kb, 0) as used_kb
			from known_subscription s
			left join usage_monthly u on u.subscription_id = s.subscription_id
			    and u.month = date_trunc('month', now() at time zone 'Europe/Prague')::date
			where s.subscription_id in (:ids) and s.owner_user_id = :owner
			""",
		).param("ids", subscriptionIds).param("owner", ownerUserId)
			.query { rs, _ -> MonthlyUsage(rs.getObject("subscription_id", UUID::class.java), rs.getLong("used_kb"), rs.getInt("limit_mb")) }
			.list()

	private companion object {
		const val ADD_SQL = """
			with inserted as (
			    insert into usage_record (record_id, subscription_id, used_kb, occurred_at)
			    select * from unnest(?::uuid[], ?::uuid[], ?::bigint[], ?::timestamptz[])
			    on conflict do nothing
			    returning subscription_id, used_kb, occurred_at
			)
			insert into usage_monthly (subscription_id, month, used_kb)
			select subscription_id, date_trunc('month', occurred_at at time zone 'Europe/Prague')::date, sum(used_kb)
			from inserted
			group by 1, 2
			order by 1, 2
			on conflict (subscription_id, month) do update set used_kb = usage_monthly.used_kb + excluded.used_kb
		"""
	}
}
