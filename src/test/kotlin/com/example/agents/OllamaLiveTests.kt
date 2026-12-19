package com.example.agents

import com.example.agents.assistant.Agents
import com.example.agents.model.TriageRoute
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIf
import org.springframework.ai.agent.graph.ModelGraphAgent
import org.springframework.ai.agent.tools.ToolEvent
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Live tests of the [assistant][Agents.assistant] on the real Ollama server of the demo,
 * skipped when `OLLAMA_BASE_URL` is unset or that server is not reachable. They verify
 * the integration end to end: triage by the model, routing to a specialist, tool calls,
 * and streaming.
 */
@SpringBootTest
@EnabledIf("ollamaReachable")
class OllamaLiveTests {

	@Autowired
	lateinit var assistant: ModelGraphAgent<String, String>

	@Test
	@Timeout(value = 5, unit = TimeUnit.MINUTES)
	@DisplayName("🎉 Streams a weather answer")
	fun streamsAWeatherAnswer() {
		val events = AgentEventSupport.drain(assistant.run("What is the weather in Paris?"))

		assertThat(AgentEventSupport.triageOf(events).route).isEqualTo(TriageRoute.WEATHER)
		assertThat(events.filterIsInstance<ToolEvent.ToolCallStartedEvent>().map { it.name })
			.contains("currentWeather")
		assertThat(AgentEventSupport.streamedText(events, Agents.WEATHER_AGENT)).isNotBlank()
		// the guide specialist suggested points of interest suited to the weather
		assertThat(events.filterIsInstance<ToolEvent.ToolCallStartedEvent>().map { it.name })
			.contains("pointsOfInterest")
		assertThat(AgentEventSupport.streamedText(events, Agents.GUIDE_AGENT)).isNotBlank()
		assertThat(AgentEventSupport.completedOutput(events)).isNotBlank()
	}

	@Test
	@Timeout(value = 5, unit = TimeUnit.MINUTES)
	@DisplayName("🎉 Suggests points of interest for a question")
	fun suggestsPointsOfInterestForAQuestion() {
		val events = AgentEventSupport.drain(assistant.run("What can I do in Paris today?"))

		assertThat(AgentEventSupport.triageOf(events).route).isEqualTo(TriageRoute.GUIDE)
		assertThat(events.filterIsInstance<ToolEvent.ToolCallStartedEvent>().map { it.name })
			.contains("pointsOfInterest")
		assertThat(AgentEventSupport.streamedText(events, Agents.GUIDE_AGENT)).isNotBlank()
		assertThat(AgentEventSupport.completedOutput(events)).isNotBlank()
	}

	companion object {

		/**
		 * Whether the Ollama server pointed to by `OLLAMA_BASE_URL` is reachable, so that
		 * the live tests are skipped when the variable is unset or the server is down.
		 */
		@JvmStatic
		fun ollamaReachable(): Boolean {
			val baseUrl = System.getenv("OLLAMA_BASE_URL") ?: return false
			return try {
				val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
				val request = HttpRequest.newBuilder(URI.create("$baseUrl/api/tags"))
					.timeout(Duration.ofSeconds(3))
					.GET()
					.build()
				client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200
			}
			catch (ex: Exception) {
				false
			}
		}

	}

}