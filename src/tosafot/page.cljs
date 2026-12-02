(ns tosafot.page
  "Page text index: one string over body's text nodes, mapped back to nodes. Shared by the
  content script and the exported-page viewer."
  (:require [tosafot.anchor :as anchor]))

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
