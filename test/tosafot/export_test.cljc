(ns tosafot.export-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [tosafot.core :as core]
            [tosafot.export :as export]))

(def llm {:type :llm :provider "Anthropic" :model "claude-x"})

(defn- ann [start & thread]
  (assoc (core/new-annotation {:url "https://x.org/a" :title "A"
                               :target {:quote {:exact "passage"} :pos {:start start :end (+ start 7)}}})
         :annotation/thread (vec thread)))

(deftest who-test
  (is (= "Note" (export/who (core/message {:type :human} "n" :kind :comment) "Ada")))
  (is (= "Ada" (export/who (core/message {:type :human} "q" :kind :ask) "Ada")))
  (is (= "Annotator" (export/who (core/message {:type :human} "q" :kind :ask) nil)))
  (is (= "claude-x" (export/who (core/message llm "a" :status :done) "Ada")))
  (is (= "AI" (export/who (core/message {:type :llm} "a" :status :done) "Ada"))))

(deftest export-note-test
  (testing "empty and failed-only threads are dropped"
    (is (nil? (export/export-note (ann 0) {})))
    (is (nil? (export/export-note (ann 0 (core/message llm "" :status :error)) {}))))
  (let [a (-> (ann 5 (core/message {:type :human} "Why?" :kind :ask :instructions "secret")
                   (core/message llm "Because." :status :done)
                   (core/message llm "" :status :error)
                   (core/message {:type :human} "Hm." :kind :comment))
              (assoc :annotation/offset {:dx 10 :dy -4} :annotation/hidden? true))
        n (export/export-note a {:author "Ada" :render #(str "<p>" % "</p>")})]
    (is (= (str (:annotation/id a)) (:id n)))
    (is (= {:dx 10 :dy -4} (:offset n)))
    (is (:hidden? n))
    (testing "ends in a comment, so opens compact"
      (is (:compact? n)))
    (is (= ["Ada" "claude-x" "Note"] (map :who (:thread n))) "failed answer dropped")
    (is (= "<p>Because.</p>" (:html (second (:thread n)))))
    (is (= {:type :human :name "Ada"} (:author (first (:thread n)))))
    (is (not (str/includes? (pr-str n) "secret")) "hidden instructions stay out")))

(deftest build-test
  (let [msg (core/message {:type :human} "c" :kind :comment)
        d (export/build [(ann 50 msg) (ann 0) (ann 10 msg)]
                        {:author "  " :source {:url "https://x.org/a" :title "A"}
                         :tool {:name "Tosafot" :version "0.9.0"}})]
    (is (= export/version (:export/version d)))
    (is (nil? (:export/author d)) "blank author is nil")
    (is (= [10 50] (map #(get-in % [:target :pos :start]) (:export/notes d))) "page order, empty dropped")
    (is (nil? (:html (first (:thread (first (:export/notes d)))))) "no render, no html")))

(deftest script-json-test
  (is (= "{\"t\":\"\\u003c/script>\\u003c!--\"}" (export/script-json "{\"t\":\"</script><!--\"}"))))

(deftest filename-test
  (is (= "propositions-as-types-lean-tosafot.html" (export/filename "Propositions as Types — Lean!")))
  (is (= "page-tosafot.html" (export/filename "")))
  (is (= "page-tosafot.html" (export/filename nil)))
  (is (= 60 (count (str/replace (export/filename (apply str (repeat 100 "a"))) "-tosafot.html" "")))))

(deftest reply-filename-test
  (is (= "lean-tosafot-bob-smith.html" (export/reply-filename "Lean" "Bob Smith")))
  (is (= "lean-tosafot.html" (export/reply-filename "Lean" " "))))

(defn- reply [id reader text]
  (export/reply-message {:id id :reader reader :text text :created "2026-12-08T00:00:00.000Z"}))

(deftest replies-test
  (let [data {:export/author "Ada"
              :export/notes [{:id "n1" :thread [{:id "m1" :who "Ada" :author {:type "human" :name "Ada"}}
                                                {:id "m2" :who "AI" :author {:type "llm" :name "x"}}]}]}
        d (-> data
              (export/add-reply {:id "n1"} (reply "r1" "Bob" "Disagree."))
              (export/add-reply {:id "n2" :target {:quote {:exact "q"}} :reply? true}
                                (reply "r2" "Carol" "New note."))
              (export/add-reply {:id "n1"} (reply "r3" "Ada" "Fair.")))]
    (is (= ["m1" "m2" "r1" "r3"] (map :id (:thread (first (:export/notes d))))))
    (is (= "comment" (:kind (get-in d [:export/notes 0 :thread 2]))))
    (is (= {:quote {:exact "q"}} (get-in d [:export/notes 1 :target])))
    (is (= ["Bob" "Carol"] (export/contributors d)) "annotator and models aren't contributors")
    (testing "removing replies"
      (let [d (-> d (export/remove-reply "n1" "r1") (export/remove-reply "n1" "m1"))]
        (is (= ["m1" "m2" "r3"] (map :id (:thread (first (:export/notes d))))) "only replies go")
        (is (= ["n1"] (map :id (:export/notes (export/remove-reply d "n2" "r2"))))
            "a reader's note goes with its last reply")))))
