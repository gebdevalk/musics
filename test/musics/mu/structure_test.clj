(ns ^:parsing musics.mu.structure-test
  "The structure scan (brackets, ids, problems) and the parse in parts that
   uses it: the tree must be the one a parse of the whole text gives."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [instaparse.core :as insta]
            [musics.mu.grammar :as g]
            [musics.mu.structure :as st]))

(deftest groups-have-kinds-ids-and-lines
  (let [{:keys [groups problems balanced?]}
        (st/scan "[ piece: { [ s: c4 d ] [ a: e4 f ] } ^{ !mf } '[1 2] 3:2[ c8 d e ] ]")
        piece (first groups)]
    (is (and balanced? (empty? problems)))
    (is (= [:seq "piece"] ((juxt :kind :id) piece)))
    (is (= [:par :context :data :op] (map :kind (:children piece))))
    (is (= [["s" :seq] ["a" :seq]] (map (juxt :id :kind) (:children (first (:children piece))))))))

(deftest strings-and-comments-hide-brackets
  (is (empty? (:problems (st/scan "[ c4 // a ] here\n d4 /* { */ e4 ] \"[ not a bracket\""))))
  (is (= :unclosed-string (:kind (first (:problems (st/scan "[ c4 ] \"open")))))))

(deftest problems-name-the-line-and-column
  (let [p (first (:problems (st/scan "[ a: c4\n  d4\n")))]
    (is (= [:unclosed 1 1] ((juxt :kind :line :column) p))))
  (let [ps (:problems (st/scan "[ c4 }"))]
    (is (= :mismatch (:kind (first ps))))
    (is (str/includes? (:message (first ps)) "line 1")))
  (is (= :unmatched (:kind (first (:problems (st/scan "c4 ]"))))))
  (is (= :unclosed-comment (:kind (first (:problems (st/scan "[ c4 ] /* never")))))))

(deftest a-movement-with-other-parts-is-a-warning
  (let [text "[ { [a: c] [b: c] } { [a: c] [b: c] } { [a: c] [b: c] [d: c] } ]"
        {:keys [problems balanced?]} (st/scan text)]
    (is balanced? "a warning does not make the groups untrustworthy")
    (is (= [:part-count :warning] ((juxt :kind :severity) (first problems))))
    (is (str/includes? (:message (first problems)) "3 parts"))))

(deftest report-lists-problems-and-groups
  (let [out (str/join "\n" (st/report "[ a: c4 ]\n[ b: d4 ] }"))]
    (is (str/includes? out "1 problem:"))
    (is (str/includes? out "[a 1, 9]"))
    (is (str/includes? out "[b 2, 9]"))))

(deftest carve-takes-the-innermost-large-sequences
  (let [text (str "[ { [a: " (apply str (repeat 30 "c4 ")) "] [b: " (apply str (repeat 30 "d4 ")) "] } ]")
        s (st/scan text)]
    (is (= ["a" "b"] (map :id (st/carve s 50))))
    (is (empty? (st/carve s 5000)))))

(defn- spans [t]
  (if (vector? t) (cons [(first t) (insta/span t)] (mapcat spans (rest t))) []))

(defn- repo-texts []
  (for [dir ["mus" "corpus" "dev-resources/fixtures"]
        f (file-seq (io/file dir))
        :when (str/ends-with? (.getName f) ".mus")]
    [(.getPath f) (slurp f)]))

(deftest parts-parsed-side-by-side-give-the-whole-parse
  (let [parts (volatile! 0)]
    (doseq [[path text] (repo-texts)
            :let [whole (insta/parse g/parser text)
                  part (binding [g/*part-size* 40] (#'g/parse-in-parts text))]
            :when (and (not (insta/failure? whole)) part)]
      (vswap! parts inc)
      (testing path
        (is (= whole part))
        (is (= (spans whole) (spans part)) "every node keeps its position")))
    (is (pos? @parts) "some file was actually read in parts")))

(deftest parse-uses-the-parts-for-a-large-text
  (let [text (str "[ { " (apply str (for [i (range 6)] (str "[ p" i ": " (apply str (repeat 40 "c4 d8 ")) "] "))) "} ]")
        whole (binding [g/*parallel-from* Long/MAX_VALUE] (g/parse text))]
    (is (= whole (binding [g/*parallel-from* 100 g/*part-size* 100] (g/parse text))))))

(deftest a-text-that-does-not-parse-keeps-its-error
  (let [text (str "[ { [ a: " (apply str (repeat 60 "c4 ")) "] [ b: " (apply str (repeat 60 "d4 ")) " ! ] } ]")
        r #(binding [g/*parallel-from* % g/*part-size* 50] (g/parse text))]
    (is (g/failure? (r 100)))
    (is (= (select-keys (r Long/MAX_VALUE) [:line :column]) (select-keys (r 100) [:line :column])))))
