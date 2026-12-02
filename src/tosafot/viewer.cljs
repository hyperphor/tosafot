(ns tosafot.viewer
  "Runs inside an exported page, without the extension: reads the notes embedded in
  #tosafot-export, re-anchors them, and shows them read-only. Notes can be dragged and
  closed; clicking highlighted text reopens its note."
  (:require [tosafot.anchor :as anchor]
            [tosafot.dom :refer [h qs]]
            [tosafot.page :as page]
            [tosafot.ui.base :as base]))

;; :data is the export data; :notes maps id -> {:note :range (nil for orphans) :el (when open)}.
(defonce state (atom {:notes {}}))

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
@media (prefers-color-scheme: dark) {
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

;;; Notes

(defn- fill-turn!
  "Put message `m`'s exported HTML (or, lacking that, its text) into its turn in `el`."
  [^js el {:keys [id html text]}]
  (when-let [t (qs el (str ".turn[data-id=\"" id "\"] .text"))]
    (if html
      (do (set! (.-innerHTML t) html)
          (doseq [a (array-seq (.querySelectorAll t "a"))]
            (.setAttribute a "target" "_blank")
            (.setAttribute a "rel" "noopener noreferrer")))
      (set! (.-textContent t) (or text "")))))

(defn- note-el
  "A read-only sidenote for exported note `n` at `pos`."
  [{:keys [target thread compact?]} pos on-close]
  (let [el (h [:div {:class "sd note static"}
               [:div {:class "note-head"}
                (base/home-link (base/logo 14) [:span {:class "title"} "Tosafot"])
                [:button {:class "close" :title "Close" :on-click on-close} "×"]]
               [:div {:class "note-body"}
                [:div {:class "quote"} (base/short-quote (get-in target [:quote :exact] "") 200)]
                (into [:div {:class "thread"}]
                      (for [{:keys [id who kind author created edited]} thread]
                        (base/turn {:id id :who who :created (js/Date. created) :edited edited
                                    :human? (= "human" (:type author)) :comment? (= "comment" kind)})))]])]
    (doseq [m thread] (fill-turn! el m))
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
            el (note-el note pos #(close-note! id))]
        (page/highlight! range)
        (.append (root) el)
        (base/clamp-x! el)
        (swap! state assoc-in [:notes id :el] el)))))

(defn- close-note! [id]
  (when-let [{:keys [range el]} (get-in @state [:notes id])]
    (some-> el .remove)
    (swap! state update-in [:notes id] dissoc :el)
    (page/highlight! range true)))

(defn- set-all! [open?]
  (doseq [[id {:keys [range]}] (:notes @state) :when range]
    (if open? (open-note! id) (close-note! id))))

;;; Header card

(defn- date-text [s]
  (when s
    (.toLocaleDateString (js/Date. s) js/undefined #js {:year "numeric" :month "long" :day "numeric"})))

(defn- card []
  (let [{:export/keys [author created source tool]} (:data @state)
        notes (:notes @state)
        orphans (for [n (notes-data) :when (nil? (get-in notes [(:id n) :range]))] n)
        placed (- (count notes) (count orphans))
        el (atom nil)
        toggle (atom nil)
        shown? #(some :el (vals (:notes @state)))
        sync! #(set! (.-textContent @toggle) (if (shown?) "Hide notes" "Show notes"))
        home [:a {:href (or (:url tool) base/home-url) :target "_blank" :rel "noopener"} "Tosafot"]]
    (reset! toggle (h [:button {:on-click #(do (set-all! (not (shown?))) (sync!))}]))
    (sync!)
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
                (when (pos? placed)
                  [:div {:class "actions"} @toggle])
                (when (seq orphans)
                  [:ul {:class "orphan-list"}
                   [:li {:class "label"}
                    (str (count orphans) " note" (when (> (count orphans) 1) "s")
                         " couldn't be placed on the page:")]
                   (for [{:keys [id target]} orphans]
                     [:li {:on-click #(open-note! id)}
                      [:div {:class "quote"} (base/short-quote (get-in target [:quote :exact] "") 100)]])])]))
    ;; Closing or reopening a note by hand keeps the toggle's label right.
    (add-watch state ::toggle (fn [_ _ _ _] (sync!)))
    @el))

;;; Events

(defn- on-click
  "Clicking a note's highlighted text opens it."
  [^js e]
  (when (and (not (some #{(:host @state)} (.composedPath e)))
             (.-isCollapsed (js/window.getSelection)))
    (when-let [[node off] (page/caret-at (.-clientX e) (.-clientY e))]
      (when-let [id (->> (:notes @state)
                         (filter (fn [[_ {:keys [^js range]}]]
                                   (and range (try (.isPointInRange range node off) (catch :default _ false)))))
                         (sort-by (fn [[_ {:keys [^js range]}]] (count (.toString range))))
                         ffirst)]
        (open-note! id)))))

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
    (swap! state assoc :data data)
    (anchor-notes!)
    (doseq [{:keys [id hidden?]} (notes-data)
            :let [{:keys [range]} (get-in @state [:notes id])]
            :when range]
      (if hidden? (page/highlight! range true) (open-note! id)))
    (.append (root) (card))
    (js/document.addEventListener "click" on-click)))

(defn init []
  (when-not (.-__tosafotViewer js/window)
    (set! (.-__tosafotViewer js/window) true)
    ;; Wait for images so notes are placed against the final layout.
    (if (= "complete" js/document.readyState)
      (start!)
      (js/window.addEventListener "load" start! #js {:once true}))))
