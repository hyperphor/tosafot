# Hosted Tosafot: per-site oracles and annotation stores

From the IDEA in TODO.md. Two linked ideas:

1. **Per-site AI source.** The model you ask depends on the site you're reading. On Venkat's pages you'd ask vgr_zirp, a RAG oracle over his corpus, not a general model. More such oracles are coming; ideally every site has one.
2. **Hosted (non-plugin) Tosafot.** A site embeds Tosafot directly, so readers get it with no extension. The site supplies the oracle and an annotation store.

Mad-visionary version: every participating site has both an LLM oracle and an annotation db, and Tosafot (embedded or extension) is the client for both.

First target: **AMMDI**. It's my site, it's static (goddinpotty output), and the corpus is already curated for publication.

## Goals

1. A reader on an AMMDI page can select text and ask about it, answered by an oracle that knows AMMDI, with links to the pages it drew on.
2. The same UI as the extension: toolbar, sidenotes, threads, prompts menu.
3. The extension, on a site that declares an oracle, can use it (per-site AI source).
4. One codebase: the embed and the extension share core, anchor, ui, and the streaming client.

### Non-goals (for now)

- Public, multi-user comments. That needs identity and moderation; see milestone 5.
- A general hosting service for other people's sites.
- Two-way sync between AMMDI annotations and the Logseq graph.

## Site discovery: how a page declares its oracle

A participating site publishes a small manifest:

```
<link rel="tosafot" href="/ammdi/.well-known/tosafot.json">
```

```json
{
  "name": "AMMDI",
  "oracle": {"url": "https://oracle.hyperphor.com/ammdi/ask", "label": "Ask AMMDI"},
  "annotations": {"url": "https://oracle.hyperphor.com/ammdi/annotations", "public": false},
  "embed": true
}
```

- `<link>` in the page beats `/.well-known/` at the origin root: AMMDI lives under a path on hyperphor.com, and one origin can host several sites.
- **Extension behaviour:** when the current page has a manifest with an oracle, the sidenote's model picker gains the site oracle and selects it by default. The user's own provider stays one click away. A per-site override in settings remembers the choice.
- `"embed": true` tells the extension the page runs the embedded Tosafot, so it stays out of the way (below).

Oracles that only exist as MCP servers (vgr_zirp today) don't fit this directly. Options: a small HTTP shim per oracle, or the extension speaks MCP-over-HTTP to a URL in settings. Defer until there's a second such oracle.

## Oracle protocol

Use the existing port protocol, over HTTP with SSE, so the client code is unchanged:

```
POST {oracle.url}
{selection, before, after, title, url, turns}     ; what the content script already sends

→ text/event-stream of
{type: "meta", provider, model}
{type: "delta", text}
{type: "sources", sources: [{title, url}]}        ; new, optional
{type: "done", stop-reason}
{type: "error", message}
```

- `sources` are shown under the answer as links and stored on the message as `:msg/sources`. They're the main thing an oracle gives over a plain model.
- The oracle owns the system prompt and the LLM key. The client sends no key.
- `turns` comes from `core/prompt-turns`. Hidden prompt instructions stay as they are, so the prompts menu works against oracles too.

## AMMDI oracle

A small Clojure service on the hyperphor server.

- **Corpus:** goddinpotty's published output, never the raw graph. Only pages that pass goddinpotty's entrance/exit rules may reach the index; private pages must not leak through answers. Build the index from the generated pages (or the block-map goddinpotty already has) as a deploy step, after site generation.
- **Retrieval:** chunk by block, embed, top-k by similarity, plus the page the reader is on (always included, since it's the obvious context). Return the chunks' pages as `sources`.
- **Generation:** Claude with a system prompt that answers from the retrieved text in AMMDI's voice, and says so when the corpus doesn't cover something.
- **Cost and abuse:** it's a public endpoint spending my API budget. Rate-limit per IP, cap output tokens, use a cheaper model by default, and set a daily spend ceiling that switches the oracle off with a polite error.

Reuse whatever pibot / vgr_zirp style RAG code already exists rather than writing retrieval from scratch.

## The embed

One script tag, added by goddinpotty's page template:

```
<script src="/ammdi/tosafot/embed.js" data-manifest="/ammdi/.well-known/tosafot.json" defer></script>
```

### Refactoring: a host adapter

`ext/content.cljs` calls Chrome directly in a few places: `send!` (storage), `chrome.runtime.connect` (asking), `config/load-settings`, open-options, and the runtime message listener. Pull these behind a host protocol:

| Operation        | Extension host                 | Embed host                                |
|------------------|--------------------------------|-------------------------------------------|
| list/put/delete  | service worker → IndexedDB     | localStorage; later, site API |
| ask (stream)     | port → service worker → LLM    | fetch + SSE → site oracle                 |
| settings         | chrome.storage                 | fixed, from the manifest                  |
| open settings    | options page                   | hidden                                    |

The rest of content.cljs (selection, anchoring, highlights, sidenotes) becomes host-agnostic: `tosafot.page`, with `ext/content.cljs` and a new `embed/main.cljs` as thin shells. That's most of the work, and it's worth doing anyway for the ThirdMind library goal (design.md milestone 5).

`llm/stream!` already does fetch + SSE parsing; add an `"oracle"` API style to it rather than a second client.

### Embed UI differences

- No provider settings, no notebook export, no options link. The prompts menu shows built-in prompts only; Save prompt… is hidden.
- The note header names the oracle ("Ask AMMDI") instead of linking to the extension's home page.
- Shadow DOM styles carry over. Check them against AMMDI's own sidenote CSS, which goddinpotty already uses for footnotes.

### Extension and embed on the same page

If the extension is installed, two toolbars would appear. The embed sets a marker (`<html data-tosafot-embed>`); the extension's content script sees it and does nothing on that page. The user's private extension notes on AMMDI pages are then unreachable there. Acceptable for now. Later, the embed could ask the extension for them.

## Annotation storage

- **First, private (milestone 3):** notes live in the reader's localStorage, keyed by normalized URL. The same data model, the same re-anchoring and orphans. Nothing goes to the server except oracle questions.
- **Later, public (milestone 5):** the manifest's `annotations` endpoint stores notes a reader chooses to publish, and the embed shows published notes from others. Needs identity (an email magic link, or IndieAuth for blyggers), moderation (my approval queue), and spam control. Webmention, as in the blygger hackathon design, is the natural way for a note made elsewhere to arrive.

In the visionary version, the extension can also post a note to a participating site's annotation store. That makes sites the hosts of their own marginalia, rather than a central service like Hypothesis.

## Milestones

1. **Host adapter refactor.** Split content.cljs into `tosafot.page` plus a host protocol. The extension behaves exactly as now, with e2e still green.
2. **AMMDI oracle.** Index the published corpus, `/ask` with SSE and sources. Test it from the extension through a manifest (per-site AI source, goal 3).
3. **Embed.** `embed.js` build, localStorage host, goddinpotty template hook, extension backs off. Ship on AMMDI.
4. **vgr_zirp and other oracles.** An HTTP shim or MCP support; per-site override in settings.
5. **Public annotations.** Identity, moderation, display of others' notes.

## Open questions

- Is the AMMDI oracle useful enough on its own to justify running a public endpoint? Try it privately (extension + manifest) before shipping the embed.
- Answers from the oracle vs. answers from a general model: should a note be able to ask both and show them side by side?
- Should published oracle answers become part of the corpus? (Feedback loop; probably not.)
- How does the manifest format relate to blygger's site metadata? It may belong there instead of in a Tosafot-specific file.
- Hosting: the same server as the site, or something serverless? Streaming responses rule out some serverless options.
