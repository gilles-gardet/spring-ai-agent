package com.example.agents.tools

import org.springframework.ai.tool.annotation.Tool
import org.springframework.ai.tool.annotation.ToolParam
import kotlin.random.Random

/**
 * The points of interest tools the [guide specialist][com.example.agents.assistant.Agents.guideAgent]
 * can call. The suggestions are simulated deterministically from the city name and the weather
 * condition, so the demo has no external dependency and the offline tests get stable answers.
 */
class PoiTools {

	@Tool(description = "Get points of interest to see or do in a city, suited to a weather condition")
	fun pointsOfInterest(
		@ToolParam(description = "the name of the city, for example 'Paris'") city: String,
		@ToolParam(description = "the weather condition, for example 'sunny', 'light rain' or 'cloudy'") condition: String
	): String {
		val ideas = ideasFor(condition.trim().lowercase())
		val random = Random("${city.trim().lowercase()}-$condition".hashCode().toLong())
		val picked = ideas.shuffled(random).take(SUGGESTIONS)
		return "Points of interest in ${city.trim()} for ${condition.trim()}: " +
			picked.joinToString("; ")
	}

	/**
	 * The ideas suited to a weather condition, matched on the condition of the
	 * [weather tools][WeatherTools].
	 */
	private fun ideasFor(condition: String): List<String> = when {
		condition.contains("rain") || condition.contains("drizzle") || condition.contains("shower") -> RAINY
		condition.contains("sun") || condition.contains("clear") -> SUNNY
		condition.contains("cloud") || condition.contains("fog") || condition.contains("mist") || condition.contains("overcast") -> OVERCAST
		else -> GENERIC
	}

	private companion object {
		private const val SUGGESTIONS = 3
		private val SUNNY = listOf(
			"a park or garden for a picnic",
			"an open-air market",
			"a riverside or rooftop terrace",
			"a walk along the most beautiful streets",
			"a botanical garden",
			"a viewpoint over the city"
		)
		private val RAINY = listOf(
			"the main art museum of the city",
			"a historic covered passage",
			"a thermal spa or hammam",
			"a bookshop café",
			"an indoor market hall",
			"a planetarium"
		)
		private val OVERCAST = listOf(
			"an art gallery",
			"a historic district walk",
			"a natural history museum",
			"a covered market",
			"a cathedral or basilica",
			"a warm café by the window"
		)
		private val GENERIC = listOf(
			"the main museum of the city",
			"a historic district walk",
			"a local market",
			"a viewpoint over the city",
			"a characteristic café",
			"a garden or park"
		)
	}

}