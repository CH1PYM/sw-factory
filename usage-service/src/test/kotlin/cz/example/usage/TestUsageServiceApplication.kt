package cz.example.usage

import org.springframework.boot.fromApplication
import org.springframework.boot.with


fun main(args: Array<String>) {
	fromApplication<UsageServiceApplication>().with(TestcontainersConfiguration::class, TestJwtConfiguration::class).run(*args)
}
