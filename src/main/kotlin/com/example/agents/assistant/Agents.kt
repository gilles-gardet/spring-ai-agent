package com.example.agents.assistant

import com.example.agents.model.Triage
import com.example.agents.model.TriageRoute
import com.example.agents.tools.PoiTools
import com.example.agents.tools.WeatherTools
import org.springframework.ai.agent.ExecutionContextPropagation
import org.springframework.ai.agent.chatclient.ChatClientAgent
import org.springframework.ai.agent.graph.ModelGraphAgent
import org.springframework.ai.agent.graph.builtins.ToolCallLoop
import org.springframework.ai.agent.graph.modelGraphAgent
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.model.ChatModel
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The agents of the demo, built from a [ChatModel].
 *
 *
 * The [assistant][assistant] orchestrator triages each question with a structured model call,
 * then routes it to the [weather][weatherAgent] specialist, a [ModelGraphAgent] running the
 * built-in tool call loop with weather tools, or to the [guide][guideAgent] specialist, a
 * [ChatClientAgent] with weather and points of interest tools that answers the other questions
 * and suggests points of interest suited to the weather.
 *
 * The answer of the weather specialist then flows to the guide specialist, which suggests what
 * to see or do there in that weather. The weather specialist runs as a
 * [DELEGATED][ExecutionContextPropagation.DELEGATED] subagent of the orchestrator; the guide
 * and the [polish][polishAgent] specialist, which rewrites the answer in French, run as
 * [ISOLATED][ExecutionContextPropagation.ISOLATED] subagents that only see their instructions
 * and their input. The run returns the rewritten answer.
 */
@Configuration(proxyBeanMethods = false)
object Agents {

	/** The name of the triage node of the [assistant][assistant]. */
	const val TRIAGE_NODE = "triage"

	/** The name of the [weather][weatherAgent] subagent of the [assistant][assistant]. */
	const val WEATHER_AGENT = "weather"

	/** The name of the [guide][guideAgent] subagent of the [assistant][assistant]. */
	const val GUIDE_AGENT = "guide"

	/** The name of the [polish][polishAgent] subagent of the [assistant][assistant]. */
	const val POLISH_AGENT = "polish"

	private const val ORCHESTRATOR_INSTRUCTIONS = """
		You are the triage step of a personal assistant. Read the user's question, then choose a route and rewrite the question for the specialist that will answer it.

		Routes:
		- WEATHER: the question asks about the current weather or a weather forecast of a place.
		- GUIDE: any other question, including what to see, do or visit in a place, and questions asking both for the weather and for suggestions.

		Rewrite the question so that the specialist can answer it without any other context.
	"""

	private const val WEATHER_INSTRUCTIONS = """
		You are a weather specialist. Answer questions about the weather of places using the weather tools. Call the appropriate tool with the place mentioned in the question, then answer concisely with the data it returned.
	"""

	private const val GUIDE_INSTRUCTIONS = """
		You are a local guide.

		If your input is the answer of the weather specialist, it describes the weather of a place: extract the place and the weather condition from it, call the pointsOfInterest tool with them, and reply with one line about the weather, followed by a short practical suggestion of what to see or do there in that weather.

		If your input is a question, answer it directly. When the question asks about the weather or about what to see, do or visit in a place, call the weather and points of interest tools and base your answer on the data they returned.

		Keep replies short and practical.
	"""

	private const val POLISH_INSTRUCTIONS = """
		You receive the answer of a specialist agent. Rewrite it in French, in a clear and concise way, preserving every fact, number and unit it contains. Return only the rewritten answer, without any comment or preamble.
	"""

	/**
	 * Expose the [assistant][assistant] as a bean on the auto-configured [ChatModel], a
	 * single model serving the orchestrator and all specialists as in production.
	 */
	@Bean
	fun assistant(chatModel: ChatModel): ModelGraphAgent<String, String> =
		assistant(chatModel, chatModel, chatModel, chatModel)

	/**
	 * Build the [assistant][assistant] with a distinct [chatModel] for the orchestrator,
	 * the [weather][weatherAgent] specialist, the [guide][guideAgent] specialist and the
	 * [polish][polishAgent] specialist, as in tests scripting each agent separately.
	 */
	fun assistant(orchestratorModel: ChatModel, weatherModel: ChatModel, guideModel: ChatModel, polishModel: ChatModel): ModelGraphAgent<String, String> =
		modelGraphAgent<String, String>(orchestratorModel) {
			name("assistant")
			description("Routes each question to the weather or guide specialist, then rewrites the answer in French")
			instructions(ORCHESTRATOR_INSTRUCTIONS)
			val triage = callModelStructured<Triage>(TRIAGE_NODE)
			val weather = subAgent(WEATHER_AGENT, weatherAgent(weatherModel))
			val guide = subAgent(GUIDE_AGENT, guideAgent(guideModel), ExecutionContextPropagation.ISOLATED)
			val polish = subAgent(POLISH_AGENT, polishAgent(polishModel), ExecutionContextPropagation.ISOLATED)
			start then triage
			transformingEdge(triage, weather, { TriageRoute.WEATHER == it.value?.route }) {
				it.value?.question.orEmpty()
			}
			transformingEdge(triage, guide) { it.value?.question.orEmpty() }
			edge(weather, guide)
			edge(guide, polish)
			edge(polish, end)
		}

	/**
	 * The weather specialist: a [ModelGraphAgent] running the built-in
	 * [ToolCallLoop] graph, with the [weather tools][WeatherTools].
	 */
	fun weatherAgent(chatModel: ChatModel): ModelGraphAgent<String, String> =
		ModelGraphAgent.builder(ToolCallLoop.create(), chatModel)
			.name(WEATHER_AGENT)
			.description("Answers questions about the weather of places")
			.instructions(WEATHER_INSTRUCTIONS)
			.tools(WeatherTools())
			.build()

	/**
	 * The guide specialist: a [ChatClientAgent] with the [weather tools][WeatherTools] and
	 * the [points of interest tools][PoiTools], instructed through the default system text
	 * of its [ChatClient]. It answers the questions the triage routed to it, and it suggests
	 * points of interest suited to the weather when it receives the answer of the weather
	 * specialist.
	 */
	fun guideAgent(chatModel: ChatModel): ChatClientAgent<String, String> {
		val chatClient = ChatClient.builder(chatModel)
			.defaultSystem(GUIDE_INSTRUCTIONS)
			.defaultTools(WeatherTools(), PoiTools())
			.build()
		return ChatClientAgent.builder(chatClient)
			.name(GUIDE_AGENT)
			.description("Suggests points of interest according to the weather and answers general questions")
			.build()
	}

	/**
	 * The polish specialist: a [ChatClientAgent] that rewrites the answer of the other
	 * specialists in French. It runs [ISOLATED][ExecutionContextPropagation.ISOLATED]: its
	 * conversation is empty, so it only sees its instructions and the answer to rewrite,
	 * never the question or the conversation of the orchestrator.
	 */
	fun polishAgent(chatModel: ChatModel): ChatClientAgent<String, String> {
		val chatClient = ChatClient.builder(chatModel)
			.defaultSystem(POLISH_INSTRUCTIONS)
			.build()
		return ChatClientAgent.builder(chatClient)
			.name(POLISH_AGENT)
			.description("Rewrites the answer of a specialist in French")
			.build()
	}

}