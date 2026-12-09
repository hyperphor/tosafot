(ns tosafot.export
  "Export a page's notes for a standalone HTML file: the data the viewer reads, and helpers
  for embedding it. Pure: markdown rendering is passed in as `render`."
  (:require [clojure.string :as str]
            [tosafot.core :as core]))

(def version 1)

(defn who
  "Label for message `msg` on an exported page: comments are \"Note\", the annotator's own
  turns carry `author`'s name, answers their model."
  [msg author]
  (cond
    (= :comment (:msg/kind msg)) "Note"
    (core/human? msg)            (if (str/blank? author) "Annotator" author)
    :else                        (or (get-in msg [:msg/author :model]) "AI")))

(defn- export-message
  "A thread message as exported. Hidden prompt instructions are left out; raw text and author
  stay so the notes can be imported later."
  [msg author render]
  (cond-> {:id      (str (:msg/id msg))
           :who     (who msg author)
           :author  (cond-> (:msg/author msg)
                      (and (core/human? msg) (not (str/blank? author))) (assoc :name author))
           :text    (:msg/text msg)
           :created (:msg/created msg)}
    (:msg/kind msg)   (assoc :kind (:msg/kind msg))
    (:msg/edited msg) (assoc :edited (:msg/edited msg))
    render            (assoc :html (render (:msg/text msg)))))

(defn export-note
  "Annotation `ann` as exported, or nil if nothing in its thread is worth showing."
  [ann {:keys [author render]}]
  (let [thread (filterv core/usable? (:annotation/thread ann))]
    (when (seq thread)
      (cond-> {:id      (str (:annotation/id ann))
               :target  (:annotation/target ann)
               :created (:annotation/created ann)
               :thread  (mapv #(export-message % author render) thread)}
        (:annotation/offset ann)  (assoc :offset (:annotation/offset ann))
        (:annotation/hidden? ann) (assoc :hidden? true)
        (= :comment (:msg/kind (peek thread))) (assoc :compact? true)))))

(defn build
  "Export data for `anns` on the page `source` {:url :title}. `tool` is {:name :version :url};
  `render` turns message markdown into sanitized HTML. Notes are in page order."
  [anns {:keys [author source tool created render]}]
  (let [author (some-> author str/trim not-empty)]
    {:export/version version
     :export/tool    tool
     :export/author  author
     :export/created created
     :export/source  source
     :export/notes   (->> anns
                          (keep #(export-note % {:author author :render render}))
                          (sort-by #(get-in % [:target :pos :start] ##Inf))
                          vec)}))

(defn script-json
  "JSON text made safe inside a <script> element: no `<`, so nothing can close or open a tag.
  `<` only occurs inside JSON strings, where \\u003c means the same thing."
  [json]
  (str/replace json "<" "\\u003c"))

(defn filename
  "Download name for an exported page titled `title`."
  [title]
  (let [slug (-> (str/lower-case (or title ""))
                 (str/replace #"[^a-z0-9]+" "-")
                 (str/replace #"^-+|-+$" ""))
        slug (str/replace (subs slug 0 (min 60 (count slug))) #"-+$" "")]
    (str (if (str/blank? slug) "page" slug) "-tosafot.html")))

(defn reply-filename
  "Download name for an exported page titled `title`, saved again with `reader`'s replies."
  [title reader]
  (let [slug (-> (str/lower-case (or reader ""))
                 (str/replace #"[^a-z0-9]+" "-")
                 (str/replace #"^-+|-+$" ""))]
    (cond-> (str/replace (filename title) #"\.html$" "")
      (seq slug) (str "-" (subs slug 0 (min 30 (count slug))))
      true       (str ".html"))))

;;; Replies: readers of an exported page add comments in the viewer, then save a new copy.
;;; These work on export data as the viewer reads it back from JSON (string values).

(defn reply-message
  "A comment by `reader` (a name), as stored in export data."
  [{:keys [id reader text created]}]
  {:id      id
   :who     reader
   :kind    "comment"
   :author  {:type "human" :name reader}
   :text    text
   :created created
   :reply?  true})

(defn author-name
  "The name of exported message `m`'s writer, if it was a person who gave one."
  [m]
  (when (= "human" (name (or (get-in m [:author :type]) "")))
    (some-> (get-in m [:author :name]) str/trim not-empty)))

(defn contributors
  "Names of people other than the page's annotator who wrote in its notes, first one first."
  [data]
  (let [author (:export/author data)]
    (->> (:export/notes data)
         (mapcat :thread)
         (keep author-name)
         (remove #{author})
         distinct
         vec)))

(defn- update-note [data id f & args]
  (update data :export/notes
          (fn [notes] (mapv #(if (= id (:id %)) (apply f % args) %) notes))))

(defn add-reply
  "Add message `m` to note `note` (a map with :id) in `data`, adding the note if it's new."
  [data note m]
  (if (some #(= (:id note) (:id %)) (:export/notes data))
    (update-note data (:id note) update :thread (fnil conj []) m)
    (update data :export/notes (fnil conj []) (assoc note :thread [m]))))

(defn remove-reply
  "Remove reply `mid` from note `id`. A note a reader started goes when its last reply does."
  [data id mid]
  (let [data (update-note data id update :thread
                          (fn [t] (filterv #(not (and (:reply? %) (= mid (:id %)))) t)))]
    (update data :export/notes
            (fn [notes] (filterv #(or (seq (:thread %)) (not (:reply? %))) notes)))))
