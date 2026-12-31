(ns tosafot.ext.content
  "Content script: selection capture, toolbar, sidenotes, and saved notes on revisit."
  (:require [clojure.string :as str]
            [hyperphor.tunamelt.codec :as codec]
            [tosafot.anchor :as anchor]
            [tosafot.config :as config]
            [tosafot.core :as core]
            [tosafot.export :as export]
            [tosafot.page :as page]
            [tosafot.snapshot :as page-file]
            [tosafot.ui :as ui]
            [tosafot.ui.base :as base]))

;; :host/:root are the shadow host and root; :bubble is the transient selection toolbar.
;; :notes maps id -> {:annotation :range (nil for orphans) :el (when open) :port :streaming}.
;; A note is saved once it has a message; empty ones exist only while open.
(defonce state (atom {:notes {} :show-bubble? true :open-notes? true :actions core/builtin-actions}))

;;; LLM context around a range

(defn- context-block
  "`block` widened while its text stays small."
  [^js block]
  (loop [el block]
    (let [p (.-parentElement el)]
      (if (and p (not= p js/document.documentElement) (< (count (.-textContent p)) 6000))
        (recur p)
        el))))

(defn- range-context
  "Text before and after `range` within its widened block."
  [^js range]
  (let [ctx (context-block (page/nearest-block range))]
    {:before (.toString (doto (js/document.createRange)
                          (.selectNodeContents ctx)
                          (.setEnd (.-startContainer range) (.-startOffset range))))
     :after  (.toString (doto (js/document.createRange)
                          (.selectNodeContents ctx)
                          (.setStart (.-endContainer range) (.-endOffset range))))}))

(defn- in-host? [^js node]
  (when-let [host (:host @state)] (.contains host node)))

(defn- snapshot
  "Capture the current selection as {:range :target :text}, or nil."
  []
  (let [sel (js/window.getSelection)]
    (when (and sel (pos? (.-rangeCount sel)) (not (.-isCollapsed sel)))
      (let [range (.cloneRange (.getRangeAt sel 0))]
        (when-not (in-host? (.-commonAncestorContainer range))
          (when-let [target (page/range-target (page/text-index) range)]
            {:range range :target target :text (get-in target [:quote :exact])}))))))

(defn- end-pos
  "Document coords just below the end of `range`."
  [^js range]
  (let [rects (.getClientRects range)
        r (if (pos? (.-length rects)) (aget rects (dec (.-length rects))) (.getBoundingClientRect range))]
    {:x (+ (.-right r) js/window.scrollX)
     :y (+ (.-bottom r) js/window.scrollY 4)}))

;;; Shadow host

(defn- root ^js []
  (or (:root @state)
      (let [host (js/document.createElement "tosafot-host")
            root (.attachShadow host #js {:mode "open"})
            style (js/document.createElement "style")]
        (set! (.. host -style -cssText)
              "all: initial; position: absolute; top: 0; left: 0; width: 0; height: 0; z-index: 2147483647;")
        (set! (.-textContent style) base/styles)
        (.append root style)
        (.append js/document.documentElement host)
        (swap! state assoc :host host :root root)
        root)))

(defn- remove-key! [k]
  (some-> (get @state k) .remove)
  (swap! state dissoc k))

(defn- close-toolbar! [] (remove-key! :bubble))

;;; Storage (via the service worker)

(defn- send!
  "Promise of the service worker's reply :value to a storage message."
  [m]
  (-> (js/chrome.runtime.sendMessage (clj->js (codec/jsonable m)))
      (.then (fn [^js r]
               (if (and r (.-ok r))
                 (.-value r)
                 (throw (doto (js/Error. (if r (.-error r) "No reply"))
                          (aset "code" (some-> r .-code)))))))))

(defn- note [id] (get-in @state [:notes id]))
(defn- saved? [id] (get-in (note id) [:annotation :annotation/saved?]))

(defn- persist! [id]
  (when (saved? id)
    (-> (send! {:type "ann/put" :annotation (:annotation (note id))})
        (.catch #(js/console.error "Tosafot: saving note failed" %)))))

;;; Orphans: saved notes whose text wasn't found on the page

(declare open-note! reopen! delete! move! find-page!)

(defn- here [] (core/normalize-url js/location.href))

(defn- orphan-items []
  (->> (vals (:notes @state))
       (filter #(and (nil? (:range %)) (get-in % [:annotation :annotation/saved?])))
       (sort-by #(some-> (get-in % [:annotation :annotation/created]) inst-ms))
       (mapv (fn [{:keys [annotation suggestions status]}]
               {:annotation  annotation
                :status      status
                ;; The post the note was made in, then pages found by Find its page.
                :suggestions (distinct (concat (when-let [p (:annotation/permalink annotation)]
                                                 [{:url p}])
                                               suggestions))}))))

(defn- render-orphans!
  "Show the orphan panel; rebuilt only when what it shows changes, keeping it open if it was."
  []
  (let [items (orphan-items)
        k (mapv (juxt (comp :annotation/id :annotation) :suggestions :status) items)]
    (when (not= k (:orphans-key @state))
      (let [open? (some-> (:orphans-el @state) ui/orphans-open?)]
        (remove-key! :orphans-el)
        (swap! state assoc :orphans-key k)
        (when (and (seq items) (not (:orphans-dismissed? @state)))
          (let [el (ui/orphan-panel items {:open?      open?
                                           :on-open    #(reopen! %)
                                           :on-delete  #(delete! %)
                                           :on-move    #(move! %1 %2 %3)
                                           :on-find    #(find-page! %)
                                           :on-dismiss #(do (swap! state assoc :orphans-dismissed? true)
                                                            (remove-key! :orphans-el))})]
            (.append (root) el)
            (swap! state assoc :orphans-el el)))))))

(defn- set-orphan! [id & kvs]
  (apply swap! state update-in [:notes id] assoc kvs)
  (render-orphans!))

(defn- linked-pages
  "Up to `n` distinct same-site pages this one links to, other than itself."
  [n]
  (->> (array-seq (.querySelectorAll js/document "a[href]"))
       (map #(core/normalize-url (.-href ^js %)))
       (filter #(str/starts-with? % (str js/location.origin "/")))
       (remove #{(here)})
       distinct
       (take n)))

(defn- fetch-page
  "Promise of {:url :title :text} for `url`, or nil if it can't be read."
  [url]
  (-> (js/fetch url #js {:credentials "omit"})
      (.then #(if (.-ok %) (.text %) ""))
      (.then (fn [html]
               (let [doc (.parseFromString (js/DOMParser.) html "text/html")]
                 (doseq [^js el (array-seq (.querySelectorAll doc "script,style,noscript,template"))]
                   (.remove el))
                 {:url url :title (.-title doc) :text (some-> (.-body doc) .-textContent)})))
      (.catch (constantly nil))))

(defn- find-page!
  "Look for orphan `id`'s quote on the pages this one links to, a few at a time; offer matches."
  [id]
  (let [ann (:annotation (note id))
        urls (linked-pages 40)]
    (set-orphan! id :status (str "Looking at " (count urls) " linked pages…"))
    (-> (reduce (fn [p batch]
                  (.then p (fn [found]
                             (if (seq found)
                               found
                               (.then (js/Promise.all (clj->js (map fetch-page batch)))
                                      (fn [pages]
                                        (vec (for [pg (array-seq pages)
                                                   :when (and pg (core/quote-in? ann (:text pg)))]
                                               (select-keys pg [:url :title])))))))))
                (js/Promise.resolve [])
                (partition-all 6 urls))
        (.then (fn [found]
                 (when (note id)
                   (set-orphan! id :suggestions found
                                :status (when (empty? found)
                                          (str "Its text isn't on any of the " (count urls) " pages linked from here.")))))))))

;;; Notes

(defn- update-ann! [id f & args] (apply swap! state update-in [:notes id :annotation] f args))

(defn- msg-text [id mid]
  (some #(when (= mid (:msg/id %)) (:msg/text %)) (get-in (note id) [:annotation :annotation/thread])))

(defn- schedule-render!
  "Re-render a streaming message at most once per frame."
  [id mid]
  (when-not (:render-pending? (note id))
    (swap! state assoc-in [:notes id :render-pending?] true)
    (js/requestAnimationFrame
     (fn []
       (swap! state assoc-in [:notes id :render-pending?] false)
       (when-let [el (:el (note id))]
         (ui/set-turn-text! el (str mid) (msg-text id mid)))))))

(defn- end-stream!
  "Finish streaming message `mid` with `status`, showing `text` under it."
  [id mid status text & {:keys [error? action]}]
  (when-let [{:keys [el port]} (note id)]
    (some-> port .disconnect)
    (swap! state update-in [:notes id] dissoc :port :streaming)
    (update-ann! id core/update-message mid assoc :msg/status status)
    (when el
      (ui/set-turn-text! el (str mid) (msg-text id mid))
      (ui/set-turn-status! el (str mid) text :error? error? :action action)
      (ui/set-busy! el false))
    (persist! id)))

(defn- on-port-message [id mid msg]
  (let [{:keys [type provider model text stop-reason message needs-config]}
        (js->clj msg :keywordize-keys true)
        {:keys [el streaming]} (note id)]
    (when (and el (= mid streaming))
      (case type
        "meta"  (do (update-ann! id core/update-message mid assoc
                                 :msg/author {:type :llm :provider provider :model model})
                    (ui/set-turn-who! el (str mid) model))
        "delta" (do (when (= "" (msg-text id mid))
                      (ui/set-turn-status! el (str mid) nil))
                    (update-ann! id core/update-message mid update :msg/text str text)
                    (schedule-render! id mid))
        "done"  (case stop-reason
                  "refusal"    (end-stream! id mid :refused "The model declined to answer.")
                  "max_tokens" (end-stream! id mid :done "(Answer cut off at the token limit.)")
                  (end-stream! id mid :done nil))
        "error" (end-stream! id mid :error message :error? true
                             :action (when needs-config
                                       ["Open settings"
                                        #(js/chrome.runtime.sendMessage #js {:type "open-options"})]))
        nil))))

(defn- add-turn!
  "Add `msg` to note `id`, saving the note if it's new. Callers persist."
  [id msg]
  (update-ann! id core/add-message msg)
  (update-ann! id assoc :annotation/saved? true)
  (when-let [el (:el (note id))]
    (ui/append-turn! el msg)
    (ui/set-saved! el true)))

(defn- open-options! [] (js/chrome.runtime.sendMessage #js {:type "open-options"}))

(defn- export!
  "Write the note into the notebook's latest note, and save it."
  [id]
  (let [el (:el (note id))]
    (-> (send! {:type "pkg/export" :annotation (:annotation (note id))})
        (.then (fn [file]
                 (update-ann! id assoc :annotation/pkg-file file)
                 (persist! id)
                 (some-> el (ui/note-message! (str "Added to " file)))))
        (.catch (fn [^js e]
                  (some-> el (ui/note-message! (.-message e) :error? true
                                               :action ["Open settings" open-options!])))))))

(defn- export-pkg-page!
  "Write every saved note on this page to the page's own notebook page; report on note `id`."
  [id]
  (let [el (:el (note id))
        anns (keep #(when (get-in % [:annotation :annotation/saved?]) (:annotation %))
                   (vals (:notes @state)))]
    ;; Title from the oldest note, so a page whose title drifts keeps one notebook page.
    (-> (send! {:type "pkg/export-page" :annotations anns
                :title (or (:annotation/title (first (sort-by #(some-> (:annotation/created %) inst-ms) anns)))
                           js/document.title)
                :url (core/normalize-url js/location.href)})
        (.then (fn [page]
                 (some-> el (ui/note-message! (str "Put " (count anns) " note"
                                                   (when (not= 1 (count anns)) "s") " on " page)))))
        (.catch (fn [^js e]
                  (some-> el (ui/note-message! (.-message e) :error? true
                                               :action ["Open settings" open-options!])))))))

(defn- export-page!
  "Download this page, its notes, and the viewer that shows them as one HTML file."
  []
  (-> (send! {:type "viewer-source"})
      (.then (fn [viewer-js]
               (let [data (export/build (map :annotation (vals (:notes @state)))
                                        {:author  (:author-name @state)
                                         :source  {:url js/location.href :title js/document.title}
                                         :tool    {:name "Tosafot" :url base/home-url
                                                   :version (.-version (js/chrome.runtime.getManifest))}
                                         :created (js/Date.)
                                         :render  ui/render-markdown})]
                 (page-file/download! (export/filename js/document.title)
                                     (page-file/page-html data viewer-js)))))
      (.catch #(js/console.error "Tosafot: exporting the page failed" %))))

(defn- copy-all!
  "Copy every saved note on this page to the clipboard as Markdown."
  []
  (js/navigator.clipboard.writeText
   (core/page->markdown (keep #(when (get-in % [:annotation :annotation/saved?]) (:annotation %))
                              (vals (:notes @state)))
                        {:title js/document.title :url (core/normalize-url js/location.href)})))

(defn- comment! [id text]
  (add-turn! id (core/message {:type :human} text :kind :comment))
  (persist! id))

(defn- edit-comment!
  "Replace comment `mid` (a string id) in note `id` with `text`."
  [id mid text]
  (when-let [el (:el (note id))]
    (update-ann! id core/edit-message (parse-uuid mid) text)
    (ui/set-turn-text! el mid text)
    (ui/mark-edited! el mid)
    (persist! id)))

(defn- prompt-context
  "Selection text and surrounding page text for a note's prompt."
  [{:keys [range annotation]}]
  (let [{:keys [exact prefix suffix]} (get-in annotation [:annotation/target :quote])]
    (assoc (if range (range-context range) {:before prefix :after suffix})
           :selection exact)))

(defn- ask!
  "Ask `question` in note `id`; `instructions` go to the model without being shown."
  [id question & [instructions]]
  (when-not (:streaming (note id))
    (add-turn! id (core/message {:type :human} question :kind :ask :instructions instructions))
    (persist! id)
    (let [reply (core/message {:type :llm} "" :status :streaming)
          mid (:msg/id reply)]
      (add-turn! id reply)
      (let [{:keys [el annotation] :as n} (note id)]
        (ui/set-turn-status! el (str mid) "Thinking…")
        (ui/set-busy! el true)
        (swap! state assoc-in [:notes id :streaming] mid)
        (try
          (let [port (js/chrome.runtime.connect #js {:name "tosafot/ask"})]
            (swap! state assoc-in [:notes id :port] port)
            (.addListener (.-onMessage port) #(on-port-message id mid %))
            (.addListener (.-onDisconnect port)
                          #(when (= mid (:streaming (note id)))
                             (end-stream! id mid :error "Connection to the extension was lost." :error? true)))
            (.postMessage port (clj->js (merge (prompt-context n)
                                               {:title js/document.title
                                                :url   js/location.href
                                                :turns (core/prompt-turns (:annotation/thread annotation))}))))
          (catch :default _
            (end-stream! id mid :error "Tosafot was reloaded. Refresh the page to use it." :error? true)))))))

(defn- stop! [id]
  (when-let [mid (:streaming (note id))]
    (end-stream! id mid :stopped "Stopped.")))

(defn- set-hidden!
  "Record whether saved note `id` stays closed on page load; persists only on change."
  [id hidden?]
  (when (and (saved? id) (not= hidden? (boolean (get-in (note id) [:annotation :annotation/hidden?]))))
    (update-ann! id assoc :annotation/hidden? hidden?)
    (persist! id)))

(defn- close-note!
  "Close a note's sidenote. Saved notes stay on the page as a highlight, and stay closed on
  later visits; unsaved ones are discarded."
  [id]
  (stop! id)
  (when-let [{:keys [el range]} (note id)]
    (some-> el .remove)
    (if (saved? id)
      (do (swap! state update-in [:notes id] dissoc :el)
          (page/highlight! range true)
          (set-hidden! id true))
      (do (page/unhighlight! range)
          (swap! state update :notes dissoc id)))))

(defn- delete! [id]
  (let [{:keys [el range annotation]} (note id)]
    (stop! id)
    (some-> el .remove)
    (page/unhighlight! range)
    (swap! state update :notes dissoc id)
    (render-orphans!)
    (-> (send! {:type "ann/delete" :id (str (:annotation/id annotation))})
        (.catch #(js/console.error "Tosafot: deleting note failed" %)))))

(defn- relocated
  "`ann` moved to the page at `url`, titled `title` (nil: unknown)."
  [ann url title]
  (cond-> (-> ann (assoc :annotation/url url) (dissoc :annotation/permalink))
    (seq title)       (assoc :annotation/title title)
    (not (seq title)) (dissoc :annotation/title)))

(defn- move!
  "Move note `id` to the page at `url`. Returns an error message if `url` isn't a page URL."
  [id url & [title]]
  (if-let [url (core/page-url url)]
    (let [{:keys [el range]} (note id)]
      (stop! id)
      (some-> el .remove)
      (page/unhighlight! range)
      ;; Shown on its new page even if it was closed here.
      (update-ann! id #(dissoc (relocated % url title) :annotation/hidden?))
      (persist! id)
      (swap! state update :notes dissoc id)
      (render-orphans!)
      nil)
    "Enter a full address, starting with https://"))

(defn- moved!
  "Remember where note `id` was dragged to, relative to its text."
  [id {:keys [x y]}]
  (when-let [range (:range (note id))]
    (let [o (page/range-origin range)]
      (update-ann! id assoc :annotation/offset {:dx (- x (:x o)) :dy (- y (:y o))})
      (persist! id))))

(defn- note-position [{:keys [range annotation]}]
  (page/note-position range (:annotation/offset annotation)
                      (for [{:keys [el]} (vals (:notes @state)) :when el] el)))

(defn- save-prompt!
  "Add a prompt to the menus, saved in settings."
  [label prompt instructions]
  (let [a {:id (str (random-uuid)) :label label :place "menu" :prompt prompt
           :instructions (or instructions "")}]
    (swap! state update :actions (fnil conj []) a)
    (-> (config/load-settings)
        (.then #(config/save! (update % :actions conj a))))))

(defn- pkg-ready?
  "Whether Export to notebook is set up: a folder chosen and a tag."
  []
  (let [{:keys [pkg-folder pkg-tag]} @state]
    (and (seq pkg-folder) (not (str/blank? pkg-tag)))))

(defn- open-note!
  "Show the sidenote for registered note `id`, or bring it to the front if it's open.
  `mode` :comment makes Enter comment in a new note's composer; `prefill` is an action whose
  prompt starts in the composer."
  [id & [mode prefill]]
  (when-let [{:keys [el annotation range] :as n} (note id)]
    (if el
      (.append (root) el)
      (let [el (ui/sidenote (assoc (note-position n)
                                   :quote (get-in annotation [:annotation/target :quote :exact])
                                   :on-close #(close-note! id)
                                   :on-delete #(delete! id)
                                   :on-ask #(ask! id %1 %2)
                                   :on-comment #(comment! id %)
                                   :on-edit-comment #(edit-comment! id %1 %2)
                                   :on-move #(moved! id %)
                                   :on-stop #(stop! id)
                                   :mode mode
                                   :prefill prefill
                                   :actions (:actions @state)
                                   :on-save-prompt save-prompt!
                                   :on-edit open-options!
                                   :on-export (when (pkg-ready?) #(export! id))
                                   :export-label (:pkg-label @state)
                                   :on-export-pkg-page (when (pkg-ready?) #(export-pkg-page! id))
                                   :on-export-page export-page!
                                   :on-copy #(js/navigator.clipboard.writeText
                                              (core/thread->markdown (:annotation (note id))))
                                   :on-copy-all copy-all!
                                   :on-share #(js/window.open
                                               (core/share-url % (core/share-text (:annotation (note id)) %))
                                               "_blank" "noopener")))]
        (ui/render-thread! el (:annotation/thread annotation))
        (ui/set-saved! el (boolean (:annotation/saved? annotation)))
        (page/highlight! range)
        (.append (root) el)
        (swap! state assoc-in [:notes id :el] el)))))

(defn- reopen!
  "Open note `id` at the user's request, so it shows again on later visits."
  [id]
  (open-note! id)
  (set-hidden! id false))

(defn- new-note!
  "Register and open a note for selection `snap`; return its id."
  [snap kind & [prefill]]
  (close-toolbar!)
  (let [permalink (page/permalink (:range snap))
        ann (cond-> (core/new-annotation {:url js/location.href :title js/document.title
                                          :target (:target snap) :kind kind})
              permalink (assoc :annotation/permalink permalink))
        id (str (:annotation/id ann))]
    (swap! state assoc-in [:notes id] {:annotation ann :range (:range snap)})
    (open-note! id kind prefill)
    id))

(defn- open-empty-note!
  "Start a note on `snap` with nothing in it yet and focus its composer, holding `prefill`'s
  prompt if given."
  [snap kind & [prefill]]
  (let [id (new-note! snap kind prefill)]
    (when-let [^js ta (some-> (:el (note id)) (.querySelector "textarea"))]
      (.focus ta)
      (let [n (count (.-value ta))] (.setSelectionRange ta n n)))
    id))

(defn- empty-unsaved? [{:keys [annotation]}]
  (and (empty? (:annotation/thread annotation)) (not (:annotation/saved? annotation))))

;;; Saved notes on load

(defn- adopt!
  "Move here the notes made elsewhere in this post whose text, with its context, is on the page."
  [text]
  (doseq [[id ann] (:elsewhere @state)
          :let [target (:annotation/target ann)
                hit (anchor/locate text target)]
          :when (and hit (anchor/context-ok? text target hit))]
    (swap! state update :elsewhere dissoc id)
    (swap! state assoc-in [:notes id] {:annotation (relocated ann (:page-url @state) js/document.title)})
    (persist! id)))

(defn- anchor-saved!
  "Try to place saved notes that have no range yet. Returns the number still unplaced."
  []
  (let [idx (page/text-index)
        _ (adopt! (:text idx))
        placed (for [[id {:keys [range annotation]}] (:notes @state)
                     :when (and (nil? range) (:annotation/saved? annotation))
                     :let [[s e] (anchor/locate (:text idx) (:annotation/target annotation))]
                     :when s]
                 [id (page/offsets->range idx s e)])]
    (doseq [[id range] (doall placed)]
      (swap! state assoc-in [:notes id :range] range)
      (if (and (:open-notes? @state) (not (get-in (note id) [:annotation :annotation/hidden?])))
        (do (open-note! id)
            ;; Notes ending in a comment open compact on load.
            (when (= :comment (:msg/kind (last (get-in (note id) [:annotation :annotation/thread]))))
              (base/set-compact! (:el (note id)) true)))
        (page/highlight! range (not (:el (note id))))))
    (render-orphans!)
    (+ (count (:elsewhere @state))
       (count (filter #(and (nil? (:range %)) (get-in % [:annotation :annotation/saved?]))
                      (vals (:notes @state)))))))

(defn- watch-for-orphans!
  "Pages that render late leave notes unplaced; retry on DOM changes for a while."
  []
  (let [deadline (+ (js/Date.now) 15000)
        timer (volatile! nil)
        obs (volatile! nil)
        retry (fn []
                (when (or (zero? (anchor-saved!)) (> (js/Date.now) deadline))
                  (some-> @obs .disconnect)))]
    (vreset! obs (js/MutationObserver.
                  (fn [_]
                    (js/clearTimeout @timer)
                    (vreset! timer (js/setTimeout retry 300)))))
    (.observe @obs js/document.body #js {:childList true :subtree true :characterData true})
    (js/setTimeout #(some-> @obs .disconnect) (- deadline (js/Date.now)))))

(defn- load-saved!
  "Load this page's notes, and in :elsewhere the notes whose permalink is this page."
  []
  (let [url (core/normalize-url js/location.href)]
    (swap! state assoc :page-url url)
    (-> (send! {:type "ann/list" :url url})
        (.then (fn [anns]
                 (doseq [a (js->clj anns :keywordize-keys true)
                         :let [ann (core/revive a)
                               id (str (:annotation/id ann))]]
                   (if (= url (:annotation/url ann))
                     (swap! state assoc-in [:notes id] {:annotation ann})
                     (swap! state assoc-in [:elsewhere id] ann)))
                 (when (pos? (anchor-saved!))
                   (watch-for-orphans!))))
        (.catch #(js/console.error "Tosafot: loading saved notes failed" %)))))

;;; Toolbar

(defn- show-toolbar! [snap]
  (remove-key! :bubble)
  (let [el (ui/toolbar (assoc (end-pos (:range snap))
                              :actions (:actions @state)
                              :on-ask #(open-empty-note! snap :ask)
                              :on-comment #(open-empty-note! snap :comment)
                              :on-action #(open-empty-note! snap :ask %)
                              :on-edit #(do (close-toolbar!) (open-options!))
                              :on-index #(do (close-toolbar!)
                                             (js/chrome.runtime.sendMessage #js {:type "open-index"}))))]
    (.append (root) el)
    (base/clamp-x! el)
    (swap! state assoc :bubble el)))

;;; Events

(defn- from-host? [^js e]
  (when-let [host (:host @state)]
    (some #(identical? host %) (.composedPath e))))

(defn- on-click
  "Clicking a saved note's highlighted text opens it."
  [^js e]
  (when (and (not (from-host? e)) (.-isCollapsed (js/window.getSelection)))
    (when-let [[node off] (page/caret-at (.-clientX e) (.-clientY e))]
      (when-let [id (->> (:notes @state)
                         (filter (fn [[_ {:keys [^js range]}]]
                                   (and range (try (.isPointInRange range node off) (catch :default _ false)))))
                         (sort-by (fn [[_ {:keys [^js range]}]] (count (.toString range))))
                         ffirst)]
        (reopen! id)))))

(defn- dismiss-unused!
  "Close notes that were opened but never written in, like a popover would be."
  []
  (doseq [[id n] (:notes @state) :when (and (:el n) (empty-unsaved? n))]
    (close-note! id)))

(defn- on-mousedown [e]
  (when-not (from-host? e)
    (close-toolbar!)
    (dismiss-unused!)))

(defn- on-mouseup [e]
  (when (and (not (from-host? e)) (:show-bubble? @state))
    ;; Let the selection settle after the click.
    (js/setTimeout #(when-let [snap (snapshot)] (show-toolbar! snap)) 10)))

(defn- on-keydown [^js e]
  (when (= "Escape" (.-key e))
    (close-toolbar!)
    (dismiss-unused!)))

(defn- on-runtime-message
  "Handles \"open-note\"; replies whether there was a selection to open one on."
  [^js msg _sender respond]
  (when (= "open-note" (.-type msg))
    (let [snap (snapshot)]
      (when snap (open-empty-note! snap :ask))
      (respond (boolean snap))))
  false)

(defn- load-prefs! []
  (-> (config/load-settings)
      (.then #(swap! state merge (select-keys % [:show-bubble? :open-notes? :actions :pkg-folder :pkg-tag :pkg-label :author-name])))
      (.catch (fn [_] nil))))

(defn init []
  ;; An exported page shows its notes with its own viewer; stay out of its way.
  (when-not (or (.-__tosafot js/window) (js/document.getElementById "tosafot-export"))
    (set! (.-__tosafot js/window) true)
    ;; Prefs first: notes opened on load are built with the configured actions.
    (.then (load-prefs!) load-saved!)
    (.addListener js/chrome.storage.onChanged load-prefs!)
    (.addListener js/chrome.runtime.onMessage on-runtime-message)
    (js/document.addEventListener "mousedown" on-mousedown true)
    (js/document.addEventListener "mouseup" on-mouseup)
    (js/document.addEventListener "click" on-click)
    (js/document.addEventListener "keydown" on-keydown true)))
