(ns tosafot.index
  "All saved notes, for the notes index page: searching, filtering by site, grouping by page. Pure."
  (:require [clojure.string :as str]
            [tosafot.core :as core]))

(defn site
  "Host of `url`, lowercased and without www.; \"files\" for file: URLs."
  [url]
  (let [u (str url)]
    (if (str/starts-with? u "file:")
      "files"
      (-> (or (second (re-find #"^[a-zA-Z][\w+.-]*://([^/?#]*)" u)) u)
          str/lower-case
          (str/replace #"^www\." "")
          (str/replace #":\d+$" "")))))

(defn- haystack [{:annotation/keys [url title target thread]}]
  (str/lower-case (str/join "\n" (concat [url title (get-in target [:quote :exact])]
                                         (map :msg/text (filter core/usable? thread))))))

(defn matches?
  "Whether every word of `query` occurs (case ignored) in the note's quote, messages, title or URL."
  [query ann]
  (let [words (str/split (str/lower-case (str/trim (str query))) #"\s+")
        hay (haystack ann)]
    (every? #(str/includes? hay %) (remove str/blank? words))))

(defn sites
  "[[site count] ...] over `anns`, most notes first."
  [anns]
  (->> (frequencies (map (comp site :annotation/url) anns))
       (sort-by (fn [[s n]] [(- n) s]))
       vec))

(defn- updated [ann] (or (:annotation/updated ann) (some-> (:annotation/created ann) inst-ms) 0))

(defn pages
  "`anns` matching `query` and, if given, `site-filter`, as [{:url :title :site :updated :notes}],
  most recently changed page first; notes in page order."
  [anns {:keys [query site-filter]}]
  (->> anns
       (filter #(or (str/blank? site-filter) (= site-filter (site (:annotation/url %)))))
       (filter #(matches? query %))
       (group-by :annotation/url)
       (map (fn [[url notes]]
              {:url     url
               :title   (some :annotation/title (sort-by #(some-> (:annotation/created %) inst-ms) notes))
               :site    (site url)
               :updated (apply max (map updated notes))
               :notes   (vec (sort-by #(get-in % [:annotation/target :pos :start] 0) notes))}))
       (sort-by :updated >)
       vec))

(defn fragment-url
  "`url` with a text fragment that scrolls to the start of `quote` in browsers that support it."
  [url quote]
  (let [words (take 8 (str/split (str/trim (str quote)) #"\s+"))
        enc #?(:clj #(-> (java.net.URLEncoder/encode (str %) "UTF-8") (str/replace "+" "%20"))
               :cljs js/encodeURIComponent)]
    (if (or (str/blank? quote) (str/starts-with? (str url) "file:"))
      url
      (str (core/normalize-url url) "#:~:text="
           (str/replace (enc (str/join " " words)) "-" "%2D")))))
