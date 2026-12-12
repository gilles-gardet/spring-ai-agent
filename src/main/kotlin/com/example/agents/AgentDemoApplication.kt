package com.example.agents

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class AgentDemoApplication

fun main(args: Array<String>) {
	runApplication<AgentDemoApplication>(*args)
}