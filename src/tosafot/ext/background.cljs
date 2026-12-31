(ns tosafot.ext.background
  "Service worker: runs LLM requests for content scripts over a port."
  (:require [clojure.string :as str]
            [hyperphor.tunamelt.codec :as codec]
            [hyperphor.tunamelt.core :as tm]
            [tosafot.config :as config]
            [tosafot.core :as core]
            [tosafot.files :as files]
            [tosafot.llm :as llm]))

(defn- post! [^js port m]
  ;; The port may already be gone if the sidenote was closed.
  (try (.postMessage port (clj->js m)) (catch :default _ nil)))

(defn- ask! [^js port ^js ctrl req]
  (-> (config/load-settings)
      (.then
       (fn [settings]
         (let [{:keys [api-key model api] :as provider} (config/active-provider settings)]
           (if (and (= api "anthropic") (str/blank? api-key))
             (post! port {:type "error" :needs-config true
                          :message "No API key set. Add one in Tosafot settings."})
             (let [prompt (core/build-prompt (assoc req :extra-system (:system-prompt settings)))]
               (post! port {:type "meta" :provider (:name provider) :model model})
               (llm/stream! provider prompt
                            {:on-text #(post! port {:type "delta" :text %})
                             :signal  (.-signal ctrl)}))))))
      (.then (fn [result]
               (when result
                 (post! port {:type "done" :stop-reason (:stop-reason result)}))))
      (.catch (fn [^js e]
                (when-not (= "AbortError" (.-name e))
                  (post! port {:type "error" :message (.-message e)}))))))

(defn- on-connect [^js port]
  (when (= "tosafot/ask" (.-name port))
    (let [ctrl (js/AbortController.)]
      (.addListener (.-onDisconnect port) #(.abort ctrl))
      (.addListener (.-onMessage port)
                    (fn [msg] (ask! port ctrl (js->clj msg :keywordize-keys true)))))))

(defn- ->js [x] (clj->js (codec/jsonable x)))

(defn- store-op
  "Promise of the reply to an annotation storage message, or nil if `msg` isn't one."
  [{:keys [type url annotation annotations id title]}]
  (case type
    ;; Notes made on this page, and notes made elsewhere in the post this page is.
    "ann/list"   (.then (js/Promise.all #js [(tm/find "annotation" {:attrs {:annotation/url url}})
                                             (tm/find "annotation" {:attrs {:annotation/permalink url}})])
                        (fn [[mine elsewhere]]
                          (->js (vec (vals (into {} (map (juxt :uri :obj)) (concat elsewhere mine)))))))
    ;; Every note, with tunamelt's last-change time as :annotation/updated (ms).
    "ann/list-all" (.then (tm/find "annotation")
                          #(->js (mapv (fn [e] (assoc (:obj e) :annotation/updated (get-in e [:meta :updated])))
                                       %)))
    "ann/put"    (.then (tm/put (core/annotation-uri (:annotation/id annotation)) annotation)
                        (constantly true))
    "ann/delete" (tm/delete (core/annotation-uri id))
    "pkg/export" (.then (config/load-settings)
                        #(files/export! (core/revive annotation) (:pkg-tag %)))
    "pkg/export-page" (.then (config/load-settings)
                             #(files/export-page! (mapv core/revive annotations)
                                                  {:url url :title title :tag (:pkg-tag %)}))
    nil))

(defn- on-message [^js msg _sender respond]
  (let [m (js->clj msg :keywordize-keys true)]
    (if-let [p (store-op m)]
      (do (-> p
              (.then #(respond #js {:ok true :value %}))
              (.catch (fn [^js e]
                        (js/console.error "tosafot store" e)
                        (respond #js {:ok false :error (.-message e) :code (.-code e)}))))
          ;; Keep the channel open for the async reply.
          true)
      (case (:type m)
        "open-options"  (do (.openOptionsPage js/chrome.runtime) false)
        "open-index"    (do (.create js/chrome.tabs #js {:url (js/chrome.runtime.getURL "notes.html")}) false)
        ;; The exported-page viewer, read here so pages can't probe for the extension's files.
        "viewer-source" (do (-> (js/fetch (js/chrome.runtime.getURL "js/viewer/viewer.js"))
                                (.then #(.text %))
                                (.then #(respond #js {:ok true :value %}))
                                (.catch (fn [^js e] (respond #js {:ok false :error (.-message e)}))))
                            true)
        false))))

(defn- open-note
  "Ask the tab's content script to open a note on the selection; Promise of whether it did."
  [^js tab]
  (-> (.sendMessage js/chrome.tabs (.-id tab) #js {:type "open-note"})
      (.then boolean)
      (.catch (constantly false))))

(defn- on-command [cmd]
  (when (= cmd "ask-selection")
    (-> (.query js/chrome.tabs #js {:active true :currentWindow true})
        (.then (fn [^js tabs] (some-> (aget tabs 0) open-note))))))

;; Toolbar button: ask about the selection, or open settings if there is none.
(defn- on-action-clicked [tab]
  (.then (open-note tab)
         #(when-not % (.openOptionsPage js/chrome.runtime))))

(defn- on-installed [^js details]
  (when (= "install" (.-reason details))
    (.openOptionsPage js/chrome.runtime)))

(defn init []
  ;; IndexedDB name from the old name; kept so saved notes survive.
  (tm/configure! {:store "snapdragon" :realm core/realm})
  (.addListener js/chrome.runtime.onConnect on-connect)
  (.addListener js/chrome.runtime.onMessage on-message)
  (.addListener js/chrome.runtime.onInstalled on-installed)
  (.addListener js/chrome.commands.onCommand on-command)
  (.addListener js/chrome.action.onClicked on-action-clicked))
