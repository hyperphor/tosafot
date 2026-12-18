# Looking up notes by URL

Question: does loading a page parse every stored note's JSON to find the ones for that URL?
Should the store be indexed by URL?

## Short answer

It's already indexed. The SQLite snapshot (`bb db`) made it look otherwise because it only
copies `objects` and `revisions`, not the index store.

## What happens on page load

1. `content.cljs` `load-saved!` sends `{:type "ann/list" :url (normalize-url location.href)}`
   to the service worker.
2. `background.cljs` runs `(tm/find "annotation" {:attrs {:annotation/url url}})`.
3. Tunamelt's IndexedDB backend (`tunamelt/src/cljs/hyperphor/tunamelt/idb.cljs`, `candidates`):
   - looks up the `attrs` store's `type_attr_value` index with the key
     `["annotation" "annotation/url" url]`, which gives the keys of the matching notes;
   - `get`s just those records from `objects` and parses their JSON;
   - re-checks the attrs predicate, sorts by `updated`, and returns.

Only the matching notes are read and parsed. A full scan happens only for a `find` with no
positive attr.

Tunamelt writes the index on every `put`: one `attrs` row per top-level scalar attribute
(`index!`), plus FTS tokens. The SQLite backend has the same layout (`attrs` table, with an
index on `(type, attr, v_text)`).

## Measured (real data, 2026-11-21)

Snapshot of the Brave profile: 52 notes on 34 distinct URLs, about 100 KB of JSON, and
327 `attrs` rows. Every note has its `annotation/url` row. The timings are averages of 100 runs
inside the extension's service worker (headless Chrome for Testing):

| lookup                                | time    |
|---------------------------------------|---------|
| index probe + get/parse matches       | 0.54 ms |
| full scan: getAll + parse all + filter | 0.59 ms |

At this size the two are about the same. The scan grows with the number of notes and the
indexed lookup doesn't, so the index starts to matter at a few thousand notes. Either way the
IndexedDB time is small next to the message hop to the service worker and waking it when it's
idle. That hop is probably what dominates `ann/list` latency now. It hasn't been measured.

## What's actually worth changing

### 1. URL matching is exact (correctness, not speed)

`normalize-url` only strips the `#fragment`. These are all different keys today, so notes made
on one variant don't show up on another:

- `?utm_source=...` and other tracking params (common from email and social links)
- a trailing slash, as in `/p/foo` vs `/p/foo/`
- `http` vs `https`, `www.` vs bare host
- mobile/AMP variants, and `<link rel=canonical>` pointing somewhere else

Proposal: add a separate indexed attribute, `annotation/page`, holding a more aggressive
canonical key, and look notes up by that. Keep `annotation/url` as the URL the note was
actually made on.

- Canonical key: lowercase the host and drop `www.`; drop the scheme; drop the trailing slash;
  drop known tracking params (`utm_*`, `fbclid`, `gclid`, `mc_*`, `ref`, `s` on Substack...);
  sort the remaining params.
- Maybe prefer the page's `<link rel=canonical>` when it's on the same site. This needs the
  content script to send it, since the service worker can't see the DOM.
- Migration: notes without `annotation/page` are found by neither lookup. Either do a one-time
  pass in the service worker on startup (read all, compute the key, put), or query on both
  attrs for a while. The startup pass is simpler and the data is small.
- Note that the anchoring logic (quote + prefix/suffix) already survives small page changes,
  so matching a slightly different URL variant is safe.

### 2. Index write amplification (minor)

`index!` adds an `attrs` row for every top-level scalar, including values nobody queries
(`annotation/title`, `annotation/created`, `annotation/id`). FTS tokens are rewritten on every
save too, and notes auto-save. At current sizes this costs nothing measurable. If it ever
matters, tunamelt could take a per-type list of attrs to index. Not worth doing now.

### 3. Sequential gets in `candidates` (minor, tunamelt)

The matching objects are fetched one `await` at a time. Issuing the `get`s together
(`Promise.all` within the transaction) would help pages with many notes. It's small, it lives
in tunamelt, and it isn't needed yet.

### 4. Make the snapshot show the index

`dev/dump-db.mjs` should also copy the `attrs` store, so `bb db` reflects what's really there
and queries like `select id from attrs where attr = 'annotation/url' and v = ?` work the way the
extension's lookup does.

## Recommendation

No new URL index is needed. Do (1), canonical page keys, because missed notes on URL variants
are a real user-visible bug. Do (4) because it's a few lines. Leave (2) and (3) until there are
thousands of notes.
