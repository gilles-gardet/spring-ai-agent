package com.example.agents.web

import com.example.agents.Agents
import com.example.agents.Triage
import org.springframework.ai.agent.AgentLifecycleEvent
import org.springframework.ai.agent.RunEvent
import org.springframework.ai.agent.graph.ModelGraphAgent
import org.springframework.ai.agent.graph.NodeEvent
import org.springframework.ai.agent.model.ModelEvent
import org.springframework.ai.agent.model.StructuredResponse
import org.springframework.ai.agent.tools.ToolEvent
import org.springframework.ai.chat.model.frame.ChatModelFrame
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import tools.jackson.databind.json.JsonMapper

/**
 * The question of an [ask][AssistantController.ask] request.
 */
data class AskRequest(val question: String)

/**
 * Streams the answer of the [assistant][Agents.assistant] as Server-Sent Events.
 *
 *
 * The run is consumed on a virtual thread: model frames become `token` events while the
 * specialist answers, the structured triage becomes a `route` event, tool calls become
 * `tool` and `tool-result` events, subagent lifecycles become `agent` events, and the run
 * terminal events become `status`, `done` or `error` events.
 */
@RestController
class AssistantController(private val assistant: ModelGraphAgent<String, String>) {

	private val json = JsonMapper.builder().build()

	@PostMapping("/api/ask", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
	fun ask(@RequestBody request: AskRequest): SseEmitter {
		val emitter = SseEmitter(TIMEOUT_MILLIS)
		Thread.ofVirtual().start { stream(request.question, emitter) }
		return emitter
	}

	private fun stream(question: String, emitter: SseEmitter) {
		var errorSent = false

		fun sendError(message: String) {
			if (!errorSent) {
				errorSent = true
				send(emitter, "error", mapOf("message" to message))
			}
		}

		try {
			assistant.run(question).use { run ->
				val events = run.events()
				while (events.receiveNext()) {
					when (val event = events.next()) {
						is ModelEvent.ModelFrameEvent -> {
							val frame = event.frame
							if (frame is ChatModelFrame.TextDelta && event.path.isNotEmpty() && frame.text.isNotEmpty()) {
								send(emitter, "token", mapOf("text" to frame.text))
							}
						}
						is NodeEvent.NodeCompletedEvent -> {
							if (event.node == Agents.TRIAGE_NODE) {
								sendTriage(event.output, emitter)
							}
						}
						is ToolEvent.ToolCallStartedEvent -> send(emitter, "tool",
							mapOf("name" to event.name, "arguments" to event.arguments))
						is ToolEvent.ToolCallCompletedEvent -> send(emitter, "tool-result",
							mapOf("name" to event.name, "result" to event.result))
						is ToolEvent.ToolCallFailedEvent -> sendError("Tool '${event.name}' failed: ${event.error.message}")
						is AgentLifecycleEvent.AgentStartedEvent -> send(emitter, "agent",
							mapOf("phase" to "started", "path" to event.path))
						is AgentLifecycleEvent.AgentCompletedEvent -> send(emitter, "agent",
							mapOf("phase" to "completed", "path" to event.path))
						is RunEvent.RunStartedEvent -> send(emitter, "status", mapOf("phase" to "started"))
						is RunEvent.RunCompletedEvent -> send(emitter, "done", mapOf("answer" to event.output()))
						is RunEvent.RunFailedEvent -> sendError(rootMessage(event.error))
						else -> {}
					}
				}
			}
		}
		catch (ex: Exception) {
			sendError(rootMessage(ex))
		}
		finally {
			emitter.complete()
		}
	}

	private fun sendTriage(output: Any?, emitter: SseEmitter) {
		if (output is StructuredResponse<*> && !output.hasToolCalls()) {
			val triage = output.value() as? Triage
			if (triage != null) {
				send(emitter, "route", mapOf("route" to triage.route, "question" to triage.question))
			}
		}
	}

	/**
	 * Send one SSE frame, returning whether the client is still there: once it is gone,
	 * the run is left to be cancelled by the [AutoCloseable.close] of the run.
	 */
	private fun send(emitter: SseEmitter, name: String, data: Any): Boolean {
		return try {
			emitter.send(SseEmitter.event().name(name).data(json.writeValueAsString(data)))
			true
		}
		catch (ex: Exception) {
			false
		}
	}

	private fun rootMessage(error: Throwable): String {
		var root = error
		while (root.cause != null && root.cause !== root) {
			root = root.cause!!
		}
		return root.message ?: root.javaClass.simpleName
	}

	private companion object {
		private const val TIMEOUT_MILLIS = 300_000L
	}

}