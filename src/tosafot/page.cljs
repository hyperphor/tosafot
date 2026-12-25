(ns tosafot.page
  "Page text index: one string over body's text nodes, mapped back to nodes. Shared by the
  content script and the exported-page viewer."
  (:require [tosafot.anchor :as anchor]
            [tosafot.ui.base :as base]))

(def ^:private skip-selector "script,style,noscript,template,textarea")

(defn text-index []
  (let [walker (js/document.createTreeWalker
                js/document.body js/NodeFilter.SHOW_TEXT
                #js {"acceptNode" (fn [^js n]
                                    (if (some-> (.-parentElement n) (.closest skip-selector))
                                      js/NodeFilter.FILTER_REJECT
                                      js/NodeFilter.FILTER_ACCEPT))})
        nodes #js [] starts #js [] parts #js [] pos (volatile! 0) where (js/Map.)]
    (loop []
      (when-let [n (.nextNode walker)]
        (.set where n (.-length nodes))
        (.push nodes n)
        (.push starts @pos)
        (.push parts (.-data n))
        (vswap! pos + (.. n -data -length))
        (recur)))
    {:nodes nodes :starts starts :where where :text (.join parts "")}))

(defn- last-index
  "Largest i with (pred (aget arr i)), assuming pred is true then false; -1 if none."
  [^js arr pred]
  (loop [lo 0 hi (dec (.-length arr)) best -1]
    (if (> lo hi)
      best
      (let [mid (quot (+ lo hi) 2)]
        (if (pred (aget arr mid)) (recur (inc mid) hi mid) (recur lo (dec mid) best))))))

(defn boundary->offset
  "Offset in the index text of a DOM boundary point."
  [{:keys [^js nodes ^js starts ^js where text]} ^js container offset]
  (if-let [i (and (= 3 (.-nodeType container)) (.get where container))]
    (+ (aget starts i) offset)
    (let [r (doto (js/document.createRange) (.setStart container offset))
          ;; nodes before the boundary point form a prefix of the array
          i (last-index nodes #(neg? (.comparePoint r % 0)))]
      (if (< (inc i) (.-length nodes)) (aget starts (inc i)) (count text)))))

(defn offsets->range [{:keys [^js nodes ^js starts]} start end]
  (let [si (max 0 (last-index starts #(<= % start)))
        ei (max 0 (last-index starts #(< % end)))]
    (doto (js/document.createRange)
      (.setStart (aget nodes si) (- start (aget starts si)))
      (.setEnd (aget nodes ei) (- end (aget starts ei))))))

(defn- whitespace? [c] (and c (re-matches #"\s" c)))

(defn range-target
  "Selector for `range`, trimmed of surrounding whitespace, or nil if it has no text."
  [idx ^js range]
  (let [text (:text idx)
        s0 (boundary->offset idx (.-startContainer range) (.-startOffset range))
        e0 (boundary->offset idx (.-endContainer range) (.-endOffset range))
        s (loop [s s0] (if (and (< s e0) (whitespace? (get text s))) (recur (inc s)) s))
        e (loop [e e0] (if (and (> e s) (whitespace? (get text (dec e)))) (recur (dec e)) e))]
    (when (< s e) (anchor/selector text s e))))

;;; Highlights (CSS Custom Highlight API; leaves page DOM untouched).
;;; "tosafot" marks open notes; "tosafot-saved" marks closed ones. The "-reply" pair marks notes
;;; a reader started on an exported page.

(def ^:private hl-styles
  {"tosafot"       "background-color: rgba(250, 200, 40, .38);"
   "tosafot-saved" "background-color: rgba(250, 200, 40, .16); text-decoration: underline dotted rgba(200, 150, 0, .9);"
   "tosafot-reply"       "background-color: rgba(40, 180, 160, .30);"
   "tosafot-reply-saved" "background-color: rgba(40, 180, 160, .12); text-decoration: underline dotted rgba(20, 130, 115, .9);"})

(defn- highlight ^js [hl-name]
  (when (exists? js/CSS.highlights)
    (or (.get js/CSS.highlights hl-name)
        (let [hl (js/Highlight.)
              style (js/document.createElement "style")]
          (.set js/CSS.highlights hl-name hl)
          ;; Marked so a page export leaves it out.
          (.setAttribute style "data-tosafot" "")
          (set! (.-textContent style) (str "::highlight(" hl-name ") { " (hl-styles hl-name) " }"))
          (.append (or js/document.head js/document.documentElement) style)
          hl))))

(defn highlight!
  "Highlight `range` as an open note's text, or a closed one's if `saved?`. `reply?` uses the
  colors of a note a reader started."
  [range & [saved? reply?]]
  (when range
    (let [base (if reply? "tosafot-reply" "tosafot")]
      (some-> (highlight (if saved? base (str base "-saved"))) (.delete range))
      (some-> (highlight (if saved? (str base "-saved") base)) (.add range)))))

(defn unhighlight! [range]
  (when range
    (doseq [n (keys hl-styles)] (some-> (highlight n) (.delete range)))))

;;; Geometry

(def ^:private block-selector
  "p,li,dd,dt,td,th,blockquote,pre,h1,h2,h3,h4,h5,h6,figcaption,section,article,main")

(defn nearest-block [^js range]
  (let [n (.-commonAncestorContainer range)
        el (if (= 1 (.-nodeType n)) n (.-parentElement n))]
    (or (.closest el block-selector) el)))

(defn range-origin
  "Document coords of the top left of `range`."
  [^js range]
  (let [r (.getBoundingClientRect range)]
    {:x (+ (.-left r) js/window.scrollX) :y (+ (.-top r) js/window.scrollY)}))

(defn caret-at [x y]
  (if (.-caretPositionFromPoint js/document)
    (when-let [p (.caretPositionFromPoint js/document x y)] [(.-offsetNode p) (.-offset p)])
    (when-let [r (.caretRangeFromPoint js/document x y)] [(.-startContainer r) (.-startOffset r)])))

;;; Placing notes

(defn- unstack
  "Move `pos` down past note elements `els` already at that spot."
  [{:keys [x y] :as pos} els]
  (let [taken (set (for [^js el els]
                     [(js/parseFloat (.. el -style -left)) (js/parseFloat (.. el -style -top))]))]
    (assoc pos :y (first (remove #(taken [(js/Math.round x) (js/Math.round %)])
                                 (iterate #(+ % 36) y))))))

(defn- default-position [range]
  (if range
    (base/sidenote-position {:sel-rect   (.getBoundingClientRect range)
                             :block-rect (.getBoundingClientRect (nearest-block range))
                             :doc-width  (.. js/document -documentElement -clientWidth)
                             :view-width js/window.innerWidth
                             :scroll-x   js/window.scrollX
                             :scroll-y   js/window.scrollY})
    ;; Orphans open near the top right of the viewport.
    {:x (+ js/window.scrollX (max 8 (- js/window.innerWidth 380)))
     :y (+ js/window.scrollY 60)}))

(defn- clamp
  "`pos` moved onto the page, so a note there can be seen and dragged."
  [{:keys [x y]}]
  {:x (max 0 (min x (- (.. js/document -documentElement -scrollWidth) 368))) :y (max 0 y)})

(defn- stale?
  "Whether a saved offset is too far from its text to mean anything. Before notes followed text
  in scrolling elements, a note dragged there could save an offset thousands of pixels long."
  [{:keys [dx dy]}]
  (or (> (js/Math.abs dx) js/window.innerWidth) (> (js/Math.abs dy) js/window.innerHeight)))

(defn note-position
  "Where to open a note on `range` (nil for an orphan): at its dragged `offset` {:dx :dy} from
  the text if it has one, else in the margin, below any of the open note elements `els` there.
  :ideal is where the note belongs before it's kept on the page; give it to `track!`."
  [range offset els]
  (let [pos (if-let [{:keys [dx dy]} (and range offset (not (stale? offset)) offset)]
              (let [o (range-origin range)] {:x (+ (:x o) dx) :y (+ (:y o) dy)})
              (unstack (default-position range) els))]
    (assoc (clamp pos) :ideal pos)))

;;; Following text in scrolling elements
;;; Notes sit in document coords, so they stay with text that moves when the window scrolls but
;;; not when an element inside the page does. On such scrolls, put each note back at its offset
;;; from its text, and hide it while its text is scrolled out of view. The offset is kept apart
;;; from where the note is drawn, which `clamp` may have moved.

;; el -> {:origin of its text, :off from it, :at where the note was last drawn}
(defonce ^:private placements (js/WeakMap.))

(defn- drawn-at [^js el]
  {:x (js/parseFloat (.. el -style -left)) :y (js/parseFloat (.. el -style -top))})

(defn- clipped?
  "Whether `range` is scrolled out of view inside an element that clips it."
  [^js range]
  (let [r (.getBoundingClientRect range)
        n (.-commonAncestorContainer range)]
    (loop [^js el (if (= 1 (.-nodeType n)) n (.-parentElement n))]
      (cond
        (or (nil? el) (identical? el js/document.body) (identical? el js/document.documentElement)) false
        (let [s (js/getComputedStyle el)]
          (and (not= "visible" (.-overflowX s) (.-overflowY s))
               (let [c (.getBoundingClientRect el)]
                 (or (<= (.-bottom r) (.-top c)) (>= (.-top r) (.-bottom c))
                     (<= (.-right r) (.-left c)) (>= (.-left r) (.-right c))))))
        true
        :else (recur (.-parentElement el))))))

(defn- show-if-in-view!
  "Hide note `el` while its text is scrolled out of view, unless it's being typed in."
  [^js el ^js range]
  (set! (.. el -style -visibility)
        (if (and (clipped? range) (not (.matches el ":focus-within"))) "hidden" "")))

(defn track!
  "Note `el` has been drawn for `range`, where it belongs at `ideal` (default: where it is)."
  [^js el ^js range & [ideal]]
  (when (and el range)
    (let [o (range-origin range) at (drawn-at el) p (or ideal at)]
      (.set placements el {:origin o :off {:x (- (:x p) (:x o)) :y (- (:y p) (:y o))} :at at})
      (show-if-in-view! el range))))

(defn- follow! [^js scroller notes]
  (doseq [[^js el ^js range] (notes)
          :when (and el range (.contains scroller (.-commonAncestorContainer range)))]
    (let [o (range-origin range)
          cur (drawn-at el)
          {:keys [origin off at]} (.get placements el)
          ;; Dragged since it was last drawn: the new spot sets its offset.
          off (if (or (nil? at) (not= cur at))
                {:x (- (:x cur) (:x (or origin o))) :y (- (:y cur) (:y (or origin o)))}
                off)
          pos (clamp {:x (+ (:x o) (:x off)) :y (+ (:y o) (:y off))})]
      (base/at el pos)
      (.set placements el {:origin o :off off :at (drawn-at el)})
      (show-if-in-view! el range))))

(defn follow-scrolls!
  "Keep open notes beside their text as elements in the page scroll. `notes` returns the open
  notes as [el range] pairs."
  [notes]
  (let [scrollers (js/Set.)]
    (js/document.addEventListener
     "scroll"
     (fn [^js e]
       (let [t (.-target e)]
         (when (and (instance? js/Element t) (not (identical? t js/document.documentElement)))
           (when (zero? (.-size scrollers))
             (js/requestAnimationFrame
              (fn []
                (.forEach scrollers #(follow! % notes))
                (.clear scrollers))))
           (.add scrollers t))))
     #js {:capture true :passive true})))
