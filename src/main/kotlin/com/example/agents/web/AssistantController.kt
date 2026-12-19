package com.example.agents.web

import com.example.agents.assistant.Agents
import com.example.agents.model.Triage
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import org.springframework.ai.agent.AgentEvent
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
data class AskRequest(@field:NotBlank val question: String)

/**
 * Streams the answer of the [assistant][Agents.assistant] as Server-Sent Events.
 *
 * Note: model frames become `token` events while the specialist answers, the structured
 * triage becomes a `route` event, tool calls become `tool` and `tool-result` events,
 * subagent lifecycles become `agent` events, and the run terminal events become `status`,
 * `done` or `error` events.
 */
@RestController
class AssistantController(private val assistant: ModelGraphAgent<String, String>) {

	/**
	 * Start one run of the assistant and stream its events over Server-Sent Events.
	 */
	@PostMapping("/api/ask", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
	fun ask(@Valid @RequestBody request: AskRequest): SseEmitter {
		val emitter = SseEmitter(TIMEOUT_MILLIS)
		Thread.ofVirtual().start { stream(request.question, emitter) }
		return emitter
	}

	private fun stream(question: String, emitter: SseEmitter) {
		val frames = Frames(emitter)
		try {
			assistant.run(question).use { run ->
				val events = run.events()
				// Stop as soon as a frame cannot be delivered: the client is gone or the
				// emitter has timed out, and the close of the run cancels it instead of
				// draining the events of a run that nobody listens to anymore.
				while (!frames.clientGone && events.receiveNext()) {
					dispatch(events.next(), frames)
				}
			}
		}
		catch (ex: Exception) {
			frames.sendError(rootMessage(ex))
		}
		finally {
			emitter.complete()
		}
	}

	/**
	 * Write one event of the run to its Server-Sent Events frame.
	 */
	private fun dispatch(event: AgentEvent, frames: Frames) {
		when (event) {
			is ModelEvent.ModelFrameEvent -> {
				val frame = event.frame
				if (frame is ChatModelFrame.TextDelta && event.path.isNotEmpty() && frame.text.isNotEmpty()) {
					frames.emit("token", mapOf("text" to frame.text))
				}
			}
			is NodeEvent.NodeCompletedEvent -> {
				if (Agents.TRIAGE_NODE == event.node) {
					frames.sendTriage(event.output)
				}
			}
			is ToolEvent.ToolCallStartedEvent -> frames.emit("tool",
				mapOf("name" to event.name, "arguments" to event.arguments))
			is ToolEvent.ToolCallCompletedEvent -> frames.emit("tool-result",
				mapOf("name" to event.name, "result" to event.result))
			is ToolEvent.ToolCallFailedEvent -> frames.sendError("Tool '${event.name}' failed: ${event.error.message}")
			is AgentLifecycleEvent.AgentStartedEvent -> frames.emit("agent",
				mapOf("phase" to "started", "path" to event.path))
			is AgentLifecycleEvent.AgentCompletedEvent -> frames.emit("agent",
				mapOf("phase" to "completed", "path" to event.path))
			is RunEvent.RunStartedEvent -> frames.emit("status", mapOf("phase" to "started"))
			is RunEvent.RunCompletedEvent -> frames.emit("done", mapOf("answer" to event.output()))
			is RunEvent.RunFailedEvent -> frames.sendError(rootMessage(event.error))
			else -> {}
		}
	}

	/**
	 * The message of the deepest cause of the [error], or the class name of the error when
	 * it has no message.
	 */
	private fun rootMessage(error: Throwable): String {
		val root = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.last()
		return root.message ?: root.javaClass.simpleName
	}

	/**
	 * Writes the events of one run to the emitter, stopping as soon as a frame cannot be
	 * delivered because the client is gone or the emitter has timed out.
	 */
	private class Frames(private val emitter: SseEmitter) {
		private val json = JsonMapper.builder().build()
		var clientGone = false
			private set
		private var errorSent = false

		/**
		 * Emit one frame, marking the client as gone when it cannot be delivered.
		 */
		fun emit(name: String, data: Any) {
			if (!send(name, data)) {
				clientGone = true
			}
		}

		/**
		 * Emit the error frame once, at most.
		 */
		fun sendError(message: String) {
			if (!errorSent) {
				errorSent = true
				emit("error", mapOf("message" to message))
			}
		}

		/**
		 * Emit the structured triage of the completed triage node as a route frame.
		 */
		fun sendTriage(output: Any?) {
			if (output !is StructuredResponse<*> || output.hasToolCalls()) {
				return
			}
			val triage = output.value() as? Triage ?: return
			emit("route", mapOf("route" to triage.route, "question" to triage.question))
		}

		/**
		 * Send one frame, returning whether the client is still there.
		 */
		private fun send(name: String, data: Any): Boolean {
			return try {
				emitter.send(SseEmitter.event().name(name).data(json.writeValueAsString(data)))
				true
			}
			catch (ex: Exception) {
				false
			}
		}
	}

	private companion object {
		private const val TIMEOUT_MILLIS = 300_000L
	}

}