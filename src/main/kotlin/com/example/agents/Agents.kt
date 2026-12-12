package com.example.agents

import com.example.agents.tools.WeatherTools
import org.springframework.ai.agent.ExecutionContextPropagation
import org.springframework.ai.agent.chatclient.ChatClientAgent
import org.springframework.ai.agent.graph.ModelGraphAgent
import org.springframework.ai.agent.graph.builtins.ToolCallLoop
import org.springframework.ai.agent.graph.modelGraphAgent
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.model.ChatModel

/**
 * The agents of the demo, built from a [ChatModel].
 *
 *
 * The [assistant][assistant] orchestrator triages each question with a structured model
 * call, then routes it to a specialist: the [weather][weatherAgent] specialist, a
 * [ModelGraphAgent] running the built-in tool call loop with weather tools, or the
 * [research][researchAgent] specialist, a [ChatClientAgent]. Both specialists run as
 * [subagents][org.springframework.ai.agent.ExecutionContextPropagation.DELEGATED] of the
 * orchestrator, on a conversation derived from its own. Their answer then goes to the
 * [polish][polishAgent] specialist, an [ISOLATED][org.springframework.ai.agent.ExecutionContextPropagation.ISOLATED]
 * subagent that rewrites it in French, and the run returns that rewritten answer.
 */
object Agents {

	/** The name of the triage node of the [assistant][assistant]. */
	const val TRIAGE_NODE = "triage"

	/** The name of the [weather][weatherAgent] subagent of the [assistant][assistant]. */
	const val WEATHER_AGENT = "weather"

	/** The name of the [research][researchAgent] subagent of the [assistant][assistant]. */
	const val RESEARCH_AGENT = "research"

	/** The name of the [polish][polishAgent] subagent of the [assistant][assistant]. */
	const val POLISH_AGENT = "polish"

	private const val ORCHESTRATOR_INSTRUCTIONS = """
		You are the triage step of a personal assistant. Read the user's question, then choose a route and rewrite the question for the specialist that will answer it.

		Routes:
		- weather: the question asks about the current weather or a weather forecast of a place.
		- research: any other question.

		Rewrite the question so that the specialist can answer it without any other context.
	"""

	private const val WEATHER_INSTRUCTIONS = """
		You are a weather specialist. Answer questions about the weather of places using the weather tools. Call the appropriate tool with the place mentioned in the question, then answer concisely with the data it returned.
	"""

	private const val RESEARCH_INSTRUCTIONS = """
		You are a research specialist. Answer the question thoroughly, with a clear and well-structured reply.
	"""

	private const val POLISH_INSTRUCTIONS = """
		You receive the answer of a specialist agent. Rewrite it in French, in a clear and concise way, preserving every fact, number and unit it contains. Return only the rewritten answer, without any comment or preamble.
	"""

	/**
	 * Build the [assistant][assistant] with the given [chatModel] for the orchestrator and
	 * all specialists, as in production where a single model serves all agents.
	 */
	fun assistant(chatModel: ChatModel): ModelGraphAgent<String, String> =
		assistant(chatModel, chatModel, chatModel, chatModel)

	/**
	 * Build the [assistant][assistant] with a distinct [chatModel] for the orchestrator,
	 * the [weather][weatherAgent] specialist, the [research][researchAgent] specialist and
	 * the [polish][polishAgent] specialist, as in tests scripting each agent separately.
	 */
	fun assistant(orchestratorModel: ChatModel, weatherModel: ChatModel, researchModel: ChatModel, polishModel: ChatModel): ModelGraphAgent<String, String> =
		modelGraphAgent<String, String>(orchestratorModel) {
			name("assistant")
			description("Routes each question to the right specialist, then rewrites the answer in French")
			instructions(ORCHESTRATOR_INSTRUCTIONS)
			val triage = callModelStructured<Triage>(TRIAGE_NODE)
			val weather = subAgent(WEATHER_AGENT, weatherAgent(weatherModel))
			val research = subAgent(RESEARCH_AGENT, researchAgent(researchModel))
			val polish = subAgent(POLISH_AGENT, polishAgent(polishModel), ExecutionContextPropagation.ISOLATED)
			start then triage
			transformingEdge(triage, weather, { it.value?.route.equals("weather", ignoreCase = true) }) {
				it.value?.question.orEmpty()
			}
			transformingEdge(triage, research) { it.value?.question.orEmpty() }
			edge(weather, polish)
			edge(research, polish)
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
	 * The research specialist: a [ChatClientAgent], instructed through the default system
	 * text of its [ChatClient].
	 */
	fun researchAgent(chatModel: ChatModel): ChatClientAgent<String, String> {
		val chatClient = ChatClient.builder(chatModel)
			.defaultSystem(RESEARCH_INSTRUCTIONS)
			.build()
		return ChatClientAgent.builder(chatClient)
			.name(RESEARCH_AGENT)
			.description("Researches and answers general questions")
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