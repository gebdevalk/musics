(ns musics.mu.across-the-water-test
  "mus/across-the-water.mus: violin, cello and piano, using the slides, the pedals and the
   distance marks -- kept as a test of them together."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [musics.midi.channels :as ch]
            [musics.midi.file :as midi-file]
            [musics.mu.eval :as e]
            [musics.mu.library]
            [musics.mu.material :as mt]
            [musics.test-support :refer [with-fresh-session]])
  (:import (javax.sound.midi ShortMessage)))

(use-fixtures :each (fn [t] (with-fresh-session (t))))

(defn- events []
  (e/run-text [] "\"mus/across-the-water.mus\" load")
  (mt/events (peek (e/run-text [] ":water R@"))))

(defn- messages
  "Every [command data1 data2] of the file evs renders to."
  [evs]
  (for [track (.getTracks (midi-file/events->sequence evs 0))
        i     (range (.size track))
        :let  [m (.getMessage (.get track i))]
        :when (instance? ShortMessage m)]
    [(.getCommand m) (.getData1 m) (.getData2 m)]))

(deftest the-three-parts-end-together
  (let [parts (group-by :path (filter #(#{:note :rest} (:kind %)) (events)))]
    (is (= 3 (count parts)))
    (is (= #{12} (set (for [[_ evs] parts] (:onset (last evs))))) "the last rest, after 12 bars")))

(deftest the-pedals-slides-and-distance-are-heard
  (let [evs  (events)
        msgs (messages evs)
        ccs  (fn [n] (set (for [[c d v] msgs :when (and (= c ShortMessage/CONTROL_CHANGE) (= d n))] v)))]
    (is (= #{40 42 0} (set (map :program (filter #(= :note (:kind %)) evs))))
        "violin, cello, piano")
    (doseq [n [ch/pedal-cc ch/sostenuto-cc ch/soft-cc]]
      (is (contains? (ccs n) 127) (str "controller " n)))
    (is (< 3 (count (ccs ch/reverb-cc))) "the violin drifts off and comes back")
    (is (some (fn [[c _ _]] (= c ShortMessage/PITCH_BEND)) msgs) "the portamentos")))
