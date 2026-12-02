(ns musics.matrix-test
  (:require [clojure.test :refer [deftest is testing]]
            [musics.matrix :as m]
            [musics.pattern :as p]))

(def ^:private kick 36) (def ^:private snare 38) (def ^:private hat 42)

(defn- example
  "The pattern drawn for the design: a measure of 4/4."
  []
  (as-> (m/matrix 16) x
    (reduce #(m/set-cell %1 hat %2 1) x (range 0 16 2))
    (m/set-cell x snare 4 1) (m/set-cell x snare 12 2)
    (m/set-cell x kick 0 1) (m/set-cell x kick 8 1) (m/set-cell x kick 11 4)))

(deftest the-matrix-keeps-only-its-rows-in-use
  (let [x (example)]
    (is (= [36 38 42] (m/row-numbers x)))
    (is (= [1 0 0 0 0 0 0 0 1 0 0 4 0 0 0 0] (m/row x kick)))
    (is (= 0 (m/cell x 50 3)) "a row not in use is nothing")
    (is (= 4 (m/cell x kick 11)))
    (is (= (vec (repeat 16 0)) (m/row x 50)))))

(deftest a-change-copies-one-row-and-leaves-the-matrix-as-it-was
  (let [a (example)
        b (m/set-cell a snare 5 3)]
    (is (= 0 (m/cell a snare 5)))
    (is (= 3 (m/cell b snare 5)))
    (is (identical? (get-in a [:rows kick]) (get-in b [:rows kick])) "the other rows are shared")
    (is (not (identical? (get-in a [:rows snare]) (get-in b [:rows snare]))))
    (is (m/same? a (m/set-cell a snare 5 0)) "a row of nothing does not matter")
    (is (not (m/same? a b)))
    (is (m/same? a (example)) "same cells, not the same arrays")))

(deftest a-matrix-refuses-what-does-not-fit
  (is (thrown? Exception (m/matrix 0)))
  (is (thrown? Exception (m/cell (m/matrix 4) 36 4)))
  (is (thrown? Exception (m/set-cell (m/matrix 4) 36 -1 1)))
  (is (thrown? Exception (m/set-cell (m/matrix 4) 200 0 1)))
  (is (thrown? Exception (m/set-cell (m/matrix 4) 36 0 128))))

(deftest the-realised-form-has-time-first
  (let [cols (m/realise (example))]
    (is (= 16 (alength cols)))
    (is (= [[[36 0] [42 0]] [] [[42 0]] [] [[38 0] [42 0]] [] [[42 0]] []
            [[36 0] [42 0]] [] [[42 0]] [[36 -20]] [[38 5] [42 0]] [] [[42 0]] []]
           (m/steps cols))
        "the design as drawn: sound and dynamic offset, the rows in order")
    (is (= [36 0 42 0] (vec (aget cols 0))) "a step is a byte array of pairs")
    (is (= 2 (m/sounds cols 12)))
    (is (= [38 5] [(m/sound-at cols 12 0) (m/dynamic-at cols 12 0)]))
    (is (and (identical? m/silence (aget cols 1)) (identical? m/silence (aget cols 13))) "every empty step is the one array")
    (is (= 13 (reduce + (map #(m/sounds cols %) (range 16)))) "a sound for each cell that sounds")))

(deftest the-dynamics-are-a-table-of-codes
  (is (= [nil 0 5 10 -20] m/drum-dynamics))
  (let [x (m/set-cell (m/matrix 2) 60 1 7)]
    (is (= [[] [[60 -3]]] (m/steps (m/realise x [nil 0 0 0 0 0 0 -3]))) "any table: a cell can be any number")
    (is (thrown? Exception (m/realise x)) "a code the table has no dynamic for is refused")))

(deftest a-pattern-becomes-a-matrix
  (let [pat (-> (p/pattern "4/4" 1)
                (p/set-pattern-cell :kick 0 \x) (p/set-pattern-cell :kick 8 \x) (p/set-pattern-cell :kick 11 \-)
                (p/set-pattern-cell :snare 4 \x) (p/set-pattern-cell :snare 12 \>)
                (p/set-pattern-cell :hhc 0 \x))
        x   (m/from-pattern pat)]
    (is (= 16 (m/length x)))
    (is (= [1 0 0 0 0 0 0 0 1 0 0 4 0 0 0 0] (m/row x (p/drum-key :kick))))
    (is (= [[(p/drum-key :kick) 0] [(p/drum-key :hhc) 0]] (first (m/steps (m/realise x)))))
    (testing "the same notes the engine plays from the pattern"
      (is (= [[(p/drum-key :snare) 5]] (nth (m/steps (m/realise x)) 12))))))

(deftest a-long-matrix-realises-quickly
  (let [x (reduce (fn [x [k t]] (m/set-cell x k t 1))
                  (m/matrix 1024)
                  (for [k (range 35 82) t (range 0 1024 3)] [k t]))
        t0 (System/nanoTime)
        cols (m/realise x)
        ms (/ (- (System/nanoTime) t0) 1e6)]
    (is (= 1024 (alength cols)))
    (is (= 47 (m/sounds cols 0)))
    (is (< ms 500) (str "47 rows x 1024 steps in " ms " ms"))))
