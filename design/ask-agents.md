# Tosafot: asking project agents, other LLMs and people

Draft, 2026-12-08. An addition to [design.md](design.md).

NOTE: some of this overlaps with ThirdMind/defagent, and probably don't want to do both. Needs thinking


## Summary

Today Tosafot asks one kind of answerer: an LLM provider, called straight from the extension. This adds a second
kind and a third:

- a **project agent**: Claude Code (the agent loop and its file tools) pointed at one codebase, run on a server and
  reached over HTTP, so a question asked about a web page can be answered with the project's own files;
- **other LLMs**, behind the same HTTP contract, so a different model or a gateway is a configuration change;
- **human agents**: a person who answers later, so a question can go to a subject-matter expert and come back into
  the same thread.

All three are the same thing to Tosafot: an *agent* that takes a question about a selection and returns an answer,
streamed or late, with provenance. The work is one small contract and a few adapters, not three features.

## Background

- The extension already has a provider-agnostic LLM client in its service worker, and threads that mix model
  replies with the user's own comments ([design.md](design.md), Goals 3 and 4). A human's answer is a comment by
  someone else; it needs a place in the thread, not a new mechanism.
- design.md lists a hosted backend as a non-goal, and that stays true: Tosafot remains a standalone extension. What
  changes is that it can be pointed at an endpoint the user (or their team) runs. No endpoint configured, no change.
- The motivating case is a project with its own knowledge base. In `em-semi-domain-knowledge` (an ontology of
  semiconductor test and root-cause analysis, with a Prolog reasoner and a pipeline), questions come up while
  reading generated pages ("how is lot order handled when lots are not processed sequentially?"). A general LLM can
  only guess at the answer. An agent that can read the repository can give an answer that cites files, and for the
  questions it cannot settle, the project already routes them to experts as yes/no questions with a proposed answer
  (`domain-knowledge/ontology/docs/SME-OPEN-ISSUES.md`).

## Goals

1. Ask a project agent a question about a selection and read the answer in the margin, with file citations.
2. Ask any other LLM through the same path, chosen per question or per prompt.
3. Ask a person. The question is delivered to them, the note shows it as pending, and their answer arrives in the
   thread later, attributed to them.
4. Ask several agents the same question and see the answers side by side.
5. Record, with every answer, who or what gave it, from which revision of the project, and at what cost, because
   the answers differ in authority.

### Non-goals (for now)

- A hosted service run by Tosafot, accounts, or billing.
- Letting any agent change the project. These agents answer questions; they do not edit.
- Replacing a project's own review process. A human answer here is a comment, not a decision.

## Agent kinds

| Kind | Who answers | Latency | Knows the project | What its answer is worth |
|---|---|---|---|---|
| `llm` | a model, called directly or through a gateway | seconds, streamed | no, only the quoted text and thread | a general answer; can be wrong without saying so |
| `project` | Claude Code with read-only file tools on one repo | tens of seconds to minutes, streamed | yes, it reads the files | grounded when it cites; still model output |
| `human` | a named person or group | minutes to days | as much as they know | expert testimony; the strongest and the slowest |

## The contract

One small HTTP/JSON interface, the same for every kind. The extension needs nothing else from an agent.

### `GET /v1/agents`

Lists what the endpoint offers, so the settings page can build its menu:

```json
{ "agents": [
  { "id": "em-semi-dk", "kind": "project", "label": "em-semi domain knowledge",
    "scope": "Read-only questions about the em-semi-domain-knowledge repository.",
    "streaming": true, "async": false, "revision": "6b0511d" },
  { "id": "sme-semiconductor", "kind": "human", "label": "Semiconductor SMEs",
    "scope": "Domain questions the repository cannot settle.", "streaming": false, "async": true }
] }
```

### `POST /v1/ask`

```json
{
  "conversation_id": "c_8f2",
  "agent": "em-semi-dk",
  "question": "How are lots that were not processed sequentially handled?",
  "context": {
    "quote": "…the selected text…",
    "url": "https://example.org/page",
    "title": "…",
    "surrounding": "…a paragraph either side…"
  },
  "thread": [
    { "author": { "kind": "human", "name": "mt" }, "text": "…earlier turn…" },
    { "author": { "kind": "project", "agent": "em-semi-dk" }, "text": "…earlier answer…" }
  ],
  "answer_format": "free_text"
}
```

- `thread` is the whole thread so far. An agent that keeps its own session may ignore it; a stateless one needs it.
  The client always sends it, so an agent can be swapped mid-conversation.
- `answer_format` is `free_text`, `yes_no` or `choice`. For `yes_no` the question may carry `proposed_answer`, the
  shape the SME questions already use. It matters most for human agents, where a short answer is faster to give.
- `context` is the *selected page text*, which is untrusted (see Security).

### Response, for agents that answer now

`text/event-stream`, one event type per line of progress:

```
event: status    data: {"state": "working"}
event: delta     data: {"text": "…"}
event: citation  data: {"path": "domain-knowledge/ontology/slices/sem/stdf.ttl", "line": 252, "quote": "…"}
event: done      data: {"answer_id": "a_1", "agent": {…}, "revision": "6b0511d", "usage": {…}}
event: error     data: {"code": "refused|budget|unavailable", "message": "…"}
```

`delta` is optional; an agent that cannot stream sends one `delta` and `done`. `citation` is optional and is what
makes a `project` answer checkable.

### Response, for agents that answer later

`202` with a ticket, then the same events on a second endpoint:

```
POST /v1/ask      → 202 {"ticket": "t_91", "state": "pending", "expected": "days"}
GET  /v1/ask/t_91/events   (SSE; or poll GET /v1/ask/t_91)
```

States are `pending`, `answering`, `answered`, `declined`. A human answer arrives as one `delta` plus `done`, with
`agent.kind = "human"` and the person's name. The extension shows the note as pending and fetches the answer when it
next opens the page, since a service worker cannot wait for days. A webhook or push is an option for later.

### Authentication

A bearer token per endpoint, entered on the settings page next to the existing API keys. The endpoint decides what
a token may ask and how much it may spend; the extension only sends it.

## Adapters

### Direct LLM

The existing client already does this. It is exposed as an agent of kind `llm` with no server in between, so the
menu has one list. Nothing new to build beyond listing it.

### Project agent: Claude Code over a repository

A small server that wraps the Claude Agent SDK, which is Claude Code packaged as a library. Python
(`claude-agent-sdk`) and TypeScript (`@anthropic-ai/claude-agent-sdk`) are both documented. The option names below
are as the documentation states them; check them against the current docs before building.

| Need | Option |
|---|---|
| point it at the repository | `cwd` |
| load the project's `CLAUDE.md`, `.claude/` skills and settings | `setting_sources=["project"]` |
| make it a Q&A agent, not an editor | `allowed_tools=["Read","Glob","Grep"]`, `disallowed_tools=["Bash","Edit","Write"]`, `permission_mode="dontAsk"` |
| bound each question | `max_turns`, `max_budget_usd` |
| a system prompt that says "answer and cite, do not change anything" | append to the system prompt |
| continue a conversation | store the SDK session id against `conversation_id`; `resume` it |
| stream | `include_partial_messages`, forward the text deltas |

Mapping to the contract: partial text deltas become `delta`; tool calls that read a file become candidates for
`citation` (the server records the path and the lines the answer relied on); the final result becomes `done`, with
the session id kept server-side and the repository's `HEAD` revision reported so the answer can be tied to a
version of the project.

The agent runs with the project's own `CLAUDE.md`. In `em-semi-domain-knowledge` that file is a set of rules for
*changing* the ontology (branches, pull requests, regeneration). The Q&A agent must not follow those; the system
prompt and the denied tools are what keep it read-only, and the prompt should say so explicitly.

**Authentication to Anthropic.** Use an API key. The documentation does not say that powering an application for
other users from a Claude subscription is allowed, so do not assume it. Bedrock, Vertex and Foundry endpoints can be
used by setting the base URL.

**Hosting.** The SDK starts a subprocess per session. The documented pattern is a container per session or per
group of sessions, the repository mounted read-only, no network from the container, and the Anthropic call going
through a proxy that adds the credentials outside it. Memory grows with session length, so size containers from
measurement. Sessions are pinned to a container, for example by hashing the session id, and the transcript store can
be moved off local disk with the SDK's session-store option so a restart does not lose a conversation.

### Gateway to other LLMs

A server that accepts the contract and forwards to any provider: it turns `question`, `context` and `thread` into
that provider's request and its stream into events. It is the same shape as the project agent without the file
tools. It is optional: the extension's own client already reaches providers directly. Its value is a place to put
keys, a budget, and logging when several people share one.

### Human agents

A `human` agent is an adapter whose "model" is a queue.

1. `POST /v1/ask` creates a ticket and delivers the question to the person by whatever channel they use (email, chat,
   an issue tracker, a page like `SME-OPEN-ISSUES.md`).
2. The question is rendered for a person: the quoted text and its page, the thread so far, and, when the asker
   supplied them, a `proposed_answer` and `answer_format`.
3. Their reply is posted to the ticket and surfaces as an answer by name.

What Tosafot needs from it is small: the pending state, notification when it changes, and an author kind that
renders as a person's comment. Threads already hold human comments, so the answer is an ordinary entry whose author
is not the user.

## Threads, provenance and routing

- Every answer carries `agent` (id, kind, model or person), `revision` (project commit, for `project`), `usage`, a
  time, and its citations. The note shows the kind and name next to the answer. A model's guess, a repo-grounded
  answer and an expert's reply look different on purpose.
- The same thread can mix agents. A follow-up goes to the agent chosen in the note, which may differ from the one
  that answered before; the whole `thread` travels with it.
- **Fan-out.** One question to several agents returns one answer per agent, shown together and labelled. Disagreement
  is shown, not resolved. Choosing one to keep is the user's act.
- Export (to Markdown, to a notebook) keeps the attribution and the citations.
- Where a project has its own provenance rules, the answer's kind maps onto them: a human reply is expert
  testimony, a cited file passage is documentary, and an uncited model answer is neither. In
  `em-semi-domain-knowledge` the kinds are written down in `AGENTS.md` section 2. The contract only has to carry the
  kind and the citations; deciding what counts is the project's job.

## Security

- **The selected text is untrusted.** It comes from any web page and is sent to an agent that can read files. It
  must be passed as data (quoted, labelled as page content), never concatenated into instructions, and the agent
  must have no tool that could act on it. Read-only tools and no network are what bound the damage if it contains an
  instruction.
- **Read-only, enforced twice.** Tools denied in the agent's options, and the repository mounted read-only in the
  container, so a mistake in one is caught by the other.
- **Nothing else in the container.** No home directory, no credential files, no other repositories. The project
  agent should see the one repository and nothing around it.
- **Spend.** A per-question turn and budget cap, a per-token daily cap, and the usage reported in `done`.
- **Logs** record who asked what and what the agent read. They contain page text and answers, so they are private.
- A human agent's channel gets the quoted page text too. The asker should see what will be sent before it is.

## A worked example

The question comes from reading a generated page in `em-semi-domain-knowledge`: *in case a01 lots are assumed to be
sequential, but lots are not always processed sequentially: how is that represented and dealt with?* Asked of the
project agent, an answer of the kind it should give (illustrative, condensed from an answer worked out by hand from
the repository; this is not a recorded response):

> The ontology says that lot order is an assumption unless a clock grounds it: `stdf:MIR_START_T` is "the time
> order of the lots an extract holds", and "a lot ordered by its identifier instead is ordered by an assumption".
> The detectors order lots by identifier and nothing tests that against `START_T`. Trend frames need an order, not a
> timestamp (OPEN-WORK #228). The kernel cannot state "the lot sequence is the clock here", because
> `core:surrogateFor` is typed to quantities (open question Q11 in `REVIEW-analyses.md`).

with citations to `domain-knowledge/ontology/slices/sem/stdf.ttl` (line 252), `scripts/describe_case.py` (line 772,
insertion order taken only from `START_T`) and `docs/ontology-pipeline/OPEN-WORK.md` (#228). The part the repository
does not settle (for a litho drift, whether the relevant order is passage through that tool rather than test order)
is a question for a person, so the same note offers **Ask a person** with the question, the thread and a
`proposed_answer`.

## Phasing

1. **Project agent over one repository.** The server above, the contract's `ask` and `agents` endpoints, a menu entry
   in the extension, citations rendered as links. No human agents, no fan-out.
2. **Human agents.** Tickets, the pending state, delivery to one channel, an answer rendered as a person's comment.
3. **Fan-out and comparison**, and the gateway if several people are sharing keys.

## Open questions

- **Where does the conversation live?** The extension keeps threads today. A project agent also keeps a session. If
  they disagree (the server lost its session), the extension's copy wins and is replayed; the contract already sends
  the whole thread for that reason. Is that enough, or should the server be the record for shared threads?
- **Revision.** Should the question carry the revision it is about, so an answer to "how does X work" is tied to the
  commit the page was generated from, and not the repository's current head?
- **Human delivery and identity.** Which channel first, and how does a person's reply prove it is theirs?
- **Citations.** Are paths and lines enough, or should a citation be a link the extension can open (a GitHub URL
  pinned to the revision)?
- **Who runs the project agent?** Per project by its owners, or a shared service that is given repositories? The
  security section assumes the first.
- **Mid-answer interaction.** Does the user need to interrupt a long answer, or answer an agent's clarifying question?

## Sources and caveats

- The Agent SDK details (options, sessions, streaming, hosting and secure-deployment guidance, and the absence of a
  statement about subscription use for applications) are from the Claude Code documentation as summarised by a docs
  lookup on 2026-12-08. None of it has been run. Check each against the current page before relying on it:
  `https://code.claude.com/docs/en/agent-sdk/quickstart.md`, `.../configuration.md`, `.../claude-code-features.md`,
  `.../permissions.md`, `.../sessions.md`, `.../session-storage.md`, `.../streaming-output.md`, `.../hosting.md`,
  `.../secure-deployment.md`, and `https://code.claude.com/docs/en/headless.md` for the `claude -p` alternative.
- `claude -p` (the headless CLI, with `--allowedTools`, `--permission-mode dontAsk`, `--output-format stream-json`,
  `--resume`) is a simpler way to the same agent, suited to scripts. The SDK is the better base for a service.
- The contract in this document is a proposal. Nothing implements it yet.
- The worked example's claims come from `em-semi-domain-knowledge` as of its branch `mt/documentation`, and its file
  and line citations were checked on 2026-12-08.
