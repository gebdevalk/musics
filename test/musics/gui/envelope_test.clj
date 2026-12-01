(ns ^:repl musics.gui.envelope-test
  "The drawing of an envelope as data (musics.gui.envelope), and where the windows draw one."
  (:require [clojure.test :refer [deftest is testing]]
            [musics.domain.context :as c]
            [musics.gui.components :as ui]
            [musics.gui.core :as core]
            [musics.gui.envelope :as env]
            [musics.gui.state :as gs]
            [musics.mu.store :as store]
            [musics.test-support :refer [with-fresh-session]]))

(defn- envelope [& pts]
  (c/envelope-from (map (fn [[t v ip]] {:time t :value v :ip ip}) pts)))

(deftest the-points-of-an-envelope-in-time-order
  (is (= [[0 3 :step] [4 9 :lin-up]] (env/points (envelope [4 9 :lin-up] [0 3 :step]))))
  (is (true? (env/numeric? [[0 3 :step] [1 4.5 :step]])))
  (is (false? (env/numeric? [[0 3 :step] [1 :a :step]]))))

(deftest the-line-is-what-the-engine-reads
  (testing "a step is flat to the next point, then a jump; the last value is held"
    (is (= [[0 3] [4 3] [4 9] [6 9]] (env/line [[0 3 :step] [4 9 :step]] 6))))
  (testing "a linear ramp is straight, a fixed point is a step"
    (is (= [[0 3] [4 9] [4 9] [6 9]] (env/line [[0 3 :lin-up] [4 9 :fixed]] 6))))
  (testing "a smooth ramp is sampled with the very easing the envelope samples with"
    (let [l (env/line [[0 0 :smooth] [4 8 :step]] 4)
          e (envelope [0 0 :smooth] [4 8 :step])]
      (is (< 10 (count l)))
      (is (every? (fn [[t v]] (< (Math/abs (- v (c/env-get e t))) 1e-9)) l) "every point of it is on the envelope")))
  (testing "a single point is a flat line"
    (is (= [[0 5] [1 5]] (env/line [[0 5 :fixed]] 1)) "held from the point to the end")))

(deftest the-bounds-cover-the-points-or-the-keys-range
  (is (= {:t-max 4.8 :v-min 0 :v-max 100} (update (env/bounds [[0 20 :step] [4 90 :step]] 0 100) :t-max double)))
  (let [b (env/bounds [[0 20 :step] [4 80 :step]])]
    (is (< (:v-min b) 20)) (is (> (:v-max b) 80)) "a tenth wider each way")
  (is (= {:t-max 1.0} (select-keys (env/bounds [[0 5 :step]]) [:t-max])) "one whole note for a single point at 0")
  (let [b (env/bounds [[0 5 :step] [2 5 :step]])]
    (is (< (:v-min b) 5 (:v-max b)) "a flat line is in the middle")))

(deftest the-layout-puts-a-higher-value-higher-in-the-box
  (let [pts [[0 0 :lin-up] [4 100 :step]]
        {:keys [line dots]} (env/layout pts {:width 100 :height 50 :margin 5} {:t-max 4 :v-min 0 :v-max 100})]
    (is (= [[5.0 45.0] [95.0 5.0]] dots) "the first at the bottom left, the second at the top right")
    (is (every? #(<= 5 % 95) (take-nth 2 line)) "inside the margin in x")
    (is (every? #(<= 5 % 45) (take-nth 2 (rest line))) "and in y")))

(deftest the-component-is-a-pane-with-a-line-and-a-dot-for-each-point
  (let [v (ui/envelope-view {:pts [[0 3 :step] [4 9 :step] [6 5 :step]] :v-lo 0 :v-hi 10})]
    (is (= :pane (:fx/type v)))
    (is (= [:polyline :circle :circle :circle] (map :fx/type (:children v))))
    (is (true? (:mouse-transparent v)) "read only: a click goes to the row")))

(deftest a-part-with-a-value-that-changes-draws-it-in-its-row
  (with-fresh-session
    (let [saved @gs/*state]
      (try
        (store/read! "[verse: !vol:50< c4 !vol:90 d4 e4]")
        (gs/watch! "verse")
        (let [entry (get-in @gs/*state [:watched :verse])
              pts   (get-in entry [:envelopes :volume])]
          (is (some? pts) "volume changes over the part")
          (is (< 1 (count pts)))
          (let [rows (#'core/param-rows :verse entry)
                vol  (first (filter #(= :volume (get-in % [:on-mouse-clicked :key])) (filter #(= :h-box (:fx/type %)) rows))) ]
            (is (some #(= :pane (:fx/type %)) (:children vol)) "a drawing where the bar was")
            (is (not-any? #(= :slider (:fx/type %)) (:children vol)))
            (is (= :open-popup (get-in vol [:on-mouse-clicked :event/type])) "a click still opens the editor"))
          (is (nil? (get-in entry [:envelopes :Tempo])) "a value that does not change has none")
          (is (some? (first (filter #(= :slider (:fx/type %)) (mapcat :children (filter #(= :h-box (:fx/type %)) (#'core/param-rows :verse entry))))))
              "and keeps its bar"))
        (finally (reset! gs/*state saved))))))
