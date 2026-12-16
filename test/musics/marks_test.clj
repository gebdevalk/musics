(ns musics.marks-test
  "The marks that do more than set one level: !cresc, !decresc, !dim, !near and !far."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [musics.mu.about :as about]
            [musics.mu.eval :as e]
            [musics.mu.library]
            [musics.mu.material :as mt]
            [musics.test-support :refer [with-fresh-session]]))

(use-fixtures :each (fn [t] (with-fresh-session (t))))

(defn- notes [text]
  (filter #(= :note (:kind %)) (mt/events (peek (e/run-text [] text)))))

(defn- velocities [text] (map :velocity (notes text)))

(deftest cresc-and-dim-change-gradually
  (let [v (velocities "[!p c !cresc d e f !ff g]")] (is (apply <= v)) (is (< (first v) (nth v 2) (last v))))
  (let [v (velocities "[!f c !dim d e f !pp g]")] (is (apply >= v)) (is (> (first v) (nth v 2) (last v))))
  (is (= (velocities "[!f c !decresc d e !pp g]") (velocities "[!f c !dim d e !pp g]")))
  (is (= (velocities "[!p c !vol< d e !ff g]") (velocities "[!p c !cresc d e !ff g]"))))

(deftest a-ramp-leaves-from-the-level-set-before-it
  (let [[c d :as all] (velocities "[!vol:40 c !vol< d e f !vol:90 g]")]
    (is (= c d))
    (is (apply <= all)))
  (is (= (velocities "[!vol:40< c d !vol:90 e]") (velocities "[!vol:40 !vol< c d !vol:90 e]"))))

(deftest far-is-wetter-and-softer
  (let [cc (fn [text] (:cc (first (notes text))))]
    (is (= {91 102, 11 76} (select-keys (cc "[!far c]") [91 11])))
    (is (= {91 13} (select-keys (cc "[!near c]") [91 11])) "full expression is the channel's own")
    (is (= (velocities "[!mf !far c]") (velocities "[!mf c]")) "the dynamic is kept"))
  (is (re-find #"sets Reverb to 0.8 and sets Expression to 0.6" (str (about/report (e/fresh-state) "far")))))
