(ns tosafot.index-test
  (:require [clojure.test :refer [deftest is testing]]
            [tosafot.core :as core]
            [tosafot.index :as index]))

(defn- ann [url quote start updated & texts]
  {:annotation/url url :annotation/title (str "T " url) :annotation/updated updated
   :annotation/target {:quote {:exact quote} :pos {:start start}}
   :annotation/thread (mapv #(core/message {:type :human} % :kind :comment) texts)})

(deftest site-test
  (is (= "example.org" (index/site "https://www.Example.org/a?b#c")))
  (is (= "localhost" (index/site "http://localhost:8080/x")))
  (is (= "files" (index/site "file:///Users/me/a.html"))))

(deftest matches-test
  (let [a (ann "https://x.org/p" "Curry-Howard says" 0 1 "about Lean")]
    (is (index/matches? "" a))
    (is (index/matches? "curry lean" a))
    (is (index/matches? "x.org" a))
    (is (not (index/matches? "curry haskell" a)))))

(deftest pages-test
  (let [anns [(ann "https://x.org/p" "second" 50 10 "b")
              (ann "https://x.org/p" "first" 5 20 "a")
              (ann "https://www.y.org/q" "other" 0 30 "c")]]
    (testing "newest page first, notes in page order"
      (let [ps (index/pages anns {})]
        (is (= ["https://www.y.org/q" "https://x.org/p"] (map :url ps)))
        (is (= ["first" "second"] (map #(get-in % [:annotation/target :quote :exact]) (:notes (second ps)))))
        (is (= 20 (:updated (second ps))))))
    (testing "site filter and query"
      (is (= ["https://www.y.org/q"] (map :url (index/pages anns {:site-filter "y.org"}))))
      (is (= [1] (map (comp count :notes) (index/pages anns {:query "second"})))))
    (testing "sites by count"
      (is (= [["x.org" 2] ["y.org" 1]] (index/sites anns))))))

(deftest fragment-url-test
  (is (= "https://x.org/p#:~:text=Curry%2DHoward%20says"
         (index/fragment-url "https://x.org/p#old" "Curry-Howard  says")))
  (is (= "file:///a.html" (index/fragment-url "file:///a.html" "x"))))
