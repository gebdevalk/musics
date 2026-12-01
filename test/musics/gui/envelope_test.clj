(ns ^:repl musics.gui.envelope-test
  "The drawing of an envelope as data (musics.gui.envelope), and where the windows draw one."
  (:require [clojure.test :refer [deftest is testing]]
            [musics.domain.context :as c]
            [musics.gui.components :as ui]
            [musics.gui.core :as core]
            [musics.gui.envelope :as env]
            [musics.gui.state :as gs]
            [musics.mu.store :as store]
            [musics.repo]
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

(deftest unlayout-is-the-inverse-of-layout
  (let [box {:width 120 :height 60 :margin 10} b {:t-max 8 :v-min 0 :v-max 100}
        {:keys [dots]} (env/layout [[2 25 :step] [6 80 :step]] box b)]
    (doseq [[[t v] [x y]] (map vector [[2 25] [6 80]] dots)
            :let [[t' v'] (env/unlayout box b x y)]]
      (is (< (Math/abs (- t t')) 1e-9)) (is (< (Math/abs (- v v')) 1e-9)))))

(deftest a-point-moves-on-a-grid-between-its-neighbours
  (let [pts [[0 20 :lin-up] [2 100 :fixed] [4 50 :fixed]]
        opts {:v-min 0 :v-max 100 :integral? true}]
    (testing "time snaps to a sixteenth, the value to a whole number inside the range"
      (is (= [[0 20 :lin-up] [9/4 73 :fixed] [4 50 :fixed]] (env/move-point pts 1 2.26 72.6 opts))))
    (testing "it stays a grid away from its neighbours, and the first point at 0 stays at 0"
      (is (= [[0 20 :lin-up] [63/16 100 :fixed] [4 50 :fixed]] (env/move-point pts 1 9 150 opts)))
      (is (= [[0 20 :lin-up] [1/16 100 :fixed] [4 50 :fixed]] (env/move-point [[0 20 :lin-up] [2 100 :fixed] [4 50 :fixed]] 1 -3 100 opts)) "not before the first")
      (is (= [[0 0 :lin-up] [2 100 :fixed] [4 50 :fixed]] (env/move-point pts 0 3 -40 opts)) "the first keeps its time, the value is clamped"))
    (testing "the last point can go on without bound"
      (is (= 40 (first (nth (env/move-point pts 2 40 50 opts) 2)))))
    (testing "a value that is no whole number is kept to two decimals"
      (is (= 0.35 (second (nth (env/move-point [[0 0.0 :fixed] [1 1.0 :fixed]] 1 1 0.3512 {:v-min 0 :v-max 1}) 1)))))))

(deftest points-come-and-go
  (let [pts [[0 20 :lin-up] [2 100 :smooth] [4 50 :fixed]] opts {:v-min 0 :v-max 100 :integral? true}]
    (testing "a new point takes the shape of the one before it, and its place in time"
      (is (= [[[0 20 :lin-up] [1 60 :lin-up] [2 100 :smooth] [4 50 :fixed]] 1] (env/insert-point pts 1.02 60.2 opts)))
      (is (= [[[0 20 :lin-up] [2 100 :smooth] [3 7 :smooth] [4 50 :fixed]] 2] (env/insert-point pts 3 7 opts)))
      (is (= [[[0 20 :lin-up] [2 100 :smooth] [4 50 :fixed] [9 30 :fixed]] 3] (env/insert-point pts 9 30 opts))))
    (testing "not where there is one"
      (is (= [pts nil] (env/insert-point pts 2.01 10 opts))))
    (testing "removed, but not down to one"
      (is (= [[0 20 :lin-up] [4 50 :fixed]] (env/remove-point pts 1)))
      (is (= [[0 20 :lin-up] [4 50 :fixed]] (env/remove-point [[0 20 :lin-up] [4 50 :fixed]] 1))))
    (testing "a shape: a linear one rises or falls to the next value"
      (is (= [[0 20 :lin-up] [2 100 :lin-down] [4 50 :fixed]] (env/set-shape pts 1 :lin-up)))
      (is (= [[0 20 :ease-in] [2 100 :smooth] [4 50 :fixed]] (env/set-shape pts 0 :ease-in))))))

(defn- hot-part! []
  (store/read! "[verse: !vol:20< c4 d4 !vol:100 e4 f4 !vol:50 g4 a4]")
  (gs/watch! "verse")
  (gs/toggle-hot! :verse))

(defn- vol-pts [] (get-in @gs/*state [:watched :verse :envelopes :volume]))
(defn- real-vol [t] (c/env-get (get @(:envelopes-atom (get-in @(musics.repo/registry) [:verse :context])) "volume") t))
(def ^:private geometry {:width 600 :height 240 :margin 12})

(defn- pixel-of
  "The pixel of the editor of :verse :volume at time t, value v."
  [t v]
  (first (:dots (env/layout [[t v :fixed]] geometry (gs/envelope-bounds :verse :volume)))))

(defmacro ^:private in-part [& body]
  `(with-fresh-session
     (let [saved# @gs/*state]
       (try (hot-part!) (gs/open-popup! :verse :volume 0 0 [:volume]) ~@body
            (finally (reset! gs/*state saved#))))))

(deftest the-editors-span-is-fixed-when-it-opens
  (in-part
    (is (= 4 (:t-max (gs/envelope-bounds :verse :volume))) "four whole notes at least")
    (gs/env-move! :verse :volume 2 geometry (first (pixel-of 3.5 50)) (second (pixel-of 3.5 50)))
    (is (= 4 (:t-max (gs/envelope-bounds :verse :volume))) "and a drag does not change it")))

(deftest dragging-a-point-moves-it-in-the-preview-and-in-the-part-when-hot
  (in-part
    (let [[px py] (pixel-of 0.75 40)]
      (gs/env-move! :verse :volume 1 geometry px py)
      (is (= [3/4 40] (take 2 (second (vol-pts)))) "snapped to the grid and to a whole number")
      (is (= 40.0 (double (real-vol 3/4))) "written to the real context: the window is hot"))))

(deftest a-drag-stops-a-grid-short-of-the-neighbours
  (in-part
    (let [[_ py] (pixel-of 0 50)
          [far _] (pixel-of 3.9 50)]
      (gs/env-move! :verse :volume 1 geometry far py)
      (is (apply < (map first (vol-pts))) "no point on or past another")
      (is (< (first (second (vol-pts))) (first (nth (vol-pts) 2)))))))

(deftest a-cold-window-keeps-an-edit-as-a-preview-until-it-is-armed
  (with-fresh-session
    (let [saved @gs/*state]
      (try
        (store/read! "[verse: !vol:20< c4 d4 !vol:100 e4 f4 !vol:50 g4 a4]")
        (gs/watch! "verse")
        (gs/open-popup! :verse :volume 0 0 [:volume])
        (let [before (double (real-vol 1/2))
              [px py] (pixel-of 0.5 10)]
          (gs/env-move! :verse :volume 1 geometry px py)
          (is (= 10 (second (second (vol-pts)))) "the preview moved")
          (is (= before (double (real-vol 1/2))) "the part did not")
          (gs/toggle-hot! :verse)
          (is (= 10.0 (double (real-vol 1/2))) "arming writes the curve, not one value at its last point")
          (is (= [20 10 50] (map #(some-> (real-vol %) double long) [0 1/2 1])) "all of it, the ends as they were"))
        (finally (reset! gs/*state saved))))))

(deftest points-are-added-by-a-double-click-and-taken-away-and-given-a-shape
  (in-part
    (let [n (count (vol-pts))
          [px py] (pixel-of 0.25 70)]
      (gs/env-add! :verse :volume geometry px py)
      (is (= (inc n) (count (vol-pts))))
      (is (= 1 (get-in @gs/*state [:popups [:verse :volume] :selected])) "the new point is selected")
      (is (= [1/4 70] (take 2 (second (vol-pts)))))
      (gs/env-shape! :verse :volume :smooth)
      (is (= :smooth (nth (second (vol-pts)) 2)) "the shape of the selected point")
      (is (= :smooth (nth (second (env/points (get @(:envelopes-atom (get-in @(musics.repo/registry) [:verse :context])) "volume"))) 2))
          "and in the part")))
  (in-part
    (gs/env-select! :verse :volume 1)
    (let [n (count (vol-pts))]
      (gs/env-remove! :verse :volume)
      (is (= (dec n) (count (vol-pts))))
      (is (nil? (get-in @gs/*state [:popups [:verse :volume] :selected])))
      (gs/env-select! :verse :volume 0)
      (gs/env-remove! :verse :volume)
      (is (= 2 (count (vol-pts))) "down to two: never to one"))))

(deftest a-key-with-a-curve-opens-the-editor-and-a-plain-one-the-slider
  (in-part
    (let [view ((#'core/popup-view :verse :volume [:volume] 0 0) @gs/*state)
          kids (get-in view [:desc :scene :root :children])
          nodes (tree-seq coll? seq kids)]
      (is (some #(= :polyline (:fx/type %)) nodes) "the drawing")
      (is (= 3 (count (filter #(= :circle (:fx/type %)) nodes))) "a dot for each point")
      (is (not-any? #(= :slider (:fx/type %)) nodes) "and no slider")
      (is (= ["step" "linear" "smooth" "ease in" "ease out" "delete point" "Close"]
             (map :text (filter #(#{:toggle-button :button} (:fx/type %)) nodes)))
          "the shapes, delete, and close")
      (is (not-any? #(= "default" (:text %)) nodes) "no default: there is no one value"))))
