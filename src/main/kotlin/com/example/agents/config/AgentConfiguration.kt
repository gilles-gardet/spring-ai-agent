package com.example.agents.config

import com.example.agents.assistant.Agents
import org.springframework.ai.agent.graph.ModelGraphAgent
import org.springframework.ai.chat.model.ChatModel
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Wires the [assistant][Agents.assistant] on the auto-configured [ChatModel], the Ollama
 * chat model of the remote Mac mini.
 */
@Configuration(proxyBeanMethods = false)
class AgentConfiguration {

	@Bean
	fun assistant(chatModel: ChatModel): ModelGraphAgent<String, String> = Agents.assistant(chatModel)

}