package com.example.agents.model

/**
 * The specialist the assistant routes a question to.
 */
enum class TriageRoute {
	WEATHER,
	GUIDE
}

/**
 * The structured output of the assistant's [triage][com.example.agents.assistant.Agents.TRIAGE_NODE] node: the
 * specialist [route] chosen for the question, and the [question] to forward to that
 * specialist, rewritten so that it is self-contained.
 */
data class Triage(
	val route: TriageRoute,
	val question: String
)