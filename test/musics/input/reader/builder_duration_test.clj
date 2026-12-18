(ns ^:parsing musics.input.reader.builder-duration-test
  "builder/written-duration keeps a running sum; it must give what
   domain/written-duration gives, whatever happened to the children."
  (:require [clojure.test :refer [deftest is]]
            [musics.domain :as d]
            [musics.input.reader.builder :as flat]))

(defn- note [dur] {:type :PITCHED :duration dur :pitches [60]})

(defn- same? [state]
  (let [c (peek (:stack state))]
    (= (d/written-duration (:repo state) c) (flat/written-duration state c))))

(deftest running-sum-follows-appends
  (let [s0 (flat/push-container (flat/initial-state "") :SEQ)
        steps (reductions flat/append-child s0 [(note 1/4) (note 1/8) (note 1/2) (note 3/8)])]
    (is (every? same? steps))
    (is (= 5/4 (flat/written-duration (last steps) (peek (:stack (last steps))))))))

(deftest a-changed-or-replaced-child-is-not-missed
  (let [s (reduce flat/append-child (flat/push-container (flat/initial-state "") :SEQ) [(note 1/4) (note 1/4)])
        _ (flat/written-duration s (peek (:stack s)))            ; sum remembered
        s' (update-in s [:stack 1 :children] #(conj (pop %) (note 1)))   ; last child replaced
        s'' (update-in s' [:stack 1 :children] #(assoc % 0 (note 1/2)))]
    (is (same? s'))
    (is (= 5/4 (flat/written-duration s' (peek (:stack s')))))
    (is (same? s''))
    (is (same? (flat/append-child s'' (note 1/16))))))

(deftest an-id-stored-later-is-counted-when-it-is
  (let [s (-> (flat/push-container (flat/initial-state "") :SEQ)
              (flat/append-child (note 1/4))
              (flat/append-child :later))]
    (is (same? s))                                            ; nothing stored under :later: 0
    (let [s' (assoc-in s [:repo :later] {:type :SEQ :id :later :children [(note 1/2)]})]
      (is (same? s'))
      (is (= 3/4 (flat/written-duration s' (peek (:stack s')))))
      (is (same? (flat/append-child s' (note 1/4)))))))
