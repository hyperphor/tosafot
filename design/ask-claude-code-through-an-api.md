# Asking Claude Code questions through an API

For: tosafot. Written 2026-12-22.

Goal: send questions to Claude Code, set up as it is in this project (it reads `CLAUDE.md`,
`AGENTS.md` and the project skills when it runs from the repo directory), from a program instead of
the terminal.

**Status of the details.** The option and flag names below are from memory and were not checked
against the current documentation. Check them with `claude --help` and the Agent SDK docs before
building on them.

## 1. The CLI, one question per call

```
cd /opt/repos/emergence/em-semi-domain-knowledge
claude -p "What can cause elevated contact resistance?" --output-format json
```

- The JSON reply includes a `session_id`. To continue that conversation:
  `claude -p "and how would I tell them apart?" --resume <session_id> --output-format json`
- `--output-format stream-json` streams events as lines, like the workbench's `/api/chat/stream`.
- `--allowedTools "Read,Grep,Bash(git log:*)"` and `--permission-mode` control what it may do
  without asking. Nobody can approve a prompt in this mode, so anything not pre-allowed is refused.

## 2. The Agent SDK, from your own code

- The `claude-agent-sdk` package for Python, and a TypeScript one. Call `query(prompt, options)` and
  iterate over the messages that come back.
- Set `cwd` to the repo and enable project settings (`setting_sources=["project"]`). Without that the
  SDK may not load `CLAUDE.md`, and the answers come from a generic Claude.
- Pass a `resume` session id to continue a conversation.

## 3. An HTTP API

Neither option is a server. A thin one takes `{message, session}`, calls the SDK or `claude -p`, and
returns the answer and the new session id: the shape of the workbench's `/api/chat`. A few dozen
lines of FastAPI. It could sit in the workbench as an "ask Claude Code" backend next to its Gemini
one. Not built yet.

## Decisions before building

- **Not the workbench chat.** The workbench's chat is its own Gemini agent with a fixed set of
  ontology lookup tools. Claude Code through an API can read the repo and run scripts, and with Bash
  allowed it can also edit files and push.
- **Safety.** For a read-only question service, allow only Read, Grep and Glob. No Edit, Write or
  Bash.
- **One checkout per caller.** AGENTS.md says one worktree and one branch per agent. Concurrent calls
  in one checkout can step on each other, so give a read-only service its own worktree.
- **Who runs it.** Each call uses the login or API key of whoever runs the server, so cost and access
  are theirs. Do not expose it beyond localhost without authentication.
- **Open questions.** Is it for one person, or for other people such as the SMEs? Read-only, or able
  to propose changes?
