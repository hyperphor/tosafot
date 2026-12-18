I want some way to share an annotated page. 

Typically this is a local html page without deoendencies which makes things simpler.

So, there should be a command that writes out the page with annotations, in a new local html file, which does not require Tosafot extension or database.

The annotations should be draggable and dismissable but otherwise not functional.

There should be a heading annotation that plugs Tosafot (and I guess names the author, it wont always be me)

# Future

If the reader DOES have the extension, allow further annotation with authorship distinguished.


# Plan

## What the exported file is

One self-contained `.html` file:

- **The page**: a snapshot of the rendered DOM (`document.documentElement`), not the original source, so script-built pages come out as the reader saw them.
  - Remove `<tosafot-host>`, every `<script>`, and any `<meta http-equiv="Content-Security-Policy">`. Without scripts the page can't re-render over the notes, and nothing blocks our inline script.
  - Add `<base href="{original URL}">` (unless the page already has one) so relative images and CSS still resolve. For a `file://` page this only works on the author's machine. Inlining same-origin stylesheets fixes the usual local case; images can stay linked in v1.
- **The notes**: a `<script type="application/json" id="tosafot-export">` block. JSON is escaped so `</` can't end the script early.
- **A viewer**: one inline `<script>` (a compiled ClojureScript bundle) that reads that JSON, re-anchors the notes, and draws them in a shadow root using the extension's own styles.

### Export data

```clojure
{:export/version 1
 :export/tool    {:name "Tosafot" :version "0.9.x" :url ui/home-url}
 :export/author  "Name"            ; from settings, may be blank
 :export/created inst
 :export/source  {:url .. :title ..}
 :export/notes   [{:id .. :target {:quote .. :pos ..}   ; as stored
                   :offset {:dx :dy}                  ; dragged position, if any
                   :hidden? bool :compact? bool
                   :thread [{:who "Name"|"Note"|"claude-…" :kind :ask|:comment|nil
                             :created inst :html "<sanitized>"}]}]}
```

Markdown is rendered and DOMPurify-sanitized **at export time**, so the viewer never loads `marked` or DOMPurify. The raw `:msg/text` and `:msg/author` are stored as well, so a later version can import the notes (see Future).

Which notes go in: every note on the page with a non-empty thread, whether saved, open, or closed. Orphans (text not found on the page) are listed in the header card.

## The viewer (exported page, no extension)

New namespace `tosafot.viewer` and a new shadow-cljs build `:viewer` → `ext/js/viewer/viewer.js`.

- **Anchoring**: the same text index and `anchor/locate` the content script uses, with the stored `:pos` tried first. The page is a static snapshot, so it should almost always match exactly.
- **Highlights**: CSS Custom Highlight API, same colors as now.
- **Notes**: read-only sidenotes placed with the same `sidenote-position` and drag offset logic. Each has a header (logo + Tosafot link), the quote, and the thread. There's no composer, share menu, or delete.
  - Draggable by the header. Positions are not saved.
  - × dismisses a note; clicking its highlight brings it back.
  - Notes hidden in the source open closed (highlight only). Notes that end in a comment open compact, as they do on load in the extension.
- **Header card**: a fixed, dismissable card in the top corner reading "Annotated by **{author}** with **Tosafot** · {date}", with a link to the original URL and the Tosafot home page. When there's no author: "Annotated with Tosafot". It also holds the orphan list and a "show/hide all notes" toggle.
- Human turns show the author's name instead of "You". Comments still show "Note".

## The command (extension side)

- **Trigger**:
  - An "Export page with notes" item in each note's share menu.
  - Optionally, a right-click item on the toolbar button via `chrome.contextMenus`. That needs a new permission, so leave it for later.
- **Content script** `export-page!`:
  1. Collect the notes from `state` and build the export data with a pure function, `tosafot.export/build`.
  2. Clone `document.documentElement`, then apply the cleanup and `<base>` steps.
  3. Get the viewer source from the service worker (a `viewer-source` message). The service worker reads its own file, so no `web_accessible_resources` entry is needed, and pages can't probe for the extension through one.
  4. Put the JSON and viewer scripts at the end of `<body>`, serialize the document, and download it as a Blob through an `<a download>` link. The filename is `{slugified title}-tosafot.html`. No `downloads` permission is needed.
- **Settings**: add `:author-name` to `config/defaults` and an "Your name (shown on exported pages)" field to the options page.

## Refactors this needs

- Move the text index (`text-index`, `boundary->offset`, `offsets->range`, `last-index`) out of `ext/content.cljs` into a shared `tosafot.page` namespace that the content script and the viewer both use.
- Split `ui.cljs` so the viewer doesn't pull in `marked` and DOMPurify:
  - `tosafot.ui.base`: `styles`, `logo`, `home-link`, `at`, `draggable!`, `short-quote`, `sidenote-position`, the turn markup.
  - `tosafot.ui`: the interactive pieces, which requires base.
- `tosafot.export` (cljc, pure): `build` (annotations + author + source → export data), `who` labels, `escape-json-for-script`, `filename`. Unit-tested.

## Steps

1. Refactor the text index into `tosafot.page`. Plain move, existing e2e stays green.
2. Split out `ui.base`.
3. Write `tosafot.export` and its tests in `test/tosafot/export_test.cljc`.
4. Write `tosafot.viewer` and the `:viewer` build, and add the build to `bb build`. Test it by hand on an HTML file that has embedded data written by hand.
5. Extension side: the `export-page!` content-script function, the `viewer-source` message in the service worker, the share-menu item, and the author-name setting.
6. e2e: in `dev/e2e.mjs`, export the fixture page with two notes (one dragged, one comment). Open the downloaded file in a **separate browser with no extension** and check that:
   - the notes and highlights are there and the author appears in the header;
   - dragging moves a note and × hides it;
   - the page makes no requests to `chrome-extension://`.
7. Docs: README section, store listing blurb, version 0.10.0.

## Open questions

- **Opening the export with the extension installed**: the content script will also run on the file (if file access is allowed). Done in v1: the content script notices `#tosafot-export` and stays out of the way, letting the viewer own the page. That hook is also where Future import would go.
- **Stylesheets aren't inlined yet.** `<style>` elements filled through the CSSOM (CSS-in-JS) get their rules written out. Linked stylesheets resolve through `<base>`, which fails for a `file://` page opened on another machine. Inlining them means rewriting each sheet's relative `url()`s, and Chrome won't let a `file://` page read its own sheets' rules anyway.
YES
- **Should the author be asked at export time when the name is blank?** Leaning no: the export just says "Annotated with Tosafot".
YES
- **Pages with heavy remote assets or auth-gated CSS** will look worse offline. Is it worth inlining images as data URLs (a bigger file, but truly self-contained)? Could be an option later.
YES
- Should exported LLM answers be labeled with the model name, as they are in the extension now, or just "AI"?
Just AI is fine

## Future (from above): further annotation by readers with the extension

The embedded `:export/notes` keep raw text and authors, so the extension can import them as notes on the file's URL. Each imported note is tagged `{:type :human :name "Author"}`, and the reader's own turns are tagged with their name. This needs `:msg/author` to carry a name, which is a schema addition and a good thing to have anyway. Re-exporting then merges the notes and keeps both authors visible.


## Export with feedback

The recipient of such annotations naturally wants to talk back! (Esp if they are the original author). And they probably don't have the extension.

### Easy : require the extension
Doesn't work for my immediate use case (was to boss commenting on his writing).

But say you do that.

- That takes care of UI, what about actually transmitting the response? You would need to export and upload. That's OK, part of the paradigm (but so old-fashioned compared to real cloude solutions).

Would need to make sure annotation-on-annotations work, and also choose a new color or something to distinguish. 

You could just do this now, except I think the extension is deliberately made to not work on already annotated pages. Could turn that off. 

If that works, then add a "Install Tosafot to talk back" link and voila, viral (that's a joke).


### Even easier 
(given that I don't have to actually do it myself)

Package up the whole extension or enough of it that re-annotation works. That sounds a bit impractical, but why not try it.

#### Done (branch export-feedback)

The viewer embedded in an exported page now takes replies, so no extension is needed on either side:

- Each note has a one-line **Reply…** box. Enter (or Reply) adds a comment; Shift+Enter is a newline.
- Selecting page text shows a **Comment** button that starts a new note. Empty new notes are dropped on click-away or Escape, as in the extension.
- The reader's name is asked for (`prompt()`) on their first reply and kept in `localStorage`.
- Authorship: once anyone besides the annotator has replied, human turns show names instead of "Note", and each other person gets a color from a small palette (`export/contributors` order). Notes a reader started are highlighted teal (`tosafot-reply` highlights). The card says "Replies from …".
- Readers can delete their own replies (not the annotator's turns); a reader's note goes with its last reply.
- **Save with replies** (shown once there are unsaved replies) downloads `{title}-tosafot-{reader}.html`: the same file as served, with `#tosafot-export` rewritten (`snapshot/resaved-html`). Leaving with unsaved replies warns via `beforeunload`.
- Replies are stored as `{:kind "comment" :author {:type "human" :name ..} :reply? true}` with raw `:text` and no `:html`; the viewer shows them as plain text (no Markdown, since the viewer doesn't carry `marked`/DOMPurify). Pure helpers: `export/reply-message`, `add-reply`, `remove-reply`, `contributors`, `reply-filename`.
- e2e covers a reply, a reader-started note, the save, and reopening the saved copy.

Not done: no asking the model from the viewer (no key); dragged positions and closed notes aren't saved into the copy; the extension still ignores exported files, so replies can't be pulled into the annotator's own notes (that is the import in Future above).
