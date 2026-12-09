(ns tosafot.snapshot
  "The current page as a standalone HTML file: its rendered DOM without scripts, plus the
  exported notes and the viewer that shows them."
  (:require [clojure.string :as str]
            [tosafot.export :as export]))

(def ^:private strip-selector
  (str/join ", " ["tosafot-host" "script" "style[data-tosafot]"
                  "meta[http-equiv='Content-Security-Policy' i]"
                  "meta[charset]" "meta[http-equiv='Content-Type' i]"
                  "link[rel~='modulepreload' i]" "link[rel~='preload' i][as='script' i]"]))

(defn data-json
  "Export data as JSON for a <script> element. Keys keep their namespace (\"export/notes\")."
  [data]
  (export/script-json (js/JSON.stringify (clj->js data :keyword-fn #(subs (str %) 1)))))

(defn- script-js
  "JavaScript made safe inside an inline <script>."
  [js]
  (str/replace js #"(?i)</script" "<\\/script"))

(defn- script-el [attrs text]
  (let [el (js/document.createElement "script")]
    (doseq [[k v] attrs] (.setAttribute el (name k) v))
    (set! (.-textContent el) text)
    el))

(defn- copy-cssom-rules!
  "Style elements filled through the CSSOM (as CSS-in-JS libraries do) have rules but no text;
  write their rules into the clone's matching elements, since no script will re-add them."
  [^js clone]
  (let [live (array-seq (js/document.querySelectorAll "style"))
        copies (array-seq (.querySelectorAll clone "style"))]
    (doseq [[^js l ^js c] (map vector live copies)
            :when (and (str/blank? (.-textContent l)) (.-sheet l))]
      (try (set! (.-textContent c)
                 (str/join "\n" (map #(.-cssText %) (array-seq (.. l -sheet -cssRules)))))
           (catch :default _ nil)))))

(defn page-html
  "The page as one HTML document, with `data` (from tosafot.export/build) embedded for
  `viewer-js` to show."
  [data viewer-js]
  (let [doc (.cloneNode js/document.documentElement true)]
    (copy-cssom-rules! doc)
    (doseq [^js el (array-seq (.querySelectorAll doc strip-selector))]
      (.remove el))
    (let [head (or (.querySelector doc "head")
                   (doto (js/document.createElement "head") (->> (.prepend doc))))]
      ;; Relative links and images resolve against the original page.
      (when-not (.querySelector doc "base[href]")
        (.prepend head (doto (js/document.createElement "base") (.setAttribute "href" js/location.href))))
      (.prepend head (doto (js/document.createElement "meta") (.setAttribute "charset" "utf-8"))))
    (.append (or (.querySelector doc "body") doc)
             (script-el {:type "application/json" :id "tosafot-export"} (data-json data))
             (script-el {} (script-js viewer-js)))
    (str "<!DOCTYPE html>\n" (.-outerHTML doc))))

(defn resaved-html
  "This exported page, as served, with its embedded notes replaced by `data`: for the viewer
  to save a copy with a reader's replies. The viewer's own additions are left out."
  [data]
  (let [doc (.cloneNode js/document.documentElement true)]
    (doseq [^js el (array-seq (.querySelectorAll doc "tosafot-host, style[data-tosafot]"))]
      (.remove el))
    (when-let [^js el (.querySelector doc "#tosafot-export")]
      (set! (.-textContent el) (data-json data)))
    (str "<!DOCTYPE html>\n" (.-outerHTML doc))))

(defn download!
  "Save `html` as a file named `filename` through the browser's downloads."
  [filename html]
  (let [url (js/URL.createObjectURL (js/Blob. #js [html] #js {:type "text/html;charset=utf-8"}))
        a (js/document.createElement "a")]
    (set! (.-href a) url)
    (set! (.-download a) filename)
    (.click a)
    (js/setTimeout #(js/URL.revokeObjectURL url) 30000)))
