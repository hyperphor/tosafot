(ns tosafot.ui.base
  "Static pieces of the note UI, without markdown or sanitizing deps: styles, logo, placement,
  dragging. Shared by the extension UI and the exported-page viewer."
  (:require [clojure.string :as str]
            [tosafot.core :as core]))

(def styles "
:host { all: initial; }
* { box-sizing: border-box; }
.sd { position: absolute; font: 13px/1.45 system-ui, -apple-system, sans-serif; color: #1d1d1f;
      background: #fff; border: 1px solid #d8d8de; border-radius: 8px;
      box-shadow: 0 4px 18px rgba(0,0,0,.14); }
.logo { flex: none; display: block; }
.toolbar { display: flex; align-items: center; gap: 1px; padding: 3px; font-weight: 600; font-size: 12px;
           line-height: 1; user-select: none; white-space: nowrap; }
.toolbar .ic { padding: 2px 3px; }
.toolbar .item { padding: 5px 8px; border-radius: 5px; cursor: pointer; }
.toolbar .item:hover, .toolbar .item.open { background: #f0ecff; }
.toolbar .more { color: #777; padding: 5px 7px; }
.toolbar .sep { width: 1px; align-self: stretch; background: #e4e4ea; margin: 3px 2px; }
.menu { position: absolute; z-index: 2; top: calc(100% + 4px); right: 0; min-width: 150px; padding: 4px;
        background: inherit; border: 1px solid #d8d8de; border-radius: 8px;
        box-shadow: 0 4px 18px rgba(0,0,0,.14); font-weight: normal; }
.menu .item { display: block; padding: 7px 9px; }
.menu hr { border: none; border-top: 1px solid #eee; margin: 4px 2px; }
.menu .dim { color: #888; }

.bubble:hover { background: #f3f0ff; }
.quote { color: #666; font-style: italic; border-left: 3px solid #e3c35a; padding: 1px 0 1px 7px;
         margin: 0 0 7px; max-height: 4.4em; overflow: hidden; }
button { font: inherit; font-size: 12px; padding: 3px 9px; border: 1px solid #ccc; border-radius: 5px;
         background: #f7f7f9; color: inherit; cursor: pointer; }
button:hover { background: #ecebf5; }
button:disabled { opacity: .45; cursor: default; }
button.primary { background: #ece6ff; border-color: #b9a8f0; }
textarea { width: 100%; min-height: 3.2em; resize: vertical; font: inherit; padding: 5px;
           border: 1px solid #ccc; border-radius: 5px; background: #fff; color: inherit; }
.actions { display: flex; gap: 5px; align-items: center; margin-top: 5px; }
.note { width: var(--w, 360px); max-height: 75vh; display: flex; flex-direction: column; }
.note-head { display: flex; align-items: center; gap: 6px; padding: 5px 8px; cursor: move;
             border-bottom: 1px solid #eee; color: #777; font-size: 11px; user-select: none; }
a.home { display: flex; align-items: center; gap: 6px; color: inherit; text-decoration: none; }
a.home:hover .title { text-decoration: underline; }
.note-head .home { margin-right: auto; }
.note-head .title { color: #6a5acd; font-weight: 600; }
.note-head button { padding: 0 6px; border: none; background: none; font-size: 11px; color: inherit; }
.note-head button.close { font-size: 14px; }
.orphans { position: fixed; right: 16px; bottom: 16px; width: 300px; padding: 0; }
.orphans .badge { display: flex; align-items: center; gap: 6px; padding: 6px 10px; cursor: pointer;
                  font-size: 12px; }
.orphans ul { list-style: none; margin: 0; padding: 0 0 4px; border-top: 1px solid #eee;
              max-height: 40vh; overflow-y: auto; }
.orphans li { padding: 5px 10px; cursor: pointer; }
.orphans li:hover { background: #f3f0ff; }
.orphans .badge .label { margin-right: auto; }
.orphans .badge .caret { color: #888; }
.orphans .badge:hover .label { text-decoration: underline; }
.orphans .badge button.dismiss { border: none; background: none; padding: 0 4px; font-size: 14px; color: #888; }
.orphans .first { color: #888; font-size: 12px; }
.orphans .row-actions, .orphans .suggest { display: flex; flex-wrap: wrap; gap: 4px; margin-top: 4px; }
.orphans .row-actions button, .orphans .suggest button { font-size: 11px; padding: 1px 6px; }
.orphans .suggest button { background: #ece6ff; border-color: #b9a8f0; }
.orphans .status { margin-top: 3px; }
.orphans .move-form { margin-top: 4px; cursor: default; }
.orphans .move-form .row { display: flex; gap: 4px; }
.orphans .move-form input { flex: 1; min-width: 0; font: inherit; font-size: 12px; padding: 2px 5px;
                            border: 1px solid #ccc; border-radius: 5px; background: #fff; color: inherit; }
.orphans .move-form .err { color: #c0392b; font-size: 11px; }
.orphans .move-form .err:empty { display: none; }
.note-body { padding: 7px 10px; overflow-y: auto; flex: 1; min-height: 0; }
/* Compact: just the comments, until hovered or focused. */
.note.compact:not(:hover):not(:focus-within) { width: min(220px, var(--w, 360px)); box-shadow: 0 1px 5px rgba(0,0,0,.12); }
.note.compact:not(:hover):not(:focus-within) :is(.note-head, .note-msg, .quote, .composer,
  .turn:not(.comment), .turn .meta, .turn .status) { display: none; }
.note.compact:not(:hover):not(:focus-within) .note-body { padding: 4px; max-height: 5.6em; overflow: hidden; }
.note.compact:not(:hover):not(:focus-within) .turn { margin: 0; font-size: 12px; }
.note.compact:not(:hover):not(:focus-within) .turn + .turn { margin-top: 3px; }
.turn { margin: 0 0 9px; }
.turn .meta { font-size: 11px; color: #999; margin-bottom: 1px; }
.turn.human .text { font-weight: 600; }
.turn.comment .text { font-weight: normal; background: #fff8dc; border-left: 3px solid #e3c35a;
                      padding: 3px 7px; border-radius: 0 4px 4px 0; }
.text > :first-child { margin-top: 0; }
.text > :last-child { margin-bottom: 0; }
.text pre { background: #f5f5f7; padding: 6px; border-radius: 4px; overflow-x: auto; }
.text code { font-size: 12px; }
.text p, .text ul, .text ol { margin: .45em 0; }
.text ul, .text ol { padding-left: 1.3em; }
.status { color: #888; font-size: 12px; margin-top: 2px; }
.status:empty { display: none; }
.status.error { color: #c0392b; }
.composer { padding: 6px 8px; border-top: 1px solid #eee; }
.prompts { position: relative; margin-left: auto; }
.prompts .menu { top: auto; bottom: calc(100% + 4px); min-width: 190px; max-height: 50vh;
                 overflow-y: auto; background: #fff; color: #1d1d1f; }
.prompts .save-form { display: flex; gap: 4px; padding: 4px; }
.prompts .save-form input { flex: 1; min-width: 0; font: inherit; padding: 3px 5px;
                            border: 1px solid #ccc; border-radius: 5px; }
.turn .meta { display: flex; align-items: center; gap: 4px; }
.turn .edit-turn { padding: 0 3px; border: none; background: none; font-size: 11px; color: #6a5acd; }
.turn .edit-turn:hover { text-decoration: underline; background: none; }
.turn .editor .actions { margin-top: 4px; }
.turn .copy-turn { padding: 0 3px; border: none; background: none; opacity: 0; line-height: 0; }
.turn:hover .copy-turn { opacity: 1; }
.composer textarea { min-height: 2.4em; }
.share { position: relative; }
.share .menu { min-width: 170px; white-space: nowrap; background: #fff; color: #1d1d1f; cursor: default; }
.menu button.item { display: flex; align-items: center; gap: 9px; width: 100%; text-align: left;
                    border: none; background: none;
                    border-radius: 5px; font-size: 13px; }
.menu button.item:hover { background: #f0ecff; }
.icon { flex: none; display: block; }
.icon.copy { fill: none; stroke: #777; stroke-width: 2; }
.icon.notebook, .icon.page { fill: none; stroke: #6a5acd; stroke-width: 2; }
.note-msg { padding: 5px 10px; font-size: 12px; color: #2a7; border-bottom: 1px solid #eee; }
.note-msg.error { color: #c0392b; }
.note-msg button { margin-left: 6px; font-size: 11px; padding: 1px 6px; }
.icon.x { fill: #000; } .icon.bluesky { fill: #1185fe; } .icon.mastodon { fill: #6364ff; }
@media (prefers-color-scheme: dark) {
  .sd { background: #232326; color: #e8e8ea; border-color: #444; }
  .toolbar .item:hover, .toolbar .item.open, button:hover { background: #34343a; }
  .toolbar .sep, .menu hr { background: #3a3a3e; border-color: #3a3a3e; }
  .menu { border-color: #444; }
  .share .menu, .prompts .menu { background: #232326; color: #e8e8ea; }
  .prompts .save-form input { background: #2c2c30; color: inherit; border-color: #555; }
  .icon.x { fill: #e8e8ea; }
  .menu button.item:hover { background: #34343a; }
  button, textarea { background: #2c2c30; border-color: #555; }
  button.primary { background: #3b3360; border-color: #6c5cb5; }
  .note-head, .composer, .orphans ul { border-color: #3a3a3e; }
  .orphans li:hover { background: #34343a; }
  .orphans .suggest button { background: #3b3360; border-color: #6c5cb5; }
  .orphans .move-form input { background: #2c2c30; border-color: #555; }
  .turn.comment .text { background: #3a3424; }
  .note-head .title { color: #b3a8f5; }
  .text pre { background: #2c2c30; }
}
")

(def home-url "https://github.com/hyperphor/tosafot")

(defn home-link
  "Link to the Tosafot home page, opening in a new tab."
  [& children]
  (into [:a {:class "home" :href home-url :target "_blank" :rel "noopener" :title "Tosafot home page"}]
        children))

(defn px [n] (str (js/Math.round n) "px"))

;;; Same art as assets/icon-small.svg, built as DOM so page CSPs can't block it.
(def ^:private logo-rects
  [[4 4 120 120 24 "#5a4abb"]
   [20 20 88 12 3 "#f0ebff"] [20 38 20 70 3 "#f0ebff"] [88 38 20 70 3 "#f0ebff"]
   [46 38 36 52 3 "#ffffff"] [46 96 36 12 3 "#f0ebff"]
   [46 58 36 13 0 "#ffb81c"] [54 43 20 8 2 "#3d2f8f"]])

(defn logo
  "The Tosafot icon as an inline SVG element, `size` px square."
  [size]
  (let [ns "http://www.w3.org/2000/svg"
        svg (js/document.createElementNS ns "svg")]
    (doseq [[k v] {"viewBox" "0 0 128 128" "width" size "height" size
                   "class" "logo" "aria-hidden" "true"}]
      (.setAttribute svg k v))
    (doseq [[x y w hh r fill] logo-rects]
      (let [el (js/document.createElementNS ns "rect")]
        (doseq [[k v] {"x" x "y" y "width" w "height" hh "rx" r "fill" fill}]
          (.setAttribute el k v))
        (.appendChild svg el)))
    svg))

(defn at [el {:keys [x y]}]
  (set! (.. el -style -left) (px x))
  (set! (.. el -style -top) (px y))
  el)

(defn short-quote [s n]
  (core/clip-after (str/replace s #"\s+" " ") n))

(defn clamp-x!
  "Shift an absolutely positioned `el` left so it fits in the viewport."
  [^js el]
  (let [max-x (- (+ js/window.scrollX js/document.documentElement.clientWidth) (.-offsetWidth el) 8)]
    (when (> (.-offsetLeft el) max-x)
      (set! (.. el -style -left) (px (max js/window.scrollX max-x))))
    el))

(defn draggable!
  "Drag `el` by `handle`; after a drag that moved it, calls (on-move {:x :y}) in document coords."
  [^js el ^js handle on-move]
  (.addEventListener
   handle "mousedown"
   (fn [^js e]
     (when-not (.closest (.-target e) "button, a, .menu")
       (.preventDefault e)
       (let [x0 (- (.-pageX e) (.-offsetLeft el))
             y0 (- (.-pageY e) (.-offsetTop el))
             moved? (volatile! false)
             move (fn [^js m]
                    (vreset! moved? true)
                    (at el {:x (- (.-pageX m) x0) :y (- (.-pageY m) y0)}))]
         (js/document.addEventListener "mousemove" move)
         (js/document.addEventListener "mouseup"
                                       (fn [_]
                                         (js/document.removeEventListener "mousemove" move)
                                         (when (and @moved? on-move)
                                           (on-move {:x (.-offsetLeft el) :y (.-offsetTop el)})))
                                       #js {:once true}))))))

(defn set-compact!
  "Shrink `note` to its comments, expanding on hover or focus; false restores it."
  [^js note compact?]
  (.toggle (.-classList note) "compact" (boolean compact?)))

(defn hhmm [^js d]
  (.toLocaleTimeString d js/undefined #js {:hour "numeric" :minute "2-digit"}))

(defn who-text [who created edited]
  (str who " · " (hhmm created) (when edited " · edited")))

(defn turn
  "Hiccup for one thread turn: a meta row (who · time, then `meta-extras`), an empty .text to
  fill, and a .status line."
  [{:keys [id who created edited human? comment?]} & meta-extras]
  [:div {:class ["turn" (if human? "human" "llm") (when comment? "comment")]
         :data-id (str id)}
   (into [:div {:class "meta-row meta"} [:span {:class "who"} (who-text who created edited)]]
         meta-extras)
   [:div {:class "text"}]
   [:div {:class "status"}]])

(defn sidenote-position
  "Place a note in the margin beside the selection's block (right, else left), narrowed to fit
  down to 240px; else below the selection. Rects are viewport rects; returns document coords and :width."
  [{:keys [^js sel-rect ^js block-rect doc-width view-width scroll-x scroll-y]}]
  (let [w 360 min-w 240 gap 16 edge 8
        top (+ (.-top sel-rect) scroll-y)
        right-room (- (min doc-width view-width) (.-right block-rect) gap edge)
        left-room (- (.-left block-rect) gap edge)]
    (cond
      (>= right-room min-w)
      {:x (+ (.-right block-rect) gap scroll-x) :y top :width (min w right-room)}

      (>= left-room min-w)
      (let [w (min w left-room)]
        {:x (+ scroll-x (- (.-left block-rect) gap w)) :y top :width w})

      :else
      {:x (+ scroll-x (max edge (min (.-left sel-rect) (- view-width w edge))))
       :y (+ (.-bottom sel-rect) scroll-y edge)
       :width w})))
