(ns tosafot.ext.notes
  "Notes index page: every saved note, grouped by page, with search and a site filter."
  (:require [clojure.string :as str]
            [hyperphor.tunamelt.codec :as codec]
            [tosafot.core :as core]
            [tosafot.dom :refer [h qs]]
            [tosafot.index :as index]
            [tosafot.ui :as ui]
            [tosafot.ui.base :as base]))

(defonce state (atom {:anns nil :query "" :site-filter ""}))

(declare render-list!)

(defn- send! [m]
  (-> (js/chrome.runtime.sendMessage (clj->js (codec/jsonable m)))
      (.then (fn [^js r] (if (and r (.-ok r)) (.-value r) (throw (js/Error. (if r (.-error r) "No reply"))))))))

(defn- date-str [d]
  (when d (.toLocaleDateString (js/Date. d) js/undefined #js {:year "numeric" :month "short" :day "numeric"})))

(defn- who [m]
  (cond (= :comment (:msg/kind m)) "Note"
        (core/human? m)            "You"
        :else                      (get-in m [:msg/author :model] "AI")))

(defn- markdown-el [md]
  (let [el (h [:div {:class "text"}])]
    (set! (.-innerHTML el) (ui/render-markdown md))
    (doseq [a (array-seq (.querySelectorAll el "a"))]
      (.setAttribute a "target" "_blank")
      (.setAttribute a "rel" "noopener noreferrer"))
    el))

(defn- delete! [ann]
  (-> (send! {:type "ann/delete" :id (str (:annotation/id ann))})
      (.then (fn [_]
               (swap! state update :anns (fn [as] (vec (remove #(= (:annotation/id ann) (:annotation/id %)) as))))
               (render-list!)))
      (.catch #(js/console.error "Tosafot: deleting note failed" %))))

(defn- delete-button
  "Delete button that asks for a second click."
  [ann]
  (let [armed (atom false)]
    (h [:button {:class "delete" :title "Delete this note"
                 :on-click (fn [^js e]
                             (if @armed
                               (delete! ann)
                               (do (reset! armed true)
                                   (set! (.. e -currentTarget -textContent) "Really delete?")
                                   (.add (.. e -currentTarget -classList) "armed"))))}
        "Delete"])))

(defn- note-el [{:annotation/keys [url target thread created] :as ann}]
  (let [quote (get-in target [:quote :exact] "")
        msgs (filter core/usable? thread)
        first-text (some :msg/text msgs)]
    (h [:li {:class "note"}
        [:details
         [:summary
          [:div {:class "quote"} (base/short-quote quote 240)]
          (when first-text [:div {:class "first"} (core/clip-after (str/replace first-text #"\s+" " ") 160)])]
         [:div {:class "thread"}
          (for [m msgs]
            [:div {:class (str "turn" (when (= :comment (:msg/kind m)) " comment"))}
             [:div {:class "who"} (who m)]
             (markdown-el (:msg/text m))])]]
        [:div {:class "note-foot"}
         [:span {:class "date"} (date-str created)]
         [:a {:href (index/fragment-url url quote) :target "_blank" :rel "noopener"
              :title "Open the page at this passage"} "Go to passage"]
         (delete-button ann)]])))

(defn- page-el [{:keys [url title updated notes]}]
  (h [:section {:class "page"}
      [:div {:class "page-head"}
       [:a {:class "page-title" :href url :target "_blank" :rel "noopener"} (or (not-empty title) url)]
       [:span {:class "meta"} (core/clip-after (str/replace url #"^[a-z]+://(www\.)?" "") 70) " · " (count notes) " note" (when (not= 1 (count notes)) "s")
        " · " (date-str updated)]]
      [:ul {:class "notes"} (map note-el notes)]]))

(defn- render-list! []
  (let [{:keys [anns query site-filter]} @state
        list-el (js/document.getElementById "list")
        pages (index/pages anns {:query query :site-filter site-filter})
        n (reduce + (map (comp count :notes) pages))]
    (set! (.-textContent (js/document.getElementById "count"))
          (str n " of " (count anns) " note" (when (not= 1 (count anns)) "s")))
    (.replaceChildren list-el
                      (cond
                        (nil? anns)   (h [:p {:class "empty"} "Loading…"])
                        (empty? anns) (h [:p {:class "empty"} "No notes yet. Select text on any page to start one."])
                        (empty? pages) (h [:p {:class "empty"} "No notes match."])
                        :else (h [:div (map page-el pages)])))))

(defn- site-options []
  (let [{:keys [anns site-filter]} @state]
    (cons [:option {:value ""} "All sites"]
          (for [[s n] (index/sites anns)]
            [:option {:value s :selected (= s site-filter)} (str s " (" n ")")]))))

(defn- render! []
  (let [{:keys [query]} @state
        select (h [:select {:id "site" :on-change #(do (swap! state assoc :site-filter (.. % -target -value))
                                                       (render-list!))}
                   (site-options)])]
    (.replaceChildren
     (js/document.getElementById "app")
     (h [:div
         [:header
          [:h1 (base/logo 28) "Your Tosafot notes"]
          [:span {:id "count"}]]
         [:div {:class "filters"}
          [:input {:type "search" :id "q" :placeholder "Search quotes, notes, answers, titles…" :value query
                   :on-input #(do (swap! state assoc :query (.. % -target -value)) (render-list!))}]
          select]
         [:div {:id "list"}]]))
    (render-list!)
    (some-> (qs js/document "#q") .focus)))

(defn init []
  (let [params (js/URLSearchParams. js/location.search)]
    (swap! state assoc :query (or (.get params "q") "") :site-filter (or (.get params "site") "")))
  (render!)
  (-> (send! {:type "ann/list-all"})
      (.then (fn [anns]
               (swap! state assoc :anns (mapv core/revive (js->clj anns :keywordize-keys true)))
               (render!)))
      (.catch (fn [e]
                (js/console.error "Tosafot: loading notes failed" e)
                (.replaceChildren (js/document.getElementById "list")
                                  (h [:p {:class "empty error"} (str "Couldn't load notes: " (.-message e))]))))))
