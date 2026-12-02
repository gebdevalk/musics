(ns ^:repl musics.grid-test
  "The pattern words, run as mu runs them."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [musics.input.reader.builder :as builder]
            [musics.mu :as mu]
            [musics.mu.eval :as e]
            [musics.mu.material :as mt]
            [musics.repo :as repo]
            [musics.events :as ev]
            [musics.test-support :refer [with-fresh-registries]]))

(defn- fresh [t]
  (let [saved @e/state]
    (try
      (with-fresh-registries
        (reset! e/state (assoc (e/fresh-state) :ns (:ns saved)))
        (repo/commit-node! :ROOT (get (:repo (builder/empty-session)) :ROOT))
        (t))
      (finally (reset! e/state saved)))))

(use-fixtures :each fresh)

(defn- run [& lines]
  (let [more (atom lines)]
    (with-out-str (mu/run-loop (fn [_] (let [l (first @more)] (swap! more rest) l))))))

(defn- drums [id n]
  (->> (ev/events (repo/registry) id) (filter #(= :drum (:kind %))) (take n)
       (map (juxt :onset (comp first :pitches))) vec))

(deftest a-grid-is-made-filled-and-shown
  (let [out (run "\"4/4\" 1 grid \"kick\" \"x.......x.......\" track \"snare\" \"....x.......x...\" track .s")]
    (is (str/includes? out "pattern 4/4, 1 measure"))
    (is (str/includes? out "sna  |....x.......x...|") "the tracks from the top by family")
    (is (str/includes? out "bd1  |x.......x.......|"))
    (is (< (.indexOf out "sna") (.indexOf out "bd1")) "snares above kicks")))

(deftest a-measure-goes-round-the-pattern
  (let [out (run "\"4/4\" 2 grid \"kick\" \"x...|x...|x...|x...\" track .s")]
    (is (str/includes? out "|x...x...x...x...|x...x...x...x...|"))))

(deftest cells-are-set-one-by-one-and-a-track-taken-away
  (let [out (run "\"4/4\" 1 grid \"snare\" 4 \">\" cell \"snare\" 12 \"-\" cell .s")]
    (is (str/includes? out "....>.......-...")))
  (let [out (run "\"4/4\" 1 grid \"kick\" 0 \"x\" cell \"kick\" untrack .s")]
    (is (str/includes? out "(no tracks)"))))

(deftest hex-reads-a-rhythm
  (is (str/includes? (run "\"4/4\" 1 grid \"kick\" \"x...x...x...x...\" track \"kick\" hex .s") "8888"))
  (is (str/includes? (run "\"4/4\" 2 grid \"snare\" \"....x.......x...\" track \"snare\" hex .s") "08080808")
      "a digit for each four cells, the pattern's measures one after the other"))

(deftest a-pattern-is-stored-and-plays-like-music
  (run "\"4/4\" 1 grid \"kick\" \"x...x...x...x...\" track :beat R!")
  (is (= [[0 36] [1/4 36] [1/2 36] [3/4 36]] (drums :beat 99)))
  (run ":beat R@ 2 times :twice R!")
  (is (= 8 (count (drums :twice 99))) "a repeat repeats it")
  (let [out (run ":beat R@ .s")]
    (is (str/includes? out "pattern 4/4, 1 measure"))))

(deftest what-does-not-fit-is-refused-saying-why
  (testing "a bad meter"
    (is (str/includes? (run "\"3/32\" grid") "sixteenths")))
  (testing "cells that do not go round"
    (is (str/includes? (run "\"4/4\" 1 grid \"kick\" \"x..\" track") "go round")))
  (testing "a character that is no cell"
    (is (str/includes? (run "\"4/4\" 1 grid \"kick\" \"x..z\" track") "no cell")))
  (testing "a drum that is none"
    (is (str/includes? (run "\"4/4\" 1 grid \"cowbellz\" \"x...\" track") "no drum")))
  (testing "not a pattern"
    (is (str/includes? (run "[c d] \"kick\" \"x...\" track") "needs a drum pattern")))
  (testing "a step outside the pattern"
    (is (str/includes? (run "\"4/4\" 1 grid \"kick\" 99 \"x\" cell") "outside"))))

(deftest a-pattern-can-sound-and-has-words-help
  (run "\"4/4\" 1 grid \"kick\" \"x...\" track :beat R!")
  (is (some? (mt/sounding! "play" (mt/fetch :beat))) "not refused as a bundle")
  (is (str/includes? (run "\"grid\" help") "grid") "the word is listed")
  (is (str/includes? (run "\"track\" see") "x d cells")))

(deftest a-grid-is-one-measure-unless-told
  (is (str/includes? (run "\"4/4\" grid .s") "pattern 4/4, 1 measure"))
  (is (str/includes? (run "\"3/4\" grid \"kick\" \"x...\" track .s") "|x...x...x...|"))
  (is (str/includes? (run "\"4/4\" 3 grid .s") "3 measures")))
