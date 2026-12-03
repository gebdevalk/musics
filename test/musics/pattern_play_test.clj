(ns ^:engine musics.pattern-play-test
  "A drum pattern as a part the engine plays: its cells in time, its layers, its dynamics, its repeat."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [musics.test-support :refer [with-fresh-session]]
            [musics.repo :as repo]
            [musics.domain :as d]
            [musics.events :as ev]
            [musics.persist :as persist]
            [musics.pattern :as p]))

(use-fixtures :each (fn [f] (with-fresh-session (f))))

(defn- store! [id pat]
  (repo/commit-node! id (d/pattern-node id nil pat)))

(defn- hits
  "The first n drum events of part id as [onset key], in time order."
  [id n]
  (->> (ev/events (repo/registry) id)
       (filter #(= :drum (:kind %)))
       (take n)
       (map (juxt :onset (comp first :pitches)))
       (sort-by (juxt first second))
       vec))

(def ^:private kick (p/drum-key :kick))
(def ^:private snare (p/drum-key :snare))

(defn- floor-pattern []
  (-> (p/pattern "4/4" 1)
      (p/set-pattern-cell :kick 0 \x) (p/set-pattern-cell :kick 8 \x)
      (p/set-pattern-cell :snare 4 \>) (p/set-pattern-cell :snare 12 \-)))

(deftest a-pattern-plays-its-cells-in-time
  (store! :beat (floor-pattern))
  (is (= [[0 kick] [1/4 snare] [1/2 kick] [3/4 snare]] (hits :beat 99))
      "a sixteenth for each cell, a hit where a cell sounds"))

(deftest a-pattern-plays-once
  (store! :beat (floor-pattern))
  (is (= 4 (count (hits :beat 99))) "once, as any part does")
  (is (nil? (:times (repo/current :beat))) "no repeat of its own"))

(deftest a-repeat-around-a-pattern-repeats-it-and-nests
  (let [pat (d/pattern-node nil nil (floor-pattern))]
    (repo/commit-node! :r (d/iterator :REPEAT :r nil pat {:count 3}))
    (is (= 12 (count (hits :r 99))) "repeat 3")
    (is (= [0 1/2 1 3/2 2 5/2] (map first (filter #(= kick (second %)) (hits :r 99))))
        "a pass a measure")
    (repo/commit-node! :rr (d/iterator :REPEAT :rr nil
                                       {:type :SEQ :id nil :children [(d/iterator :REPEAT nil nil pat {:count 2})]}
                                       {:count 2}))
    (is (= 16 (count (hits :rr 99))) "repeat 2 of repeat 2")))

(deftest the-cells-set-the-dynamic
  (store! :beat (floor-pattern))
  (let [vel (into {} (map (juxt (juxt :onset (comp first :pitches)) :velocity))
                  (filter #(= :drum (:kind %)) (ev/events (repo/registry) :beat)))
        v   (fn [o k] (get vel [o k]))]
    (is (< (v 3/4 snare) (v 0 kick) (v 1/4 snare)) "a ghost note softer than a hit, an accent louder")))

(deftest a-pattern-is-as-long-as-its-measures
  (store! :three (-> (p/pattern "3/4" 2) (p/set-pattern-cell :kick 0 \x) (p/set-pattern-cell :kick 12 \x)))
  (is (= [[0 kick] [3/4 kick]] (hits :three 99)) "3/4 is twelve cells a measure")
  (is (= 3/2 (d/part-duration (repo/current :three)))))

(deftest a-stored-pattern-survives-saving-and-loading
  (store! :beat (floor-pattern))
  (let [edn (persist/repo->edn @(repo/registry) {})
        back (:repo (persist/edn->repo edn))]
    (is (= (select-keys (repo/current :beat) [:type :id :meter :length :children])
           (select-keys (get back :beat) [:type :id :meter :length :children])))))

(deftest rows-that-sound-at-one-step-sound-together
  (store! :both (-> (p/pattern "4/4" 1) (p/set-pattern-cell :kick 0 \x) (p/set-pattern-cell :hhc 0 \x)
                    (p/set-pattern-cell :hhc 4 \x)))
  (let [evs (filter #(#{:drum :rest} (:kind %)) (ev/events (repo/registry) :both))]
    (is (= [:drum :drum :rest :rest :rest :drum] (take 6 (map :kind evs))) "an empty step is a rest")
    (is (= (:t (first evs)) (:t (second evs))) "the two at the same moment")
    (is (< (:t (second evs)) (:t (nth evs 5))) "the next hit later")
    (is (= [0 0 1/16 1/8 3/16 1/4] (take 6 (map :onset evs))) "the rests and the next hit where the steps put them"))
  (testing "each step is announced by its cell, in time with what it plays"
    (let [cells (filter #(= :cell (:kind %)) (ev/events (repo/registry) :both))]
      (is (= (range 16) (map :cell cells)))
      (is (every? #(= :both (:id %)) cells))
      (is (= (map #(/ % 16) (range 16)) (map :onset cells))))))

(deftest a-pattern-goes-round-bar-by-bar
  (store! :two (-> (p/pattern "4/4" 2) (p/set-pattern-cell :kick 0 \x) (p/set-pattern-cell :kick 16 \x)))
  (is (= [[0 kick] [1 kick]] (hits :two 99)) "the second measure starts on its own bar")
  (is (= [2 2] [(count (hits :two 99)) (p/measures (repo/current :two))])))

(deftest the-four-levels-are-heard-as-the-ladder-at-the-default-volume
  (store! :ladder (-> (p/pattern "4/4" 1) (p/add-track :kick) (p/set-track-values :kick "-x>^............")))
  (is (= [38 64 89 114]
         (->> (ev/events (repo/registry) :ladder) (filter #(= :drum (:kind %))) (map :velocity)))
      "ghost, hit, accent, marcato"))
