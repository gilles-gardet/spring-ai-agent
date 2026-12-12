package com.example.agents

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.Test
import org.springframework.ai.agent.AgentEvent
import org.springframework.ai.agent.RunEvent
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.model.ModelEvent
import org.springframework.ai.agent.test.ScriptedChatModel
import org.springframework.ai.agent.tools.ToolEvent
import org.springframework.ai.chat.model.frame.ChatModelFrame

/**
 * Offline tests of the [assistant][Agents.assistant] graph, with a scripted model per
 * agent so that routing, tool calls, streaming and failures are deterministic.
 */
class AssistantGraphTests {

	@Test
	fun `routes a weather question to the weather specialist and streams its answer`() {
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "weather", "question": "What is the weather in Paris?"}""")
		val weather = ScriptedChatModel()
			.replyWithToolCall("currentWeather", """{"city": "Paris"}""")
			.reply("It is sunny in Paris, 22°C.")
		val research = ScriptedChatModel()
		val polish = ScriptedChatModel()
			.reply("Il fait beau et ensoleillé à Paris, 22°C.")

		val events = AgentEventSupport
			.drain(Agents.assistant(orchestrator, weather, research, polish).run("What is the weather in Paris?"))

		// the triage node chose the weather route and rewrote the question
		val triage = AgentEventSupport.triageOf(events)
		assertThat(triage.route).isEqualTo("weather")
		assertThat(triage.question).isEqualTo("What is the weather in Paris?")

		// the weather specialist called the weather tool and answered from its data
		assertThat(events.filterIsInstance<ToolEvent.ToolCallStartedEvent>().single().name)
			.isEqualTo("currentWeather")
		assertThat(events.filterIsInstance<ToolEvent.ToolCallCompletedEvent>().single().result)
			.contains("Current weather in Paris")

		// the answer streamed from the weather specialist, then was rewritten by polish
		assertThat(AgentEventSupport.streamedText(events, Agents.WEATHER_AGENT))
			.isEqualTo("It is sunny in Paris, 22°C.")
		assertThat(AgentEventSupport.streamedText(events, Agents.POLISH_AGENT))
			.isEqualTo("Il fait beau et ensoleillé à Paris, 22°C.")

		// the run completed with the rewritten answer of the polish specialist
		assertThat(AgentEventSupport.completedOutput(events))
			.isEqualTo("Il fait beau et ensoleillé à Paris, 22°C.")

		// the research specialist was not involved
		assertThat(research.prompts).isEmpty()
	}

	@Test
	fun `routes a research question to the research specialist`() {
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "research", "question": "Explain the water cycle"}""")
		val weather = ScriptedChatModel()
		val research = ScriptedChatModel()
			.reply("The water cycle evaporates, condenses, and precipitates.")
		val polish = ScriptedChatModel()
			.reply("Le cycle de l'eau évapore, condense et precipite.")

		val events = AgentEventSupport
			.drain(Agents.assistant(orchestrator, weather, research, polish).run("Explain the water cycle"))

		assertThat(AgentEventSupport.triageOf(events).route).isEqualTo("research")
		assertThat(events.filterIsInstance<ToolEvent.ToolCallStartedEvent>()).isEmpty()
		assertThat(AgentEventSupport.streamedText(events, Agents.RESEARCH_AGENT))
			.isEqualTo("The water cycle evaporates, condenses, and precipitates.")
		assertThat(AgentEventSupport.streamedText(events, Agents.POLISH_AGENT))
			.isEqualTo("Le cycle de l'eau évapore, condense et precipite.")
		assertThat(AgentEventSupport.completedOutput(events))
			.isEqualTo("Le cycle de l'eau évapore, condense et precipite.")
		assertThat(weather.prompts).isEmpty()
	}

	@Test
	fun `streams the specialist answer as multiple text deltas before the run completes`() {
		val answer = "Sunny and warm in Paris today"
		val rewritten = "Il fait beau et chaud à Paris aujourd'hui"
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "weather", "question": "What is the weather in Paris?"}""")
		val weather = ScriptedChatModel()
			.replyWithToolCall("currentWeather", """{"city": "Paris"}""")
			.reply(answer)
		val polish = ScriptedChatModel()
			.reply(rewritten)

		val events = AgentEventSupport
			.drain(Agents.assistant(orchestrator, weather, ScriptedChatModel(), polish)
				.run("What is the weather in Paris?"))

		// the answers arrived as several text deltas, not as single frames
		val weatherDeltas = AgentEventSupport.streamedDeltas(events, Agents.WEATHER_AGENT)
		assertThat(weatherDeltas).hasSizeGreaterThan(1)
		assertThat(weatherDeltas.joinToString("")).isEqualTo(answer)
		val polishDeltas = AgentEventSupport.streamedDeltas(events, Agents.POLISH_AGENT)
		assertThat(polishDeltas).hasSizeGreaterThan(1)
		assertThat(polishDeltas.joinToString("")).isEqualTo(rewritten)

		// the weather deltas were published before the polish deltas, which came before
		// the run completed
		val lastWeatherDelta = events.indexOfLast { it is ModelEvent.ModelFrameEvent && it.path == "${Agents.WEATHER_AGENT}/" }
		val firstPolishDelta = events.indexOfFirst { it is ModelEvent.ModelFrameEvent && it.path == "${Agents.POLISH_AGENT}/" }
		val lastDelta = events.indexOfLast { it is ModelEvent.ModelFrameEvent && it.path == "${Agents.POLISH_AGENT}/" }
		val completed = events.indexOfFirst { it is RunEvent.RunCompletedEvent }
		assertThat(lastWeatherDelta).isLessThan(firstPolishDelta)
		assertThat(lastDelta).isLessThan(completed)
	}

	@Test
	fun `keeps the orchestrator instructions away from the specialists`() {
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "weather", "question": "What is the weather in Paris?"}""")
		val weather = ScriptedChatModel()
			.replyWithToolCall("currentWeather", """{"city": "Paris"}""")
			.reply("Sunny in Paris.")
		val polish = ScriptedChatModel()
			.reply("Il fait beau à Paris.")

		AgentEventSupport
			.drain(Agents.assistant(orchestrator, weather, ScriptedChatModel(), polish)
				.run("What is the weather in Paris?"))

		// the weather model was instructed as a weather specialist...
		val weatherPrompt = weather.lastPrompt().contents
		assertThat(weatherPrompt).contains("You are a weather specialist")
		// ...and never saw the triage instructions of the orchestrator
		assertThat(weatherPrompt).doesNotContain("You are the triage step of a personal assistant")
	}

	@Test
	fun `isolates the polish specialist from the conversation of the orchestrator`() {
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "weather", "question": "What is the weather in Paris?"}""")
		val weather = ScriptedChatModel()
			.replyWithToolCall("currentWeather", """{"city": "Paris"}""")
			.reply("Sunny in Paris.")
		val polish = ScriptedChatModel()
			.reply("Il fait beau à Paris.")

		AgentEventSupport
			.drain(Agents.assistant(orchestrator, weather, ScriptedChatModel(), polish)
				.run("What is the weather in Paris?"))

		// the polish model was instructed to rewrite the answer...
		val polishPrompt = polish.lastPrompt().contents
		assertThat(polishPrompt).contains("You receive the answer of a specialist agent")
		// ...with the answer of the weather specialist as its input...
		assertThat(polishPrompt).contains("Sunny in Paris.")
		// ...and ISOLATED, it never saw the question nor the instructions of the
		// orchestrator
		assertThat(polishPrompt).doesNotContain("What is the weather in Paris?")
		assertThat(polishPrompt).doesNotContain("You are the triage step of a personal assistant")
	}

	@Test
	fun `propagates a specialist model failure as a run failure`() {
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "weather", "question": "What is the weather in Paris?"}""")
		val weather = ScriptedChatModel().failure("model down")

		val run = Agents.assistant(orchestrator, weather, ScriptedChatModel(), ScriptedChatModel())
			.run("What is the weather in Paris?")
		val events = mutableListOf<AgentEvent>()
		val thrown = catchThrowableOfType(RunException::class.java) {
			val source = run.events()
			try {
				while (source.receiveNext()) {
					events.add(source.next())
				}
			}
			finally {
				source.close()
				run.close()
			}
		}

		assertThat(thrown).isNotNull()
		assertThat(thrown).hasRootCauseMessage("model down")
		// the run failed event was published, carrying the same exception
		val failed = events.last() as RunEvent.RunFailedEvent
		assertThat(failed.error).isSameAs(thrown)
	}

}