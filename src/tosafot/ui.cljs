(ns tosafot.ui
  "Selection toolbar and sidenote components. Rendered inside a shadow root; positions are document coords."
  (:require ["dompurify" :as DOMPurify]
            ["marked" :refer [marked]]
            [clojure.string :as str]
            [tosafot.core :as core]
            [tosafot.dom :refer [h qs]]
            [tosafot.ui.base :refer [at draggable! home-link logo px set-compact! short-quote turn]]))

(defn- isolate-keys!
  "Keep page hotkeys from firing while typing in `el`."
  [^js el]
  (doseq [t ["keydown" "keyup" "keypress"]]
    (.addEventListener el t #(.stopPropagation %))))

(defn- composer-keys!
  "Enter calls `on-enter`, Cmd/Ctrl+Enter `on-mod-enter`, Shift+Enter is a newline.
  Handlers get trimmed text."
  [^js ta on-enter on-mod-enter]
  (.addEventListener ta "keydown"
                     (fn [^js e]
                       (when (and (= "Enter" (.-key e)) (not (.-shiftKey e)))
                         (.preventDefault e)
                         (let [t (str/trim (.-value ta))]
                           (when (seq t)
                             (if (or (.-metaKey e) (.-ctrlKey e)) (on-mod-enter t) (on-enter t))))))))

(defn- submit-button
  "Button that submits the textarea's text to `f`."
  [label ^js ta f & [cls]]
  [:button {:class cls
            :on-click #(let [t (str/trim (.-value ta))] (when (seq t) (f t)))}
   label])


(defn- item
  "Toolbar/menu entry. mousedown is cancelled so the page selection survives the click."
  [cls label title f]
  [:div {:class (str "item " cls) :title title
         :on-mousedown #(.preventDefault %)
         :on-click (fn [^js e] (.stopPropagation e) (f))}
   label])

(defn toolbar
  "Selection toolbar: Comment, Ask…, the button prompts, and ⋯ for every enabled prompt.
  (on-action action) opens a note with that prompt; on-ask / on-comment open an empty note."
  [{:keys [actions on-ask on-comment on-action on-edit] :as pos}]
  (let [enabled (core/actions-at actions "toolbar" "menu")
        menu (h [:div {:class "menu" :style "display:none"}
                 (for [a enabled]
                   (item "action" (:label a) (:prompt a) #(on-action a)))
                 (when (seq enabled) [:hr])
                 (item "dim edit" "Edit prompts…" "Open Tosafot settings" on-edit)])
        more (h (item "more" "⋯" "More" (fn [])))
        el (h [:div {:class "sd toolbar"}
               [:span {:class "ic"} (home-link (logo 18))]
               [:span {:class "sep"}]
               (item "comment" "Comment" "Write a note on this" on-comment)
               (item "ask" "Ask…" "Ask a question about this" on-ask)
               (when-let [as (seq (core/actions-at actions "toolbar"))]
                 (cons [:span {:class "sep"}]
                       (for [a as] (item "action" (:label a) (:prompt a) #(on-action a)))))
               [:span {:class "sep"}]
               more
               menu])]
    (.addEventListener more "click"
                       #(let [open? (= "none" (.. menu -style -display))]
                          (set! (.. menu -style -display) (if open? "" "none"))
                          (.toggle (.-classList more) "open" open?)))
    (at el pos)))

;;; Service logos from simple-icons (CC0), 24x24 paths.
(def ^:private icon-paths
  {:x "M14.234 10.162 22.977 0h-2.072l-7.591 8.824L7.251 0H.258l9.168 13.343L.258 24H2.33l8.016-9.318L16.749 24h6.993zm-2.837 3.299-.929-1.329L3.076 1.56h3.182l5.965 8.532.929 1.329 7.754 11.09h-3.182z"
   :bluesky "M5.202 2.857C7.954 4.922 10.913 9.11 12 11.358c1.087-2.247 4.046-6.436 6.798-8.501C20.783 1.366 24 .213 24 3.883c0 .732-.42 6.156-.667 7.037-.856 3.061-3.978 3.842-6.755 3.37 4.854.826 6.089 3.562 3.422 6.299-5.065 5.196-7.28-1.304-7.847-2.97-.104-.305-.152-.448-.153-.327 0-.121-.05.022-.153.327-.568 1.666-2.782 8.166-7.847 2.97-2.667-2.737-1.432-5.473 3.422-6.3-2.777.473-5.899-.308-6.755-3.369C.42 10.04 0 4.615 0 3.883c0-3.67 3.217-2.517 5.202-1.026"
   :mastodon "M23.268 5.313c-.35-2.578-2.617-4.61-5.304-5.004C17.51.242 15.792 0 11.813 0h-.03c-3.98 0-4.835.242-5.288.309C3.882.692 1.496 2.518.917 5.127.64 6.412.61 7.837.661 9.143c.074 1.874.088 3.745.26 5.611.118 1.24.325 2.47.62 3.68.55 2.237 2.777 4.098 4.96 4.857 2.336.792 4.849.923 7.256.38.265-.061.527-.132.786-.213.585-.184 1.27-.39 1.774-.753a.057.057 0 0 0 .023-.043v-1.809a.052.052 0 0 0-.02-.041.053.053 0 0 0-.046-.01 20.282 20.282 0 0 1-4.709.545c-2.73 0-3.463-1.284-3.674-1.818a5.593 5.593 0 0 1-.319-1.433.053.053 0 0 1 .066-.054c1.517.363 3.072.546 4.632.546.376 0 .75 0 1.125-.01 1.57-.044 3.224-.124 4.768-.422.038-.008.077-.015.11-.024 2.435-.464 4.753-1.92 4.989-5.604.008-.145.03-1.52.03-1.67.002-.512.167-3.63-.024-5.545zm-3.748 9.195h-2.561V8.29c0-1.309-.55-1.976-1.67-1.976-1.23 0-1.846.79-1.846 2.35v3.403h-2.546V8.663c0-1.56-.617-2.35-1.848-2.35-1.112 0-1.668.668-1.67 1.977v6.218H4.822V8.102c0-1.31.337-2.35 1.011-3.12.696-.77 1.608-1.164 2.74-1.164 1.311 0 2.302.5 2.962 1.498l.638 1.06.638-1.06c.66-.999 1.65-1.498 2.96-1.498 1.13 0 2.043.395 2.74 1.164.675.77 1.012 1.81 1.012 3.12z"
   :notebook "M6 2h11l3 3v17H6zM9 7h8M9 11h8M9 15h5"
   :page "M6 2h9l5 5v15H6zM14 2v6h6M9 13h8M9 17h8"
   :copy "M9 9h11v11H9zM5 15H4V4h11v1"})

(defn- icon
  "Inline SVG for `k` in icon-paths, 15px."
  [k]
  (let [ns "http://www.w3.org/2000/svg"
        svg (js/document.createElementNS ns "svg")
        path (js/document.createElementNS ns "path")]
    (doseq [[a v] {"viewBox" "0 0 24 24" "width" 15 "height" 15 "aria-hidden" "true"
                   "class" (str "icon " (name k))}]
      (.setAttribute svg a v))
    (.setAttribute path "d" (icon-paths k))
    (.appendChild svg path)
    svg))

(defn- share-menu
  "Share button with a menu: Copy Markdown, the notebook exports (if `on-export`, named
  `export-label`; `on-export-pkg-page` puts all the page's notes on a notebook page),
  Export page (`on-export-page`), then (on-share service) for each share-services key."
  [on-copy on-share on-export export-label on-export-pkg-page on-export-page]
  (let [menu (h [:div {:class "menu" :style "display:none"}])
        show! #(set! (.. menu -style -display) (if % "" "none"))
        pick (fn [f] (fn [] (show! false) (f)))]
    (.append menu
             (h [:button {:class "item" :title "Copy thread as Markdown" :on-click (pick on-copy)}
                 (icon :copy) "Copy Markdown"]))
    (when on-export
      (.append menu (h [:button {:class "item export" :title "Add this note to your notebook's latest note"
                                 :on-click (pick on-export)}
                        (icon :notebook) export-label]))
      (when on-export-pkg-page
        (.append menu (h [:button {:class "item export-pkg-page"
                                   :title "Put every note on this web page on its own notebook page"
                                   :on-click (pick on-export-pkg-page)}
                          (icon :notebook) "All notes on this page"]))))
    (.append menu (h [:button {:class "item export-page"
                               :title "Save this page and its notes as an HTML file anyone can open"
                               :on-click (pick on-export-page)}
                      (icon :page) "Export page with notes"]))
    (.append menu (h [:hr]))
    (doseq [[k {:keys [label]}] core/share-services]
      (.append menu (h [:button {:class "item" :title (str "Open a " label " post with this note")
                                 :on-click (pick #(on-share k))}
                        (icon k) (str "Post to " label "…")])))
    (h [:span {:class "share"}
        [:button {:class "share-btn" :title "Copy or post this note"
                  :on-click #(show! (= "none" (.. menu -style -display)))}
         "Share ▾"]
        menu])))

(defn- prompt-menu
  "Prompts ▾ button for the composer. Picking a prompt puts it in `ta` without asking and calls
  (on-pick action). Save prompt… calls (on-save label text) with the composer's text."
  [^js ta actions on-pick on-save on-edit]
  (let [menu (h [:div {:class "menu" :style "display:none"}])
        show! #(set! (.. menu -style -display) (if % "" "none"))
        save-form (fn []
                    (let [input (h [:input {:type "text" :placeholder "Name for this prompt"}])
                          done #(let [label (str/trim (.-value input))]
                                  (when (seq label)
                                    (on-save label (str/trim (.-value ta)))
                                    (show! false)))]
                      (.addEventListener input "keydown"
                                         #(when (= "Enter" (.-key %)) (.preventDefault %) (done)))
                      (.replaceChildren menu (h [:div {:class "save-form"} input
                                                 [:button {:on-click done} "Save"]]))
                      (.focus input)))
        fill! (fn []
                (.replaceChildren menu)
                (.append menu (h [:button {:class "item save-prompt" :disabled (str/blank? (.-value ta))
                                           :title "Keep what's in the box as a prompt in your menus"
                                           :on-click save-form}
                                  "Save prompt…"]))
                (.append menu (h [:hr]))
                (doseq [a (core/actions-at actions "toolbar" "menu")]
                  (.append menu (h [:button {:class "item action" :title (:prompt a)
                                             :on-click (fn []
                                                         (show! false)
                                                         (set! (.-value ta) (:prompt a))
                                                         (on-pick a)
                                                         (.focus ta))}
                                    (:label a)])))
                (.append menu (h [:hr]))
                (.append menu (h [:button {:class "item dim edit" :title "Open Tosafot settings"
                                           :on-click #(do (show! false) (on-edit))}
                                  "Edit prompts…"])))]
    (h [:span {:class "prompts"}
        [:button {:class "prompts-btn" :title "Fill in a saved prompt, or save this one"
                  :on-click #(if (= "none" (.. menu -style -display))
                               (do (fill!) (show! true))
                               (show! false))}
         "Prompts ▾"]
        menu])))

(defn sidenote
  "Ephemeral note holding a thread, with a composer for follow-ups and comments.
  Submitting clears the composer; asking is refused (text kept) while an answer streams."
  [{:keys [quote on-close on-copy on-share on-export export-label on-export-pkg-page on-export-page on-ask on-comment on-stop on-delete
           actions on-save-prompt on-edit on-edit-comment on-move mode prefill width] :as pos}]
  (let [comment-first (atom (= mode :comment))
        pending (atom prefill)   ; the prompt last picked, for its instructions
        ta (h [:textarea {:placeholder (if @comment-first "Write a comment…" "Ask about this, or comment…")}])
        ask-btn (atom nil)
        note-el (atom nil)
        settle! #(do (reset! comment-first false)
                     (set! (.-value ta) "")
                     (set! (.-placeholder ta) "Follow up, or comment…"))
        ask (fn [t] (when-not (.-disabled @ask-btn)
                      (let [instructions (:instructions @pending)]
                        (reset! pending nil)
                        (settle!)
                        (on-ask t instructions))))
        comment (fn [t] (reset! pending nil) (settle!) (on-comment t) (set-compact! @note-el true))
        el (h [:div {:class "sd note"}
               [:div {:class "note-head"}
                (home-link (logo 14) [:span {:class "title"} "Tosafot"])
                (share-menu on-copy on-share on-export export-label on-export-pkg-page on-export-page)
                [:button {:class "delete" :title "Delete this note" :on-click on-delete
                          :style "display:none"} "Delete"]
                [:button {:class "close" :title "Close" :on-click on-close} "×"]]
               [:div {:class "note-msg" :style "display:none"}]
               [:div {:class "note-body"}
                [:div {:class "quote"} (short-quote quote 200)]
                [:div {:class "thread"}]]
               [:div {:class "composer"}
                ta
                [:div {:class "actions"}
                 (submit-button "Ask" ta ask "primary ask")
                 (submit-button "Comment" ta comment)
                 [:button {:class "stop" :on-click on-stop :style "display:none"} "Stop"]
                 (prompt-menu ta actions #(reset! pending %)
                              #(on-save-prompt %1 %2 (:instructions @pending)) on-edit)]]])]
    (reset! ask-btn (qs el "button.ask"))
    (reset! note-el el)
    (when width (.setProperty (.-style el) "--w" (px width)))
    ;; Pressing anywhere in a compact note keeps it expanded.
    (.addEventListener el "mousedown" #(set-compact! el false))
    (when prefill (set! (.-value ta) (:prompt prefill)))
    (.addEventListener el "tosafot-edit"
                       (fn [^js e] (on-edit-comment (.. e -detail -id) (.. e -detail -text))))
    (.addEventListener ta "input" #(when (str/blank? (.-value ta)) (reset! pending nil)))
    ;; Started from Comment, Enter comments until the first submission.
    (composer-keys! ta #(if @comment-first (comment %) (ask %)) #(if @comment-first (ask %) (comment %)))
    (isolate-keys! el)
    (draggable! el (qs el ".note-head") on-move)
    (at el pos)))

(defn render-markdown
  "Markdown -> sanitized HTML."
  [md]
  (.sanitize DOMPurify (.parse marked md #js {:async false})))

(defn- turn-el ^js [^js note id]
  (qs note (str ".turn[data-id=\"" id "\"]")))

(defn- scroll-to-end! [^js note]
  (let [body (qs note ".note-body")]
    (set! (.-scrollTop body) (.-scrollHeight body))))

(defn set-turn-text! [^js note id md]
  (when-let [t (turn-el note id)]
    (let [body (qs note ".note-body")
          at-end? (< (- (.-scrollHeight body) (.-scrollTop body) (.-clientHeight body)) 30)
          text (qs t ".text")]
      (set! (.. t -dataset -md) md)
      (set! (.-innerHTML text) (render-markdown md))
      (doseq [a (array-seq (.querySelectorAll text "a"))]
        (.setAttribute a "target" "_blank")
        (.setAttribute a "rel" "noopener noreferrer"))
      (when at-end? (scroll-to-end! note)))))

(defn set-turn-status!
  "Show `s` under a turn; nil clears it. Optional `action` is [label f]."
  [^js note id s & {:keys [error? action]}]
  (when-let [st (some-> (turn-el note id) (qs ".status"))]
    (set! (.-textContent st) (or s ""))
    (set! (.-className st) (if error? "status error" "status"))
    (when-let [[label f] action]
      (.append st " " (h [:button {:on-click f} label])))))

(defn- edit-turn!
  "Swap comment turn `t`'s text for an editor; saving dispatches tosafot-edit {id, text} on `note`."
  [^js note ^js t id]
  (let [text-el (qs t ".text")
        ta (h [:textarea {}])
        close! #(do (.remove (qs t ".editor")) (set! (.. text-el -style -display) ""))
        save! #(let [v (str/trim (.-value ta))]
                 (when (seq v)
                   (close!)
                   (.dispatchEvent note (js/CustomEvent. "tosafot-edit"
                                                         #js {:detail #js {:id id :text v}}))))]
    (when-not (qs t ".editor")
      (set! (.-value ta) (or (.. t -dataset -md) ""))
      (set! (.. text-el -style -display) "none")
      (.addEventListener ta "keydown"
                         (fn [^js e]
                           (case (.-key e)
                             "Enter" (when-not (.-shiftKey e) (.preventDefault e) (save!))
                             "Escape" (do (.preventDefault e) (close!))
                             nil)))
      (.after text-el (h [:div {:class "editor"} ta
                          [:div {:class "actions"}
                           [:button {:class "primary save-edit" :on-click save!} "Save"]
                           [:button {:class "cancel-edit" :on-click close!} "Cancel"]]]))
      (.focus ta))))

(defn mark-edited!
  "Show turn `id` as edited."
  [^js note id]
  (when-let [w (some-> (turn-el note id) (qs ".meta .who"))]
    (when-not (str/ends-with? (.-textContent w) " · edited")
      (set! (.-textContent w) (str (.-textContent w) " · edited")))))

(defn append-turn!
  "Add a thread message to the note. Comments get an edit button."
  [^js note {:msg/keys [id author kind text created edited]}]
  (some-> (qs note ".starters") .remove)
  (let [human? (= :human (:type author))
        who (cond (= kind :comment) "Note"
                  human? "You"
                  :else (or (:model author) "…"))
        el (h (turn {:id id :who who :created created :edited edited
                     :human? human? :comment? (= kind :comment)}
                (when (= kind :comment)
                  [:button {:class "edit-turn" :title "Edit this comment"
                            :on-click (fn [^js e]
                                        (edit-turn! note (.. e -currentTarget (closest ".turn"))
                                                    (str id)))}
                   "edit"])
                (when-not human?
                  [:button {:class "copy-turn" :title "Copy this answer as Markdown"
                            :on-click (fn [^js e]
                                        (js/navigator.clipboard.writeText
                                         (or (.. e -currentTarget (closest ".turn") -dataset -md) "")))}
                   (icon :copy)])))]
    (.append (qs note ".thread") el)
    (set-turn-text! note (str id) text)
    (scroll-to-end! note)))

(defn set-turn-who! [^js note id who]
  (when-let [m (some-> (turn-el note id) (qs ".meta .who"))]
    (set! (.-textContent m) (str who " · " (last (str/split (.-textContent m) #" · "))))))

(defn set-busy!
  "While an answer streams: disable Ask, show Stop."
  [^js note busy?]
  (set! (.-disabled (qs note "button.ask")) busy?)
  (set! (.. (qs note "button.stop") -style -display) (if busy? "" "none")))

(defn note-message!
  "Show `text` under the note's header (nil hides it). `action` is [label f]."
  [^js note text & {:keys [error? action]}]
  (let [m (qs note ".note-msg")]
    (set! (.. m -style -display) (if text "" "none"))
    (.toggle (.-classList m) "error" (boolean error?))
    (.replaceChildren m (or text ""))
    (when-let [[label f] action]
      (.append m (h [:button {:on-click f} label])))))

(defn set-saved!
  "Show Delete once the note is saved."
  [^js note saved?]
  (set! (.. (qs note "button.delete") -style -display) (if saved? "" "none")))

(def ^:private status-text
  {:refused "The model declined to answer."
   :stopped "Stopped."
   :error   "This answer failed."})

(defn render-thread!
  "Append all of `thread`'s messages to a fresh note."
  [^js note thread]
  (doseq [m thread]
    (append-turn! note m)
    (when-let [s (status-text (:msg/status m))]
      (set-turn-status! note (str (:msg/id m)) s :error? (= :error (:msg/status m))))))

(defn- row-button
  "A button in an orphan row that doesn't also open the note."
  [cls label title f]
  [:button {:class cls :title title :on-click (fn [^js e] (.stopPropagation e) (f e))} label])

(defn- move-form
  "URL box for moving a note; (on-move url) gets the text, and returns an error message or nil."
  [on-move]
  (let [input (h [:input {:type "url" :placeholder "https://… page the note belongs on"}])
        err (h [:div {:class "err"}])
        go! #(when-let [msg (on-move (.-value input))] (set! (.-textContent err) msg))
        form (h [:div {:class "move-form" :style "display:none" :on-click #(.stopPropagation %)}
                 [:div {:class "row"} input (row-button "go" "Move" "Move the note to this page" go!)]
                 err])]
    (.addEventListener input "keydown" (fn [^js e] (when (= "Enter" (.-key e)) (.preventDefault e) (go!))))
    (isolate-keys! form)
    form))

(defn- orphan-row
  "A note in the orphan panel. `suggestions` are [{:url :title}] pages it may belong on."
  [{:keys [annotation suggestions status]} {:keys [on-open on-delete on-move on-find]}]
  (let [{:annotation/keys [id target thread]} annotation
        id (str id)
        form (move-form #(on-move id %))
        armed (atom false)]
    (h [:li {:on-click #(on-open id)}
        [:div {:class "quote"} (short-quote (get-in target [:quote :exact] "") 100)]
        [:div {:class "first"} (short-quote (or (some :msg/text (filter core/usable? thread)) "") 80)]
        (for [{:keys [url title]} suggestions]
          [:div {:class "suggest"}
           (row-button "move-to" (str "Move to " (short-quote (or (not-empty title) url) 50)) url
                       #(on-move id url title))])
        [:div {:class "row-actions"}
         (row-button "open" "Open" "Show this note" #(on-open id))
         (row-button "move" "Move…" "Move this note to the page it belongs on"
                     (fn [_]
                       (set! (.. form -style -display) "")
                       (some-> (qs form "input") .focus)))
         (when on-find
           (row-button "find" "Find its page" "Look for this note's text on pages this one links to"
                       #(on-find id)))
         (row-button "delete" "Delete" "Delete this note"
                     (fn [^js e]
                       (if @armed
                         (on-delete id)
                         (do (reset! armed true)
                             (set! (.. e -currentTarget -textContent) "Really delete?")))))]
        (when status [:div {:class "status"} status])
        form])))

(defn orphan-panel
  "Corner panel listing saved notes whose text isn't on the page. `items` are maps for orphan-row;
  handlers get the note's id. `open?` starts the list shown."
  [items {:keys [open? on-dismiss] :as handlers}]
  (let [list-el (h [:ul {:style (when-not open? "display:none")}
                    (for [item items] (orphan-row item handlers))])
        n (count items)]
    (h [:div {:class "sd orphans"}
        [:div {:class "badge"
               :title "These notes' text wasn't found on this page. Click to see them."
               :on-click #(set! (.. list-el -style -display)
                                (if (= "none" (.. list-el -style -display)) "" "none"))}
         (logo 16)
         [:span {:class "label"} (str n " note" (when (> n 1) "s") " not found on this page")]
         [:span {:class "caret"} "▾"]
         [:button {:class "dismiss" :title "Hide until the page is reloaded"
                   :on-click (fn [^js e] (.stopPropagation e) (on-dismiss))} "×"]]
        list-el])))

(defn orphans-open?
  "Whether an orphan panel's list is showing."
  [^js panel]
  (some-> (qs panel "ul") .-style .-display (not= "none")))
