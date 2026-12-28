package cz.example.customer_service

import org.springframework.boot.fromApplication
import org.springframework.boot.with


fun main(args: Array<String>) {
	fromApplication<CustomerServiceApplication>().with(TestcontainersConfiguration::class, TestJwtConfiguration::class).run(*args)
}
