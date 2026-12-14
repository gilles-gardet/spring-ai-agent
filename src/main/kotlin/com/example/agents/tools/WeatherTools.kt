package com.example.agents.tools

import org.springframework.ai.tool.annotation.Tool
import org.springframework.ai.tool.annotation.ToolParam
import kotlin.random.Random

/**
 * The weather tools the [weather specialist][com.example.agents.assistant.Agents.weatherAgent] can
 * call. The data is simulated deterministically from the city name, so the demo has no
 * external dependency and the offline tests get stable answers.
 */
class WeatherTools {

	@Tool(description = "Get the current weather of a city: condition, temperature, humidity and wind")
	fun currentWeather(
		@ToolParam(description = "the name of the city, for example 'Paris'") city: String
	): String {
		val random = Random(city.trim().lowercase().hashCode().toLong())
		val condition = CONDITIONS[random.nextInt(CONDITIONS.size)]
		val temperature = MIN_TEMPERATURE + random.nextInt(MAX_TEMPERATURE - MIN_TEMPERATURE)
		val humidity = 40 + random.nextInt(55)
		val wind = 5 + random.nextInt(30)
		return "Current weather in ${city.trim()}: $condition, ${temperature}°C, " +
			"humidity ${humidity}%, wind ${wind} km/h"
	}

	@Tool(description = "Get the weather forecast of a city for the next days")
	fun forecast(
		@ToolParam(description = "the name of the city, for example 'Paris'") city: String,
		@ToolParam(description = "the number of days to forecast, between 1 and 7") days: Int
	): String {
		val safeDays = days.coerceIn(1, 7)
		val random = Random("${city.trim().lowercase()}-forecast".hashCode().toLong())
		val lines = (1..safeDays).map { day ->
			val condition = CONDITIONS[random.nextInt(CONDITIONS.size)]
			val temperature = MIN_TEMPERATURE + random.nextInt(MAX_TEMPERATURE - MIN_TEMPERATURE)
			"Day $day: $condition, ${temperature}°C"
		}
		return "Weather forecast for ${city.trim()} over the next $safeDays day(s):\n" + lines.joinToString("\n")
	}

	private companion object {
		private val CONDITIONS = listOf("sunny", "partly cloudy", "cloudy", "light rain", "foggy", "clear")
		private const val MIN_TEMPERATURE = 3
		private const val MAX_TEMPERATURE = 32
	}

}