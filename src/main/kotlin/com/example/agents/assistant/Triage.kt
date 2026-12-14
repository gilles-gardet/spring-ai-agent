package com.example.agents.assistant

/**
 * The structured output of the assistant's [triage][Agents.TRIAGE_NODE] node: the
 * specialist [route] chosen for the question, and the [question] to forward to that
 * specialist, rewritten so that it is self-contained.
 */
data class Triage(
	val route: String,
	val question: String
)