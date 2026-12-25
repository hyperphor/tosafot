(ns tosafot.viewer
  "Runs inside an exported page, without the extension: reads the notes embedded in
  #tosafot-export, re-anchors them, and shows them. Notes can be dragged and closed; clicking
  highlighted text reopens its note. Readers can reply to a note or select text to start one,
  then save a copy of the page with their replies to send back."
  (:require [clojure.string :as str]
            [tosafot.anchor :as anchor]
            [tosafot.dom :refer [h qs]]
            [tosafot.export :as export]
            [tosafot.page :as page]
            [tosafot.snapshot :as snapshot]
            [tosafot.ui.base :as base]))

;; :data is the export data, with any replies added here; :notes maps
;; id -> {:note :range (nil for orphans) :el (when open)}. A note started here is in :notes
;; before its first reply, and in :data after. :dirty? is set by replies not yet saved;
;; :reader is the reader's name; :bubble is the Comment button over a selection.
(defonce state (atom {:notes {}}))

(def ^:private name-key "tosafot-viewer/name")

(def ^:private styles "
.card { position: fixed; top: 16px; right: 16px; width: 290px; padding: 8px 10px 9px; font-size: 12px; }
.card-head { display: flex; align-items: flex-start; gap: 7px; }
.card-head .by { flex: 1; line-height: 1.35; }
.card-head .by a { color: #4b3cad; background: #ece7ff; padding: 0 4px; border-radius: 4px;
                   font-weight: 600; text-decoration: none; }
.card-head .by a:hover { text-decoration: underline; }
.card-head button.close { padding: 0 4px; border: none; background: none; font-size: 14px; color: #777; }
.card .meta { color: #888; margin: 4px 0 0 23px; }
.card .meta a { color: inherit; }
.card .actions { margin: 7px 0 0 23px; }
.card .orphan-list { margin: 8px 0 0; padding: 6px 0 0; border-top: 1px solid #eee; list-style: none; }
.card .orphan-list li.label { color: #888; padding: 0 0 3px; cursor: default; background: none; }
.card .orphan-list li { padding: 4px 6px; border-radius: 5px; cursor: pointer; }
.card .orphan-list li:not(.label):hover { background: #f3f0ff; }
.card .orphan-list .quote { margin: 0; }
.card .replies { margin: 3px 0 0 23px; }
.card .hint { color: #888; margin: 6px 0 0 23px; }
.card .actions { flex-wrap: wrap; }
.card .saved { color: #2a7; }
.text.plain { white-space: pre-wrap; }
.turn[data-p] .who { color: var(--pc); font-weight: 600; }
.turn.comment[data-p] .text { background: var(--pb); border-left-color: var(--pc); }
.note.reply .quote { border-left-color: #28b4a0; }
.turn .del-turn { padding: 0 3px; border: none; background: none; font-size: 11px; color: #999; }
.turn .del-turn:hover { color: #c0392b; background: none; text-decoration: underline; }
.composer .actions { justify-content: flex-end; }
/* The reply box stays one line until it's used. */
.static .composer { padding: 6px 8px; }
.static .composer textarea { min-height: 0; height: 2.2em; resize: none;
                             border-color: #b9a8f0; background: #f3efff; }
.static .composer textarea:focus { background: #fff; }
.static .composer textarea::placeholder { color: #5a4abb; opacity: 1; font-weight: 600; }
.static .composer:is(:focus-within, :has(textarea:not(:placeholder-shown))) textarea { height: auto; min-height: 3.2em; resize: vertical; }
.static .composer:not(:focus-within):has(textarea:placeholder-shown) .actions { display: none; }
.bubble { cursor: pointer; }
@media (prefers-color-scheme: dark) {
  /* After the light rules above, so these win. */
  .turn[data-p] .who { color: var(--pcd); }
  .static .composer textarea { border-color: #8a7ad8; background: #3b3360; }
  .static .composer textarea:focus { background: #2c2c30; }
  .static .composer textarea::placeholder { color: #e4deff; }
  .card-head .by a { color: #e4deff; background: #4a3f86; }
  .card .orphan-list { border-color: #3a3a3e; }
  .card .orphan-list li:not(.label):hover { background: #34343a; }
}
")

(defn- notes-data [] (get-in @state [:data :export/notes]))

;;; Shadow host

(defn- root ^js []
  (or (:root @state)
      (let [host (js/document.createElement "tosafot-host")
            root (.attachShadow host #js {:mode "open"})
            style (js/document.createElement "style")]
        (set! (.. host -style -cssText)
              "all: initial; position: absolute; top: 0; left: 0; width: 0; height: 0; z-index: 2147483647;")
        (set! (.-textContent style) (str base/styles styles))
        (.append root style)
        (.append js/document.documentElement host)
        (swap! state assoc :host host :root root)
        root)))

;;; Readers

(defn- reader [] (:reader @state))

(defn- ask-name!
  "The reader's name, asking for it the first time. Nil if they decline."
  []
  (or (reader)
      (let [n (some-> (js/window.prompt "Your name, shown with your replies:") str/trim not-empty)]
        (when n
          (try (js/localStorage.setItem name-key n) (catch :default _ nil))
          (swap! state assoc :reader n))
        n)))

(def ^:private palette
  "Turn colors for people other than the annotator: [name, name in dark mode, comment background]."
  [["#13806f" "#4fd8c2" "rgba(40,180,160,.16)"] ["#2f62c4" "#8ab0ff" "rgba(60,120,230,.16)"]
   ["#b03a72" "#f490c0" "rgba(220,70,140,.15)"] ["#7a6a12" "#e6cf5c" "rgba(200,170,20,.18)"]])

(defn- person-colors
  "Colors for messages by `name`, or nil for the annotator (and models)."
  [name]
  (let [i (.indexOf (to-array (export/contributors (:data @state))) name)]
    (when-not (neg? i) (palette (mod i (count palette))))))

;;; Notes

(defn- fill-turn!
  "Put message `m`'s exported HTML (or, lacking that, its text) into its turn in `el`."
  [^js el {:keys [id html text]}]
  (when-let [^js t (qs el (str ".turn[data-id=\"" id "\"] .text"))]
    (if html
      (do (set! (.-innerHTML t) html)
          (doseq [a (array-seq (.querySelectorAll t "a"))]
            (.setAttribute a "target" "_blank")
            (.setAttribute a "rel" "noopener noreferrer")))
      (do (.add (.-classList t) "plain")
          (set! (.-textContent t) (or text ""))))))

(defn- who-label
  "Who wrote `m`, as its turn shows it: people by name once others have replied."
  [{:keys [who] :as m}]
  (or (when (seq (export/contributors (:data @state))) (export/author-name m))
      who))

(declare delete-reply!)

(defn- turn-el
  "Element for message `m` in note `id`, filled in."
  [id {:keys [author kind created edited reply?] mid :id :as m}]
  (let [mine? (and reply? (some? (reader)) (= (reader) (:name author)))
        el (h (base/turn {:id mid :who (who-label m) :created (js/Date. created) :edited edited
                          :human? (= "human" (:type author)) :comment? (= "comment" kind)}
                         (when mine?
                           [:button {:class "del-turn" :title "Delete this reply"
                                     :on-click #(delete-reply! id mid)}
                            "delete"])))]
    (when-let [[c cd b] (some-> (export/author-name m) person-colors)]
      (.setAttribute el "data-p" "")
      (.setProperty (.-style el) "--pc" c)
      (.setProperty (.-style el) "--pcd" cd)
      (.setProperty (.-style el) "--pb" b))
    (fill-turn! el m)
    el))

(defn- isolate-keys!
  "Keep page hotkeys from firing while typing in `el`."
  [^js el]
  (doseq [t ["keydown" "keyup" "keypress"]]
    (.addEventListener el t #(.stopPropagation %))))

(declare reply!)

(defn- composer
  "Reply box for note `id`: Enter (or Reply) adds the text as a comment; Shift+Enter is a newline."
  [id]
  (let [ta (h [:textarea {:placeholder "Reply…" :rows 1}])
        send #(let [t (str/trim (.-value ta))]
                (when (and (seq t) (reply! id t))
                  (set! (.-value ta) "")))
        el (h [:div {:class "composer"}
               ta
               [:div {:class "actions"}
                [:button {:class "primary reply" :on-click send} "Reply"]]])]
    (isolate-keys! el)
    (.addEventListener ta "keydown"
                       (fn [^js e]
                         (when (and (= "Enter" (.-key e)) (not (.-shiftKey e)))
                           (.preventDefault e)
                           (send))))
    el))

(defn- note-el
  "A sidenote for note `n` (`id`) at `pos`."
  [id {:keys [target thread compact? reply?]} pos on-close]
  (let [el (h [:div {:class ["sd note static" (when reply? "reply")]}
               [:div {:class "note-head"}
                (base/home-link (base/logo 14) [:span {:class "title"} "Tosafot"])
                [:button {:class "close" :title "Close" :on-click on-close} "×"]]
               [:div {:class "note-body"}
                [:div {:class "quote"} (base/short-quote (get-in target [:quote :exact] "") 200)]
                [:div {:class "thread"} (for [m thread] (turn-el id m))]]
               (composer id)])]
    (when-let [w (:width pos)] (.setProperty (.-style el) "--w" (base/px w)))
    (when compact? (base/set-compact! el true))
    ;; Pressing anywhere in a compact note keeps it expanded.
    (.addEventListener el "mousedown" #(base/set-compact! el false))
    (base/draggable! el (qs el ".note-head") nil)
    (base/at el pos)))

(declare close-note!)

(defn- open-note! [id]
  (when-let [{:keys [note range el]} (get-in @state [:notes id])]
    (if el
      (.append (root) el)
      (let [pos (page/note-position range (:offset note)
                                    (keep :el (vals (:notes @state))))
            el (note-el id note pos #(close-note! id))]
        (page/highlight! range false (:reply? note))
        (.append (root) el)
        (base/clamp-x! el)
        (page/track! el range (:ideal pos))
        (swap! state assoc-in [:notes id :el] el)))))

(defn- empty-note? [id] (empty? (get-in @state [:notes id :note :thread])))

(defn- close-note!
  "Close note `id`, leaving its text highlighted; a note started here with nothing in it goes."
  [id]
  (when-let [{:keys [range el note]} (get-in @state [:notes id])]
    (some-> el .remove)
    (if (empty-note? id)
      (do (page/unhighlight! range)
          (swap! state update :notes dissoc id))
      (do (swap! state update-in [:notes id] dissoc :el)
          (page/highlight! range true (:reply? note))))))

(defn- set-all! [open?]
  (doseq [[id {:keys [range]}] (:notes @state) :when range]
    (if open? (open-note! id) (close-note! id))))

(defn- mark-dirty! [] (swap! state assoc :dirty? true :saved nil))

(defn- refresh-turns!
  "Rebuild the turns of every open note: names and colors depend on who has replied."
  []
  (doseq [[id {:keys [el note]}] (:notes @state) :when el]
    (let [^js t (qs el ".thread")]
      (set! (.-textContent t) "")
      (doseq [m (:thread note)] (.append t (turn-el id m))))))

(defn- reply!
  "Add `text` as the reader's comment in note `id`. Returns truthy if it was added."
  [id text]
  (when-let [name (ask-name!)]
    (let [{:keys [note el]} (get-in @state [:notes id])
          m (export/reply-message {:id (str (random-uuid)) :reader name :text text
                                   :created (.toISOString (js/Date.))})
          before (export/contributors (:data @state))]
      (swap! state (fn [s]
                     (-> s
                         (update :data export/add-reply (dissoc note :thread) m)
                         (update-in [:notes id :note :thread] (fnil conj []) m))))
      (mark-dirty!)
      (if (= before (export/contributors (:data @state)))
        (some-> el (qs ".thread") (.append (turn-el id m)))
        (refresh-turns!))
      (some-> el (qs ".note-body") (#(set! (.-scrollTop %) (.-scrollHeight %))))
      true)))

(defn- delete-reply! [id mid]
  (swap! state (fn [s]
                 (-> s
                     (update :data export/remove-reply id mid)
                     (update-in [:notes id :note :thread]
                                (fn [t] (filterv #(not= mid (:id %)) t))))))
  (mark-dirty!)
  (some-> (get-in @state [:notes id :el])
          (qs (str ".turn[data-id=\"" mid "\"]"))
          .remove)
  (when (and (empty-note? id) (get-in @state [:notes id :note :reply?]))
    (close-note! id))
  (refresh-turns!))

;;; Starting a note on selected text

(defn- close-bubble! []
  (some-> (:bubble @state) .remove)
  (swap! state dissoc :bubble))

(defn- start-note!
  "Open an empty note, started by the reader, on `range` with selector `target`."
  [range target]
  (close-bubble!)
  (let [id (str (random-uuid))]
    (swap! state assoc-in [:notes id]
           {:range range
            :note {:id id :target target :created (.toISOString (js/Date.)) :reply? true :thread []}})
    (open-note! id)
    (some-> (get-in @state [:notes id :el]) (qs "textarea") .focus)
    (.removeAllRanges (js/window.getSelection))))

(defn- show-bubble!
  "A Comment button below the end of the selected text."
  [^js range target]
  (close-bubble!)
  (let [rects (.getClientRects range)
        r (if (pos? (.-length rects)) (aget rects (dec (.-length rects))) (.getBoundingClientRect range))
        el (h [:div {:class "sd toolbar bubble" :title "Comment on this"
                     :on-mousedown #(.preventDefault %)
                     :on-click #(start-note! range target)}
               [:span {:class "ic"} (base/logo 16)]
               [:span {:class "item"} "Comment"]])]
    (.append (root) el)
    (base/at el {:x (+ (.-right r) js/window.scrollX) :y (+ (.-bottom r) js/window.scrollY 4)})
    (base/clamp-x! el)
    (swap! state assoc :bubble el)))

;;; Header card

(defn- date-text [s]
  (when s
    (.toLocaleDateString (js/Date. s) js/undefined #js {:year "numeric" :month "long" :day "numeric"})))

(defn- save!
  "Download this page again with the replies added here."
  []
  (let [{:keys [data]} @state]
    (snapshot/download! (export/reply-filename (or (get-in data [:export/source :title]) js/document.title)
                                               (reader))
                        (snapshot/resaved-html data))
    (swap! state assoc :dirty? false :saved true)))

(defn- card []
  (let [{:export/keys [author created source tool]} (:data @state)
        notes (:notes @state)
        orphans (for [n (notes-data) :when (nil? (get-in notes [(:id n) :range]))] n)
        el (atom nil)
        toggle (h [:button {:class "toggle"}])
        save (h [:button {:class "primary save" :title "Download a copy of this page with your replies, to send back"
                          :on-click save!}
                 "Save with replies"])
        saved (h [:span {:class "saved"} "Saved. Send the downloaded file back."])
        replies (h [:div {:class "replies"}])
        shown? #(some :el (vals (:notes @state)))
        sync! (fn []
                (let [{:keys [dirty?] :as s} @state
                      names (export/contributors (:data s))]
                  (set! (.-textContent toggle) (if (shown?) "Hide notes" "Show notes"))
                  (set! (.. toggle -style -display) (if (some :range (vals (:notes s))) "" "none"))
                  (set! (.. save -style -display) (if dirty? "" "none"))
                  (set! (.. saved -style -display) (if (:saved s) "" "none"))
                  (set! (.-textContent replies) (when (seq names) (str "Replies from " (str/join ", " names))))))
        home [:a {:href (or (:url tool) base/home-url) :target "_blank" :rel "noopener"} "Tosafot"]]
    (.addEventListener toggle "click" #(set-all! (not (shown?))))
    (reset! el
            (h [:div {:class "sd card"}
                [:div {:class "card-head"}
                 (base/logo 16)
                 [:div {:class "by"}
                  (if author
                    (list "Annotated by " [:b author] " with " home)
                    (list "Annotated with " home))]
                 [:button {:class "close" :title "Close" :on-click #(.remove @el)} "×"]]
                [:div {:class "meta"}
                 (date-text created)
                 (when (:url source)
                   (list (when created " · ")
                         [:a {:href (:url source) :target "_blank" :rel "noopener"
                              :title (or (:title source) (:url source))}
                          "original page"]))]
                replies
                [:div {:class "hint"} "Reply in a note, or select text to comment on it."]
                [:div {:class "actions"} toggle save saved]
                (when (seq orphans)
                  [:ul {:class "orphan-list"}
                   [:li {:class "label"}
                    (str (count orphans) " note" (when (> (count orphans) 1) "s")
                         " couldn't be placed on the page:")]
                   (for [{:keys [id target]} orphans]
                     [:li {:on-click #(open-note! id)}
                      [:div {:class "quote"} (base/short-quote (get-in target [:quote :exact] "") 100)]])])]))
    (sync!)
    ;; Notes opened or closed by hand, replies, and saves keep the card current.
    (add-watch state ::card (fn [_ _ _ _] (sync!)))
    @el))

;;; Events

(defn- from-host? [^js e]
  (some #{(:host @state)} (.composedPath e)))

(defn- on-click
  "Clicking a note's highlighted text opens it."
  [^js e]
  (when (and (not (from-host? e))
             (.-isCollapsed (js/window.getSelection)))
    (when-let [[node off] (page/caret-at (.-clientX e) (.-clientY e))]
      (when-let [id (->> (:notes @state)
                         (filter (fn [[_ {:keys [^js range]}]]
                                   (and range (try (.isPointInRange range node off) (catch :default _ false)))))
                         (sort-by (fn [[_ {:keys [^js range]}]] (count (.toString range))))
                         ffirst)]
        (open-note! id)))))

(defn- dismiss-empty!
  "Close notes started here that were never written in."
  []
  (doseq [[id {:keys [el]}] (:notes @state) :when (and el (empty-note? id))]
    (close-note! id)))

(defn- on-mousedown [e]
  (when-not (from-host? e)
    (close-bubble!)
    (dismiss-empty!)))

(defn- on-mouseup
  "Selecting page text offers a Comment button."
  [e]
  (when-not (from-host? e)
    ;; Let the selection settle after the click.
    (js/setTimeout
     (fn []
       (let [sel (js/window.getSelection)]
         (when (and sel (pos? (.-rangeCount sel)) (not (.-isCollapsed sel)))
           (let [range (.cloneRange (.getRangeAt sel 0))]
             (when-not (.contains (:host @state) (.-commonAncestorContainer range))
               (when-let [target (page/range-target (page/text-index) range)]
                 (show-bubble! range target)))))))
     10)))

(defn- on-keydown [^js e]
  (when (= "Escape" (.-key e))
    (close-bubble!)
    (dismiss-empty!)))

(defn- on-beforeunload
  "Warn before leaving with replies that haven't been saved."
  [^js e]
  (when (:dirty? @state)
    (.preventDefault e)
    (set! (.-returnValue e) "")))

;;; Startup

(defn- read-data []
  (when-let [el (js/document.getElementById "tosafot-export")]
    (try (js->clj (js/JSON.parse (.-textContent el)) :keywordize-keys true)
         (catch :default e (js/console.error "Tosafot: couldn't read the exported notes" e)))))

(defn- anchor-notes! []
  (let [idx (page/text-index)]
    (doseq [{:keys [id target] :as n} (notes-data)
            :let [[s e] (anchor/locate (:text idx) target)]]
      (swap! state assoc-in [:notes id]
             {:note n :range (when s (page/offsets->range idx s e))}))))

(defn- start! []
  (when-let [data (read-data)]
    (swap! state assoc :data data
           :reader (try (some-> (js/localStorage.getItem name-key) not-empty) (catch :default _ nil)))
    (anchor-notes!)
    (doseq [{:keys [id hidden? reply?]} (notes-data)
            :let [{:keys [range]} (get-in @state [:notes id])]
            :when range]
      (if hidden? (page/highlight! range true reply?) (open-note! id)))
    (.append (root) (card))
    (js/document.addEventListener "mousedown" on-mousedown true)
    (js/document.addEventListener "mouseup" on-mouseup)
    (js/document.addEventListener "click" on-click)
    (js/document.addEventListener "keydown" on-keydown true)
    (js/window.addEventListener "beforeunload" on-beforeunload)
    (page/follow-scrolls! #(for [{:keys [el range]} (vals (:notes @state)) :when el] [el range]))))

(defn init []
  (when-not (.-__tosafotViewer js/window)
    (set! (.-__tosafotViewer js/window) true)
    ;; Wait for images so notes are placed against the final layout.
    (if (= "complete" js/document.readyState)
      (start!)
      (js/window.addEventListener "load" start! #js {:once true}))))
