(ns tosafot.page
  "Page text index: one string over body's text nodes, mapped back to nodes. Shared by the
  content script and the exported-page viewer."
  (:require [clojure.string :as str]
            [tosafot.anchor :as anchor]
            [tosafot.core :as core]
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

;;; Permalinks: a note made on a listing page (a blog's home, say) belongs to the post it's in.

(def ^:private post-selector "article, .post, .entry, .h-entry, [itemtype*=BlogPosting]")

(defn permalink
  "URL of the post around `range`, if it's another page on this site: the link in the post's
  first heading, or with no heading, its bookmark link."
  [^js range]
  (let [n (.-commonAncestorContainer range)
        el (if (= 1 (.-nodeType n)) n (.-parentElement n))
        here (core/normalize-url js/location.href)]
    (when-let [post (some-> el (.closest post-selector))]
      (let [heading (.querySelector post "h1, h2, h3, .entry-title, .post-title")
            ^js a (if heading
                    (.querySelector heading "a[href]")
                    (.querySelector post "a[rel~=bookmark][href]"))
            u (some-> a .-href core/normalize-url)]
        (when (and u (str/starts-with? u (str js/location.origin "/")) (not= u here))
          u)))))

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

(defn note-position
  "Where to open a note on `range` (nil for an orphan): at its dragged `offset` {:dx :dy} from
  the text if it has one, else in the margin, below any of the open note elements `els` there."
  [range offset els]
  (if-let [{:keys [dx dy]} (and range offset)]
    (let [o (range-origin range)
          max-x (- (.. js/document -documentElement -scrollWidth) 368)]
      {:x (max 0 (min (+ (:x o) dx) max-x)) :y (max 0 (+ (:y o) dy))})
    (unstack (default-position range) els)))
