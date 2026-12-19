# Spring AI Agent Demo

A multi-agent assistant built with [Spring AI Agent](https://github.com/spring-projects/spring-ai-agent), streaming answers over Server-Sent Events.

A single question goes through a pipeline of four agents: a triage orchestrator routes it to a specialist, the weather and guide specialists answer with tools, and a polish specialist rewrites the final answer in French.

## Architecture

```mermaid
graph TD
    question([question]) --> triage["triage (orchestrator)"]
    triage -->|"route = weather"| weather["weather specialist"]
    triage -->|"otherwise"| guide["guide specialist"]
    weather -->|"weather answer"| guide
    guide -->|"suggestions or answer"| polish["polish specialist"]
    polish --> answer(["answer in French"])
```

When the triage routes to `weather`, the weather specialist answers first and its answer flows to the guide specialist, which extracts the place and the condition from it and suggests points of interest. Otherwise the question goes straight to the guide specialist. The guide specialist's output always flows to the polish specialist: the weather specialist has no direct edge to it.

| Agent | Type | Role |
|---|---|---|
| `assistant` | `ModelGraphAgent` | Orchestrator: triages the question with a structured model call and routes it to a specialist |
| `weather` | `ModelGraphAgent` (`ToolCallLoop`) | Answers weather questions with the weather tools |
| `guide` | `ChatClientAgent` | Suggests points of interest suited to the weather, answers general questions |
| `polish` | `ChatClientAgent` | Rewrites the specialist's answer in French |

The weather specialist runs as a delegated subagent of the orchestrator; the guide and polish specialists run isolated, so they only see their own instructions and input.

Weather and points-of-interest data are simulated deterministically from the city name, so the demo has no external dependency and offline tests get stable answers.

## Prerequisites

- Java 25
- Maven
- An [Ollama](https://ollama.com) server with a chat model pulled, whose URL is set through `OLLAMA_BASE_URL` (the chat model defaults to `qwen4:35b-a3b-nvfp4`)

## Configuration

| Property | Environment variable | Default |
|---|---|---|
| `spring.ai.ollama.base-url` | `OLLAMA_BASE_URL` | none, required |
| `spring.ai.ollama.chat.model` | `OLLAMA_CHAT_MODEL` | `qwen4:35b-a3b-nvfp4` |

## Run

```bash
OLLAMA_BASE_URL=http://localhost:11434 mvn spring-boot:run
```

Open http://localhost:8080 and ask a question, for example:

- *What is the weather in Paris?*
- *What can I do in Lyon if it rains?*

## API

`POST /api/ask` with `{"question": "..."}` streams the run as Server-Sent Events:

| Event | Payload | Description |
|---|---|---|
| `status` | `{"phase": "started"}` | The run started |
| `route` | `{"route", "question"}` | The triage decision and the rewritten question |
| `agent` | `{"phase", "path"}` | A subagent started or completed |
| `tool` | `{"name", "arguments"}` | A tool call started |
| `tool-result` | `{"name", "result"}` | A tool call completed |
| `token` | `{"text"}` | A streamed token of the model answer |
| `done` | `{"answer"}` | The run completed with the final answer |
| `error` | `{"message"}` | The run failed |

## Tests

```bash
mvn test
```

The graph tests run offline with scripted models; `OllamaLiveTests` runs against the real Ollama server and is skipped when `OLLAMA_BASE_URL` is unset or the server is unreachable.