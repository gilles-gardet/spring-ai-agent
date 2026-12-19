package com.example.agents

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

/**
 * The entry point of the demo, scanning the packages that hold the agents and the web layer.
 */
@SpringBootApplication
class AgentDemoApplication

/**
 * Boot the demo with the given [args].
 */
fun main(args: Array<String>) {
	runApplication<AgentDemoApplication>(*args)
}