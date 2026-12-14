package com.example.agents

import com.example.agents.assistant.Agents
import com.example.agents.assistant.Triage
import org.assertj.core.api.Assertions.assertThat
import org.springframework.ai.agent.AgentEvent
import org.springframework.ai.agent.AgentRun
import org.springframework.ai.agent.RunEvent
import org.springframework.ai.agent.graph.NodeEvent
import org.springframework.ai.agent.model.ModelEvent
import org.springframework.ai.agent.model.StructuredResponse
import org.springframework.ai.chat.model.frame.ChatModelFrame

/**
 * Helpers to consume the events of an [AgentRun] and inspect them in tests.
 */
object AgentEventSupport {

	/**
	 * Drain the events of the run, closing both the event source and the run, and return
	 * them in publication order.
	 */
	fun drain(run: AgentRun<String>): List<AgentEvent> {
		val events = mutableListOf<AgentEvent>()
		try {
			val source = run.events()
			try {
				while (source.receiveNext()) {
					events.add(source.next())
				}
			}
			finally {
				source.close()
			}
		}
		finally {
			run.close()
		}
		return events
	}

	/**
	 * The text streamed by the model calls of the subagent with the given [agent] name,
	 * in order, as a single string.
	 */
	fun streamedText(events: List<AgentEvent>, agent: String): String =
		events.filterIsInstance<ModelEvent.ModelFrameEvent>()
			.filter { it.path == "$agent/" && it.frame is ChatModelFrame.TextDelta }
			.joinToString("") { (it.frame as ChatModelFrame.TextDelta).text }

	/**
	 * The text deltas streamed by the subagent with the given [agent] name, one per
	 * frame, in order.
	 */
	fun streamedDeltas(events: List<AgentEvent>, agent: String): List<String> =
		events.filterIsInstance<ModelEvent.ModelFrameEvent>()
			.filter { it.path == "$agent/" && it.frame is ChatModelFrame.TextDelta }
			.map { (it.frame as ChatModelFrame.TextDelta).text }

	/**
	 * The output of the run, from its [RunEvent.RunCompletedEvent].
	 */
	fun completedOutput(events: List<AgentEvent>): String =
		events.filterIsInstance<RunEvent.RunCompletedEvent>().single().output() as String

	/**
	 * The [Triage] produced by the triage node of the assistant, from its completion
	 * event.
	 */
	fun triageOf(events: List<AgentEvent>): Triage {
		val completed = events.filterIsInstance<NodeEvent.NodeCompletedEvent>()
			.single { it.node == Agents.TRIAGE_NODE }
		val response = completed.output as StructuredResponse<*>
		assertThat(response.hasToolCalls()).isFalse()
		return response.value() as Triage
	}

}