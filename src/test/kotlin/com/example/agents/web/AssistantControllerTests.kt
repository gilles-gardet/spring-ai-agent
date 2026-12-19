package com.example.agents.web

import com.example.agents.AgentDemoApplication
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.ai.agent.test.ScriptedChatModel
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.request
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import java.nio.charset.StandardCharsets
import java.time.Duration

/**
 * Tests of the [AssistantController], with the Ollama chat model replaced by a scripted
 * one (the Ollama chat auto-configuration is disabled with `spring.ai.model.chat`), so
 * that the Server-Sent Events of a run are deterministic.
 */
@SpringBootTest(
	classes = [AgentDemoApplication::class, AssistantControllerTests.ScriptedModelConfiguration::class],
	properties = ["spring.ai.model.chat=none"]
)
class AssistantControllerTests {

	/**
	 * The scripted model the [assistant][com.example.agents.assistant.Agents.assistant] is built
	 * on, in place of the Ollama chat model.
	 */
	@Configuration(proxyBeanMethods = false)
	class ScriptedModelConfiguration {

		@Bean
		fun scriptedChatModel(): ScriptedChatModel = ScriptedChatModel()

	}

	@Autowired
	lateinit var webApplicationContext: WebApplicationContext

	@Autowired
	lateinit var chatModel: ScriptedChatModel

	private lateinit var mockMvc: MockMvc

	@BeforeEach
	fun setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build()
	}

	@Test
	@DisplayName("🎉 Streams a weather answer as server sent events")
	fun streamsWeatherAnswerAsServerSentEvents() {
		chatModel
			.reply("""{"route": "WEATHER", "question": "What is the weather in Paris?"}""")
			.replyWithToolCall("currentWeather", """{"city": "Paris"}""")
			.reply("It is sunny in Paris.")
			.replyWithToolCall("pointsOfInterest", """{"city": "Paris", "condition": "sunny"}""")
			.reply("Sunny in Paris: a park picnic, an open-air market, a riverside terrace.")
			.reply("Il fait beau à Paris : un pique-nique au parc, un marché en plein air, une terrasse au bord de l'eau.")

		val content = ask("What is the weather in Paris?")

		// the run started and the triage routed to the weather specialist
		assertThat(content).contains("event:status\n")
		assertThat(content).contains("event:route\n")
		assertThat(content).contains("\"route\":\"WEATHER\"")

		// the weather specialist was started and called the weather tool, then the guide
		// specialist called the points of interest tool
		assertThat(content).contains("event:agent\n")
		assertThat(content).contains("\"path\":\"weather/\"")
		assertThat(content).contains("event:tool\n")
		assertThat(content).contains("\"name\":\"currentWeather\"")
		assertThat(content).contains("event:tool-result\n")
		assertThat(content).contains("Current weather in Paris")
		assertThat(content).contains("\"name\":\"pointsOfInterest\"")
		assertThat(content).contains("Points of interest in Paris")

		// the answers of the weather, guide and polish specialists streamed as several
		// token frames, then the run completed with the rewrite
		assertThat(content.lines().count { "event:token" == it }).isGreaterThan(1)
		assertThat(TOKEN_TEXT.findAll(content).map { it.groupValues[1] }.joinToString(""))
			.isEqualTo("It is sunny in Paris." +
				"Sunny in Paris: a park picnic, an open-air market, a riverside terrace." +
				"Il fait beau à Paris : un pique-nique au parc, un marché en plein air, une terrasse au bord de l'eau.")
		assertThat(content).contains("event:done\n")
		assertThat(content).contains("\"answer\":\"Il fait beau à Paris : un pique-nique au parc, un marché en plein air, une terrasse au bord de l'eau.\"")
	}

	@Test
	@DisplayName("🎉 Streams a guide answer as server sent events")
	fun streamsGuideAnswerAsServerSentEvents() {
		chatModel
			.reply("""{"route": "GUIDE", "question": "Explain the water cycle"}""")
			.reply("The water cycle evaporates, condenses, and precipitates.")
			.reply("Le cycle de l'eau evaporite, condense et precipite.")

		val content = ask("Explain the water cycle")

		assertThat(content).contains("event:route\n")
		assertThat(content).contains("\"route\":\"GUIDE\"")
		assertThat(content).doesNotContain("event:tool\n")
		assertThat(content.lines().count { "event:token" == it }).isGreaterThan(1)
		assertThat(TOKEN_TEXT.findAll(content).map { it.groupValues[1] }.joinToString(""))
			.isEqualTo("The water cycle evaporates, condenses, and precipitates.Le cycle de l'eau evaporite, condense et precipite.")
		assertThat(content).contains("event:done\n")
		assertThat(content).contains("\"answer\":\"Le cycle de l'eau evaporite, condense et precipite.\"")
	}

	@Test
	@DisplayName("💩 Reports a model failure as a single error event")
	fun reportsModelFailureAsSingleErrorEvent() {
		chatModel
			.reply("""{"route": "WEATHER", "question": "What is the weather in Paris?"}""")
			.failure("model down")

		val content = ask("What is the weather in Paris?")

		assertThat(content).contains("event:error\n")
		assertThat(content).contains("\"message\":\"model down\"")
		assertThat(content.lines().count { "event:error" == it }).isEqualTo(1)
		assertThat(content).doesNotContain("event:done\n")
	}

	@Test
	@DisplayName("💩 Rejects a blank question without calling the model")
	fun rejectsBlankQuestionWithoutCallingModel() {
		// The scripted model is shared across the tests of the class, so check that the
		// rejected request added no model call rather than that none was ever made.
		val callsBefore = chatModel.prompts.size

		val result = mockMvc.perform(post("/api/ask")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""{"question": "   "}"""))
			.andReturn()

		assertThat(result.response.status).isEqualTo(400)
		assertThat(chatModel.prompts).hasSize(callsBefore)
	}

	/**
	 * Ask the question over MockMvc and return the Server-Sent Events written to the
	 * response, waiting for the run to reach a terminal event. The run is consumed by the
	 * controller on a virtual thread, which writes the frames to the response as it goes.
	 * The response is decoded as UTF-8, the encoding of the Server-Sent Events, which the
	 * mock does not apply by default.
	 */
	private fun ask(question: String): String {
		val result = mockMvc.perform(post("/api/ask")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""{"question": "$question"}"""))
			.andExpect(request().asyncStarted())
			.andReturn()
		await().atMost(Duration.ofSeconds(30)).untilAsserted {
			assertThat(result.response.getContentAsString(StandardCharsets.UTF_8))
				.containsAnyOf("event:done", "event:error")
		}
		return result.response.getContentAsString(StandardCharsets.UTF_8)
	}

	private companion object {

		/**
		 * The text of the `token` frames, the only frames carrying a `text` field. The
		 * scripted answers contain no quote or backslash, so no unescaping is needed.
		 */
		val TOKEN_TEXT = Regex("\"text\":\"([^\"]*)\"")

	}

}