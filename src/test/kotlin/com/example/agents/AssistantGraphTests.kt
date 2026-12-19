package com.example.agents

import com.example.agents.assistant.Agents
import com.example.agents.model.TriageRoute
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.ai.agent.AgentEvent
import org.springframework.ai.agent.RunEvent
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.model.ModelEvent
import org.springframework.ai.agent.test.ScriptedChatModel
import org.springframework.ai.agent.tools.ToolEvent

/**
 * Offline tests of the [assistant][Agents.assistant] graph, with a scripted model per
 * agent so that routing, tool calls, streaming and failures are deterministic.
 */
class AssistantGraphTests {

	@Test
	@DisplayName("🎉 Routes a weather question to the weather specialist and suggests points of interest")
	fun routesWeatherQuestionToWeatherSpecialist() {
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "WEATHER", "question": "What is the weather in Paris?"}""")
		val weather = ScriptedChatModel()
			.replyWithToolCall("currentWeather", """{"city": "Paris"}""")
			.reply("It is sunny in Paris, 22°C.")
		val guide = ScriptedChatModel()
			.replyWithToolCall("pointsOfInterest", """{"city": "Paris", "condition": "sunny"}""")
			.reply("Sunny in Paris: a park picnic, an open-air market, a riverside terrace.")
		val polish = ScriptedChatModel()
			.reply("Il fait beau à Paris : un pique-nique au parc, un marché en plein air, une terrasse au bord de l'eau.")

		val events = AgentEventSupport
			.drain(Agents.assistant(orchestrator, weather, guide, polish).run("What is the weather in Paris?"))

		// the triage node chose the weather route and rewrote the question
		val triage = AgentEventSupport.triageOf(events)
		assertThat(triage.route).isEqualTo(TriageRoute.WEATHER)
		assertThat(triage.question).isEqualTo("What is the weather in Paris?")

		// the weather specialist called the weather tool, then the guide specialist
		// called the points of interest tool with the place and condition it extracted
		assertThat(events.filterIsInstance<ToolEvent.ToolCallStartedEvent>().map { it.name })
			.containsExactly("currentWeather", "pointsOfInterest")
		assertThat(events.filterIsInstance<ToolEvent.ToolCallCompletedEvent>()
			.filter { it.name == "currentWeather" }.single().result)
			.contains("Current weather in Paris")
		assertThat(events.filterIsInstance<ToolEvent.ToolCallCompletedEvent>()
			.filter { it.name == "pointsOfInterest" }.single().result)
			.contains("Points of interest in Paris")

		// the answers streamed from the weather and guide specialists
		assertThat(AgentEventSupport.streamedText(events, Agents.WEATHER_AGENT))
			.isEqualTo("It is sunny in Paris, 22°C.")
		assertThat(AgentEventSupport.streamedText(events, Agents.GUIDE_AGENT))
			.isEqualTo("Sunny in Paris: a park picnic, an open-air market, a riverside terrace.")

		// the run completed with the rewritten answer of the polish specialist
		assertThat(AgentEventSupport.completedOutput(events))
			.isEqualTo("Il fait beau à Paris : un pique-nique au parc, un marché en plein air, une terrasse au bord de l'eau.")
	}

	@Test
	@DisplayName("🎉 Routes a general question to the guide specialist without tools")
	fun routesGeneralQuestionToGuideWithoutTools() {
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "GUIDE", "question": "Explain the water cycle"}""")
		val weather = ScriptedChatModel()
		val guide = ScriptedChatModel()
			.reply("The water cycle evaporates, condenses, and precipitates.")
		val polish = ScriptedChatModel()
			.reply("Le cycle de l'eau evaporite, condense et precipite.")

		val events = AgentEventSupport
			.drain(Agents.assistant(orchestrator, weather, guide, polish).run("Explain the water cycle"))

		assertThat(AgentEventSupport.triageOf(events).route).isEqualTo(TriageRoute.GUIDE)
		// a general question needs no tool: the guide specialist answered from its knowledge
		assertThat(events.filterIsInstance<ToolEvent.ToolCallStartedEvent>()).isEmpty()
		assertThat(AgentEventSupport.streamedText(events, Agents.GUIDE_AGENT))
			.isEqualTo("The water cycle evaporates, condenses, and precipitates.")
		assertThat(AgentEventSupport.completedOutput(events))
			.isEqualTo("Le cycle de l'eau evaporite, condense et precipite.")
		assertThat(weather.prompts).isEmpty()
	}

	@Test
	@DisplayName("🎉 Streams the specialist answers as multiple text deltas before the run completes")
	fun streamsSpecialistAnswersAsTextDeltas() {
		val answer = "Sunny and warm in Paris today"
		val suggestions = "Sunny in Paris: a park picnic, an open-air market, a riverside terrace"
		val rewritten = "Il fait beau et chaud à Paris aujourd'hui"
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "WEATHER", "question": "What is the weather in Paris?"}""")
		val weather = ScriptedChatModel()
			.replyWithToolCall("currentWeather", """{"city": "Paris"}""")
			.reply(answer)
		val guide = ScriptedChatModel()
			.replyWithToolCall("pointsOfInterest", """{"city": "Paris", "condition": "sunny"}""")
			.reply(suggestions)
		val polish = ScriptedChatModel()
			.reply(rewritten)

		val events = AgentEventSupport
			.drain(Agents.assistant(orchestrator, weather, guide, polish)
				.run("What is the weather in Paris?"))

		// the answers arrived as several text deltas, not as single frames
		val weatherDeltas = AgentEventSupport.streamedDeltas(events, Agents.WEATHER_AGENT)
		assertThat(weatherDeltas).hasSizeGreaterThan(1)
		assertThat(weatherDeltas.joinToString("")).isEqualTo(answer)
		val guideDeltas = AgentEventSupport.streamedDeltas(events, Agents.GUIDE_AGENT)
		assertThat(guideDeltas).hasSizeGreaterThan(1)
		assertThat(guideDeltas.joinToString("")).isEqualTo(suggestions)
		val polishDeltas = AgentEventSupport.streamedDeltas(events, Agents.POLISH_AGENT)
		assertThat(polishDeltas).hasSizeGreaterThan(1)
		assertThat(polishDeltas.joinToString("")).isEqualTo(rewritten)

		// the weather deltas were published before the guide deltas, the guide deltas
		// before the polish deltas, which came before the run completed
		val lastWeatherDelta = events.indexOfLast { it is ModelEvent.ModelFrameEvent && it.path == "${Agents.WEATHER_AGENT}/" }
		val firstGuideDelta = events.indexOfFirst { it is ModelEvent.ModelFrameEvent && it.path == "${Agents.GUIDE_AGENT}/" }
		val lastGuideDelta = events.indexOfLast { it is ModelEvent.ModelFrameEvent && it.path == "${Agents.GUIDE_AGENT}/" }
		val firstPolishDelta = events.indexOfFirst { it is ModelEvent.ModelFrameEvent && it.path == "${Agents.POLISH_AGENT}/" }
		val lastDelta = events.indexOfLast { it is ModelEvent.ModelFrameEvent && it.path == "${Agents.POLISH_AGENT}/" }
		val completed = events.indexOfFirst { it is RunEvent.RunCompletedEvent }
		assertThat(lastWeatherDelta).isLessThan(firstGuideDelta)
		assertThat(lastGuideDelta).isLessThan(firstPolishDelta)
		assertThat(lastDelta).isLessThan(completed)
	}

	@Test
	@DisplayName("🎉 Keeps the orchestrator instructions away from the specialists")
	fun keepsOrchestratorInstructionsAwayFromSpecialists() {
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "WEATHER", "question": "What is the weather in Paris?"}""")
		val weather = ScriptedChatModel()
			.replyWithToolCall("currentWeather", """{"city": "Paris"}""")
			.reply("Sunny in Paris.")
		val guide = ScriptedChatModel()
			.reply("Sunny in Paris: a park picnic.")
		val polish = ScriptedChatModel()
			.reply("Il fait beau à Paris.")

		AgentEventSupport
			.drain(Agents.assistant(orchestrator, weather, guide, polish)
				.run("What is the weather in Paris?"))

		// the weather model was instructed as a weather specialist...
		val weatherPrompt = weather.lastPrompt().contents
		assertThat(weatherPrompt).contains("You are a weather specialist")
		// ...and never saw the triage instructions of the orchestrator
		assertThat(weatherPrompt).doesNotContain("You are the triage step of a personal assistant")
	}

	@Test
	@DisplayName("🎉 Isolates the guide and polish specialists from the conversation of the orchestrator")
	fun isolatesGuideAndPolishFromOrchestratorConversation() {
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "WEATHER", "question": "What is the weather in Paris?"}""")
		val weather = ScriptedChatModel()
			.replyWithToolCall("currentWeather", """{"city": "Paris"}""")
			.reply("Sunny in Paris.")
		val guide = ScriptedChatModel()
			.replyWithToolCall("pointsOfInterest", """{"city": "Paris", "condition": "sunny"}""")
			.reply("Sunny in Paris: a park picnic.")
		val polish = ScriptedChatModel()
			.reply("Il fait beau à Paris : un pique-nique au parc.")

		AgentEventSupport
			.drain(Agents.assistant(orchestrator, weather, guide, polish)
				.run("What is the weather in Paris?"))

		// the guide model was instructed as a local guide...
		val guidePrompt = guide.lastPrompt().contents
		assertThat(guidePrompt).contains("You are a local guide")
		// ...with the answer of the weather specialist as its input...
		assertThat(guidePrompt).contains("Sunny in Paris.")
		// ...and ISOLATED, it never saw the question nor the instructions of the
		// orchestrator
		assertThat(guidePrompt).doesNotContain("What is the weather in Paris?")
		assertThat(guidePrompt).doesNotContain("You are the triage step of a personal assistant")

		// the polish model was instructed to rewrite the answer of the guide specialist...
		val polishPrompt = polish.lastPrompt().contents
		assertThat(polishPrompt).contains("You receive the answer of a specialist agent")
		// ...with the suggestions of the guide specialist as its input...
		assertThat(polishPrompt).contains("Sunny in Paris: a park picnic.")
		// ...and ISOLATED, it never saw the question nor the instructions of the
		// orchestrator
		assertThat(polishPrompt).doesNotContain("What is the weather in Paris?")
		assertThat(polishPrompt).doesNotContain("You are the triage step of a personal assistant")
	}

	@Test
	@DisplayName("💩 Propagates a specialist model failure as a run failure")
	fun propagatesSpecialistFailureAsRunFailure() {
		val orchestrator = ScriptedChatModel()
			.reply("""{"route": "WEATHER", "question": "What is the weather in Paris?"}""")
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