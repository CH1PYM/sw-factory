package cz.example.network

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

/**
 * @property rejectPercent kolik procent aktivací síť odmítne
 * @property usagePerSecond kolik záznamů o spotřebě vznikne za sekundu
 * @property syntheticSubscriptions počet vymyšlených služeb pro zátěžový test
 */
@ConfigurationProperties("simulator")
data class SimulatorProperties(val rejectPercent: Int, val usagePerSecond: Int, val syntheticSubscriptions: Int)

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
class NetworkSimulatorApplication

fun main(args: Array<String>) {
	runApplication<NetworkSimulatorApplication>(*args)
}
