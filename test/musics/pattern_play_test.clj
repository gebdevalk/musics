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

(defn- store! [id pat & [times]]
  (repo/commit-node! id (d/pattern-node id nil pat times)))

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
  (store! :beat (floor-pattern) 1)
  (is (= [[0 kick] [1/4 snare] [1/2 kick] [3/4 snare]] (hits :beat 99))
      "a sixteenth for each cell, a hit where a cell sounds"))

(deftest a-pattern-repeats-unless-told-how-often
  (store! :beat (floor-pattern))
  (is (= [[0 kick] [1/4 snare] [1/2 kick] [3/4 snare] [1 kick] [5/4 snare]] (hits :beat 6)) "round for ever")
  (store! :once (floor-pattern) 1)
  (is (= 4 (count (hits :once 99))))
  (store! :twice (floor-pattern) 2)
  (is (= 8 (count (hits :twice 99)))))

(deftest the-cells-set-the-dynamic
  (store! :beat (floor-pattern) 1)
  (let [vel (into {} (map (juxt (juxt :onset (comp first :pitches)) :velocity))
                  (filter #(= :drum (:kind %)) (ev/events (repo/registry) :beat)))
        v   (fn [o k] (get vel [o k]))]
    (is (< (v 3/4 snare) (v 0 kick) (v 1/4 snare)) "a ghost note softer than a hit, an accent louder")))

(deftest a-pattern-is-as-long-as-its-measures
  (store! :three (-> (p/pattern "3/4" 2) (p/set-pattern-cell :kick 0 \x) (p/set-pattern-cell :kick 12 \x)) 1)
  (is (= [[0 kick] [3/4 kick]] (hits :three 99)) "3/4 is twelve cells a measure")
  (is (= 3/2 (d/part-duration (repo/current :three)))))

(deftest a-stored-pattern-survives-saving-and-loading
  (store! :beat (floor-pattern) 2)
  (let [edn (persist/repo->edn @(repo/registry) {})
        back (:repo (persist/edn->repo edn))]
    (is (= (select-keys (repo/current :beat) [:type :id :meter :measures :length :tracks :duration :times])
           (select-keys (get back :beat) [:type :id :meter :measures :length :tracks :duration :times])))))
