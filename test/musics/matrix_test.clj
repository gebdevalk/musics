(ns musics.matrix-test
  (:require [clojure.test :refer [deftest is]]
            [musics.matrix :as m]
            [musics.pattern :as p]))

(def ^:private kick 36) (def ^:private snare 38) (def ^:private hat 42)

(defn- example
  "The pattern drawn for the design: a measure of 4/4."
  []
  (-> (p/pattern "4/4" 1)
      (p/add-track :hhc) (p/add-track :snare) (p/add-track :kick)
      (assoc-in [:tracks hat :values]   "x.x.x.x.x.x.x.x.")
      (assoc-in [:tracks snare :values] "....x.......>...")
      (assoc-in [:tracks kick :values]  "x.......x..-....")))

(deftest the-realised-form-has-time-first
  (let [cols (m/realise (example))]
    (is (= 16 (alength cols)))
    (is (= [[[36 0] [42 0]] [] [[42 0]] [] [[38 0] [42 0]] [] [[42 0]] []
            [[36 0] [42 0]] [] [[42 0]] [[36 -20]] [[38 20] [42 0]] [] [[42 0]] []]
           (m/steps cols))
        "the design as drawn: sound and dynamic offset, the sounds in the order of their keys")
    (is (= [36 0 42 0] (vec (aget cols 0))) "a step is a byte array of pairs")
    (is (= 2 (m/sounds cols 12)))
    (is (= [38 20] [(m/sound-at cols 12 0) (m/dynamic-at cols 12 0)]))
    (is (and (identical? m/silence (aget cols 1)) (identical? m/silence (aget cols 13)))
        "every empty step is the one array")
    (is (= 13 (reduce + (map #(m/sounds cols %) (range 16)))) "a sound for each cell that sounds")))

(deftest every-kind-of-cell-has-its-dynamic
  (let [pat (-> (p/pattern "4/4" 1) (p/add-track :kick) (assoc-in [:tracks kick :values] "x>^-............"))]
    (is (= [[[36 0]] [[36 20]] [[36 40]] [[36 -20]]] (take 4 (m/steps (m/realise pat)))))))

(deftest an-empty-pattern-is-all-silence
  (let [cols (m/realise (p/pattern "3/4" 2))]
    (is (= 24 (alength cols)))
    (is (every? #(identical? m/silence %) cols))))

(deftest a-track-of-the-wrong-length-is-refused
  (is (thrown? Exception (m/realise (assoc-in (p/add-track (p/pattern "4/4" 1) :kick) [:tracks kick :values] "x.x")))))

(deftest a-long-pattern-realises-quickly
  (let [pat (reduce (fn [pat k] (assoc-in (p/add-track pat k) [:tracks k :values]
                                          (apply str (take 1024 (cycle "x..")))))
                    (assoc (p/pattern "4/4" 64) :length 1024)
                    (range 35 82))
        t0   (System/nanoTime)
        cols (m/realise pat)
        ms   (/ (- (System/nanoTime) t0) 1e6)]
    (is (= 1024 (alength cols)))
    (is (= 47 (m/sounds cols 0)))
    (is (< ms 500) (str "47 rows x 1024 steps in " ms " ms"))))

(deftest the-levels-are-a-ladder-at-the-default-volume
  (is (= {\- 30 \x 50 \> 70 \^ 90} p/cell-level))
  (is (= 50 p/default-volume))
  (is (= {\- -20 \x 0 \> 20 \^ 40} p/cell-dynamic))
  (is (= [38 64 89 114] (map #(Math/round (* 1.27 %)) [30 50 70 90])) "as velocities, a step of 25 or so")
  (is (apply < (map p/cell-level [\- \x \> \^])) "quiet to loud"))
