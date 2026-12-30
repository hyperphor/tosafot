# Getting notes out of Tosafot

Notes live in the extension, on your computer. There are six ways to take them elsewhere, all from the **Share** menu in a note's header:

| | What you get | Who can read it |
|---|---|---|
| [Copy as Markdown](#copy-as-markdown) | One note's thread on the clipboard | Wherever you paste it |
| [Copy Markdown, all notes](#copy-markdown-all-notes) | Every note on the page, on the clipboard | Wherever you paste it |
| [Post to X, Bluesky, or Mastodon](#post-to-social-media) | A draft post with the quote and link | Your followers, once you post it |
| [Export to notebook](#export-to-notebook) | One note as a block in Obsidian, Logseq, etc. | You |
| [All notes to a Logseq page](#all-notes-to-a-logseq-page) | Every note on the page, on a Logseq page of its own | You |
| [Export page with notes](#export-page-with-notes) | The whole page and all its notes, as one HTML file | Anyone you send it to, without Tosafot, and they can [reply](#replies) |

## Copy as Markdown

Copies the note as Markdown: the quoted passage as a blockquote, then each turn of the thread. Your questions are marked **Q:**, your comments **Note:**, and answers are labeled with the model that wrote them. Failed or empty answers are left out, and so are the hidden instructions that some prompts send to the model.

## Copy Markdown, all notes

Copies every saved note on the current page, in page order: a heading linking to the page, then each note as **Copy Markdown** would give it, separated by horizontal rules. It needs no setup.

## Post to social media

**X**, **Bluesky**, and **Mastodon** open the service's compose page in a new tab, with a draft made of:

- the quoted passage, in quotation marks;
- your comments on it, or, if you haven't written any, the first answer;
- the page's title and link.

The draft is clipped to fit the service's length limit (280, 300, and 500 characters), cutting at a word boundary. Nothing is posted until you post it yourself. No account or setup is needed in Tosafot. Mastodon goes through [share.joinmastodon.org](https://share.joinmastodon.org), which asks which server you use.

## Export to notebook

Adds the note to a Markdown-based notebook such as Obsidian or Logseq. The menu item's name is configurable in settings (default **Export to notebook**). It only appears in the menu once it's set up.

**Setting up**, on the Tosafot settings page:

1. Choose the notebook's daily notes folder. For a Logseq graph, choose the graph folder; its `journals/` folder is used.
2. Set a tag (default `tosafot`), which marks every exported note.

**What it writes**: one outline block at the end of the most recent note in that folder, by file name. If the folder is empty, it creates today's note, named Logseq-style (`2026_12_08.md`). The block is:

- a link to the page with the tag, e.g. `[Page title](https://…) #tosafot`;
  - the quoted passage;
  - each question, with its answers under an `#AskClaude` block (as the logseq-claude plugin does);
  - each comment, as a plain block.

Answers are split into blocks the way Logseq expects: paragraphs, headings, code blocks, and tables each become a block, and list items become nested blocks.

**Exporting again** updates the same block where it is, rather than adding a copy. The block carries an `id::` property for this. If you've deleted the block or the note it was in, the next export adds it to the latest note again.

**Permissions**: Chrome may ask you to allow access to the folder again after a restart; the settings page has a button for that. Brave turns off the folder picker by default: open `brave://flags/#file-system-access-api`, set "File System Access API" to **Enabled**, and relaunch.

## All notes to a Logseq page

Next to the notebook export in the Share menu, and set up the same way, but it needs a Logseq graph folder. It puts every saved note on the current web page on a notebook page named `tosafot/<page title>` (the tag, then the title), with the page's address as its `url::` property. Each note is a block holding the quote, with the thread under it.

**Exporting again** rewrites those note blocks, so edits made inside them in the notebook are lost, and adds any new notes. Other blocks on the page are kept. The page is found by its name, so a renamed page gets a fresh copy.

## Export page with notes

Downloads the current page as a single HTML file, with all your notes on it, that anyone can open in a browser. Your reader does not need Tosafot, an account, or an API key.

**Before you export**, set your name on the settings page under "Your name (shown on pages you export…)". It appears in the file's header card and on your turns in the notes. Without it, the card says "Annotated with Tosafot" and your turns are labeled "Annotator".

**What's in the file**:

- The page as you see it: a snapshot of its current content, so pages that build themselves with scripts come out as they looked. The page's own scripts are removed, so it can't change itself or redraw over the notes.
- Every note on the page that has something in it, whether it's open or closed. Closed notes stay closed in the file, showing just their highlight.
- Answers with their formatting (lists, bold, code, links). Hidden prompt instructions are left out.
- A small viewer that shows the notes. It is part of the file and loads nothing from the internet or from the extension.

The file is named after the page's title, e.g. `lean-tutorial-tosafot.html`.

**What your reader sees**:

- Each note beside its passage, where you last left it (dragged notes included), with the passage highlighted. Notes that end in a comment start compact, and open fully on hover.
- A card in the top right corner: "Annotated by *your name* with Tosafot", the date, a link to the original page, and a **Hide notes / Show notes** button. Notes whose passage couldn't be found are listed in the card; click one to open it.
- Notes can be dragged by their header and closed with **×**. Clicking a highlighted passage opens its note again.

**Things to know**:

- The file contains the full page text and every note, including answers. Check what's in it before you send it.
- Images and stylesheets still load from the original site. A page that needs a login for those, or a page that was itself a file on your computer, may look plainer for your reader. The text and notes are always there.
- If you open an exported file in a browser that has Tosafot, the extension leaves it alone and the file's own viewer shows the notes. They are not added to your saved notes.

## Replies

<img src="media/export-replies.png" alt="An exported page with a reply from Bob in teal under the annotator's note, and the Save with replies button in the header card" width="720">

A reader of an exported page can answer back, still without Tosafot:

- **Reply to a note**: type in the **Reply…** box at the bottom of the note and press Enter (Shift+Enter starts a new line).
- **Comment on other text**: select any text on the page and click the **Comment** button that appears. This starts a new note, highlighted in teal so it stands apart from the annotator's yellow. A new note that's left empty goes away on Esc or a click elsewhere.
- **Their name**: the first reply asks for it, and the browser remembers it for next time.
- **Telling people apart**: once anyone besides the annotator has replied, every turn shows the name of who wrote it, and each replier's name and comments get a color of their own. The card lists "Replies from …".
- **Fixing a mistake**: readers can delete their own replies with the **delete** link next to them. They can't change or delete the annotator's notes.

Replies are kept only in that open tab until they're saved. **Save with replies** appears in the card once there's something to save; it downloads a new copy of the page with the replies in it, named for the reader, e.g. `lean-tutorial-tosafot-bob.html`. The browser warns before closing the tab with replies that haven't been saved.

The reader sends that file back however they like: email, chat, a shared folder. Opening it shows the original notes and the replies together, and whoever opens it can reply and save again, so a page can go back and forth between any number of people.

**Limits of replies**: readers can't ask the model questions, since the file has no API key. Replies are plain text (no Markdown formatting). Where readers drag notes, and which ones they close, isn't saved into their copy. Replies stay in the file: there's no way yet to bring them into the annotator's own saved notes in the extension.
