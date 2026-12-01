(ns musics.gui.settings-test
  "The settings window's logic: what a tctx entry is shown as, the first range of a slider and
   its zoom. The window itself is the user's to look at."
  (:require [clojure.test :refer [deftest is testing]]
            [musics.domain.context :as c]
            [musics.gui.envelope :as envelope]
            [musics.gui.settings :as s]
            [musics.mu.inputs :as inputs]
            [musics.registries :as reg]))

(deftest an-entry-is-shown-by-what-it-is
  (let [tctx (-> (c/context)
                 (c/tctx! :steps 8) (c/tctx! :lag 3/8) (c/tctx! :width 1.0)
                 (c/tctx! :melody [64 67]) (c/tctx! :name "a")
                 (c/tctx! :wave (fn [t] (* 2 t)))
                 (c/tctx! :curve (c/envelope-from [{:time 0 :value 3 :ip :step} {:time 4 :value 5 :ip :step}]))
                 (c/tctx-derive :twice (fn [_ get] (* 2 (get :steps))) "'( :steps 2 * )"))
        kinds (into {} (map (fn [[k e]] [k (s/kind-of e)])) @(:envelopes-atom tctx))]
    (is (= {:steps :int :lag :ratio :width :double :melody :edn :name :edn :wave :function :twice :computed :curve :curve} kinds))))

(deftest a-slider-starts-on-the-values-own-range-including-zero
  (is (= {:min 0.0 :max 16.0} (s/first-bounds :int 8)))
  (is (= {:min 0.0 :max 0.75} (s/first-bounds :ratio 3/8)))
  (is (= {:min -1.0 :max 1.0} (s/first-bounds :double 0)))
  (is (= {:min -2.0 :max 0.0} (s/first-bounds :double -1.0))))

(deftest ranges-follow-the-entries-and-the-zoom-buttons
  (let [es     [[:steps 8 :int] [:name "a" :edn] [:twice 16 :computed]]
        ranges (s/with-ranges {} es)]
    (is (= {:steps {:full {:min 0.0 :max 16.0} :visible {:min 0.0 :max 16.0}}} ranges) "numbers only")
    (testing "a value that has left the visible range widens it, and the full range with it"
      (let [r2 (s/with-ranges ranges [[:steps 40 :int]])]
        (is (<= 40.0 (get-in r2 [:steps :visible :max])))
        (is (<= 40.0 (get-in r2 [:steps :full :max])))))
    (testing "Z widens symmetrically around the value, z narrows it again"
      (let [out (s/zoom-out ranges :steps :int 8)]
        (is (= {:min -8.0 :max 24.0} (get-in out [:steps :visible])))
        (is (= {:min -8.0 :max 24.0} (get-in out [:steps :full])) "and the full range grows with it")
        (let [in (s/zoom-in out :steps :int 8)]
          (is (= {:min 0.0 :max 16.0} (get-in in [:steps :visible])) "-8..24 around 8 halves to 0..16"))))))

(defn- with-tctx
  "f with the session's tctx holding entries, and no inputs, afterwards cleaned."
  [entries f]
  (try (reset! (:envelopes-atom reg/tctx) {})
       (doseq [[k v] entries] (c/tctx! reg/tctx k v))
       (f)
       (finally (reset! (:envelopes-atom reg/tctx) {}) (inputs/clear! :bass))))

(deftest the-shared-keys-come-first-then-a-section-for-each-voice
  (with-tctx [[:steps 8] [:lag 3/8] [:bass/steps 5] [:bass/onsets 3] [:bass/pulses 8] [:lead/steps 2]]
    #(do (inputs/set-inputs! :bass [["onsets" 3] ["pulses" 8]] {:onsets {:type :int :min 0 :max 32}})
         (let [secs (s/sections)]
           (is (= [nil "bass" "lead"] (map :scope secs)))
           (is (= [:lag :steps] (map :key (:rows (first secs)))) "shared, by name")
           (testing "a voice's inputs in the order of the word, then its other keys by name"
             (is (= [:bass/onsets :bass/pulses :bass/steps] (map :key (:rows (second secs))))))
           (testing "an input has its spec, the others none, and a key is shown without the voice"
             (is (= [true true false] (map :input? (:rows (second secs)))))
             (is (= {:type :int :min 0 :max 32} (:spec (first (:rows (second secs))))))
             (is (nil? (:spec (nth (:rows (second secs)) 2))))
             (is (= ["onsets" "pulses" "steps"] (map :label (:rows (second secs))))))
           (is (= 6 (count (s/entries secs))) "every row, for the slider ranges")))))

(deftest a-voice-has-a-scope-when-the-tctx-holds-a-key-written-with-its-name
  (with-tctx [[:steps 8] [:bass/steps 5]]
    #(do (is (s/scope? :bass))
         (is (s/scope? "bass"))
         (is (not (s/scope? :lead)) "a voice with no key of its own")
         (is (not (s/scope? :steps)) "a shared key is no voice"))))

(deftest a-group-and-its-voices-are-sections-in-path-order
  (with-tctx [[:steps 8] [:drums/steps 4] [(keyword "drums.kick" "steps") 5] [(keyword "drums.snare" "steps") 6] [:bass/steps 2]]
    #(is (= [nil "bass" "drums" "drums.kick" "drums.snare"] (map :scope (s/sections))))))

(deftest the-window-scrolls-to-a-voices-section
  (let [secs [{:scope nil :rows [1 2]} {:scope "bass" :rows [1 2 3]} {:scope "lead" :rows [1]}]]
    (is (= 0.0 (s/scroll-fraction secs nil)))
    (is (= 0.0 (s/scroll-fraction secs "nothing")) "an unknown voice: the top")
    (is (= (/ 3.0 9) (s/scroll-fraction secs :bass)) "the rows and headers before it, over all")
    (is (= (/ 7.0 9) (s/scroll-fraction secs "lead")))))

(deftest the-window-description-builds-for-every-kind-and-scope
  (with-tctx [[:steps 8] [:lag 3/8] [:width 1.0] [:melody [64 67]] [:name "a"] [:bass/steps 5]
              [:bass/onsets 3] [:bass/twice (c/->Derived (fn [_ _] 1) "'( 1 )")]]
    #(do (inputs/set-inputs! :bass [["onsets" 3]] {:onsets {:type :int :min 0 :max 32}})
         (let [secs (s/sections)
               es   (s/entries secs)
               st   {:sections secs :ranges (s/with-ranges {} es) :showing true :theme :dark :focus "bass" :zoom {}}
               v    (s/view st)
               panels (get-in v [:scene :root :children 0 :content :children])]
           (is (= :stage (:fx/type v)))
           (is (= 2 (count panels)) "shared, and the bass")
           (is (= 6 (count (get-in (first panels) [:children]))) "the title and a row each in the shared section")
           (is (= 4 (count (get-in (second panels) [:children]))) "and in the bass's")
           (is (some? (:vvalue (get-in v [:scene :root :children 0]))) "scrolled to the voice asked for")))))

;; ---- editing a curve of the tctx ----

(defn- curve! [k & pts]
  (c/tctx! reg/tctx k (c/envelope-from (map (fn [[t v ip]] {:time t :value v :ip (or ip :step)}) pts))))

(defn- pts-of [k]
  (mapv (fn [[t [v ip]]] [t v ip]) @(:points-atom (get @(:envelopes-atom reg/tctx) k))))

(defn- two [pts] (mapv (fn [[t v]] [t v]) pts))

(def ^:private box {:width 600 :height 240 :margin 12})

(defn- pixel [ed t v]
  (first (:dots (envelope/layout [[t v :step]] box (:bounds ed)))))

(defn- with-editor [k f]
  (let [st (atom (s/initial-state-for-test))
        h  (#'s/handler st)]
    (h {:event/type ::s/edit-curve :key k})
    (f st h (:editing @st))))

(defmacro ^:private in-tctx [entries & body]
  `(with-tctx ~entries (fn [] ~@body)))

(deftest a-curve-opens-an-editor-with-a-span-and-a-range-of-its-own
  (in-tctx []
    (curve! :steps [0 3] [4 9])
    (with-editor :steps
      (fn [st h ed]
        (is (= :steps (:key ed)))
        (is (true? (:integral? ed)) "whole numbers, as its values are")
        (is (= 8 (get-in ed [:bounds :t-max])) "twice the last point, four at least")
        (is (<= (get-in ed [:bounds :v-min]) 3))
        (is (>= (get-in ed [:bounds :v-max]) 9))
        (is (>= (get-in ed [:bounds :v-min]) 0) "no negative range for values that are not")
        (let [row   (tree-seq coll? seq (s/view @st))
              popup (#'s/popup-view @st)
              nodes (tree-seq coll? seq popup)]
          (is (zero? (count (filter #(= "env-dot" (:id %)) row))) "no editor under the row any more")
          (is (= 2 (count (filter #(= :circle (:fx/type %)) row))) "only the dots of the row's own small drawing")
          (is (true? (:showing popup)) "a window of its own, showing while a curve is being edited")
          (is (= [:utility false] ((juxt :style :resizable) popup)))
          (is (= 2 (count (filter #(= "env-dot" (:id %)) nodes))) "a dot to drag for each point")
          (is (= ["step" "linear" "delete point" "Close"]
                 (map :text (filter #(#{:toggle-button :button} (:fx/type %)) nodes)))
              "the two shapes mu can write, delete, and close"))
        (testing "a click on another curve changes what it edits, the same one leaves it as it is"
          (curve! :density [0 2] [2 5])
          (h {:event/type ::s/edit-curve :key :steps})
          (is (= :steps (get-in @st [:editing :key])))
          (h {:event/type ::s/edit-curve :key :density})
          (is (= :density (get-in @st [:editing :key])))
          (h {:event/type ::s/edit-curve :key :steps}))
        (h {:event/type ::s/edit-close})
        (is (nil? (:editing @st)) "closed")
        (is (false? (:showing (#'s/popup-view @st))) "and the window hides itself, whatever the order of the watches")))))

(deftest dragging-a-point-of-the-tctx-writes-it
  (in-tctx []
    (curve! :steps [0 3] [4 9])
    (with-editor :steps
      (fn [st h ed]
        (let [[px py] (pixel ed 2 6)]
          (h {:event/type ::s/env-select :key :steps :idx 1})
          (h {:event/type ::s/env-drag :key :steps :idx 1 :geometry box :at [px py]})
          (is (= [[0 3] [2 6]] (two (pts-of :steps))) "the point moved, on the grid, to a whole number")
          (is (= 1 (get-in @st [:editing :selected]))))))))

(deftest a-double-click-adds-a-point-and-delete-takes-it-away-and-the-shape-is-a-step-or-a-ramp
  (in-tctx []
    (curve! :steps [0 3] [4 9])
    (with-editor :steps
      (fn [st h ed]
        (let [[px py] (pixel ed 2 6)]
          (h {:event/type ::s/env-add :key :steps :geometry box :at [px py]})
          (is (= [[0 3] [2 6] [4 9]] (two (pts-of :steps))))
          (is (= 1 (get-in @st [:editing :selected])) "selected")
          (h {:event/type ::s/env-shape :key :steps :ip :lin-up})
          (is (= :lin-up (nth (second (pts-of :steps)) 2)) "a ramp to the next, which is higher")
          (h {:event/type ::s/env-remove :key :steps})
          (is (= 2 (count (pts-of :steps))))
          (is (nil? (get-in @st [:editing :selected])))
          (h {:event/type ::s/env-select :key :steps :idx 0})
          (h {:event/type ::s/env-remove :key :steps})
          (is (= 2 (count (pts-of :steps))) "never down to one"))))))

(deftest a-write-the-ties-refuse-is-not-made-and-says-why
  (in-tctx [[:bass/pulses 8]]
    (inputs/set-inputs! :bass [["onsets" 3] ["pulses" 8]]
                        {:onsets {:type :int :min 0 :max 32 :max-key :pulses}
                         :pulses {:type :int :min 1 :max 32 :min-key :onsets}})
    (curve! :bass/onsets [0 3] [4 5])
    (with-editor :bass/onsets
      (fn [st h ed]
        (is (= 0 (get-in ed [:bounds :v-min])) "the range is the input's")
        (is (= 32 (get-in ed [:bounds :v-max])))
        (let [[px py] (pixel ed 4 20)]
          (h {:event/type ::s/env-drag :key :bass/onsets :idx 1 :geometry box :at [px py]})
          (is (= [[0 3] [4 5]] (two (pts-of :bass/onsets))) "not written: 20 is more than the pulses, 8")
          (is (re-find #"should be at most pulses" (:message @st))))
        (let [[px py] (pixel ed 4 7)]
          (h {:event/type ::s/env-drag :key :bass/onsets :idx 1 :geometry box :at [px py]})
          (is (= [4 7] (take 2 (second (pts-of :bass/onsets)))) "within the tie: written")
          (is (nil? (:message @st))))))))

(deftest the-shapes-a-tctx-curve-offers-are-the-ones-mu-text-can-write
  (is (= [:step :lin-up] (map first envelope/tctx-shapes)))
  (let [[lo hi] (envelope/free-range [[0 3 :step] [4 9 :step]])]
    (is (and (>= lo 0.0) (< lo 3) (> hi 9)) "room each way, not below 0 for values that are not"))
  (is (< (first (envelope/free-range [[0 -5 :step] [4 5 :step]])) -5) "below, for values that are"))
