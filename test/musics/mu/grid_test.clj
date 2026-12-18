(ns ^:repl musics.mu.grid-test
  "pivot, turning sections into lines and back, and ! writing settings into
   each named part of what it is given."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]
            [musics.input.reader.builder :as builder]
            [musics.mu.eval :as e]
            [musics.mu.kernel]
            [musics.mu.library]
            [musics.mu.material :as mt]
            [musics.mu.print :as p]
            [musics.mu.tools]
            [musics.repo :as repo]
            [musics.test-support :refer [with-fresh-registries]]))

(defn- fresh [t]
  (let [saved @e/state]
    (try
      (with-fresh-registries
        (reset! e/state (assoc (e/fresh-state) :ns (select-keys (:ns saved) ["kernel" "tool" "music"])))
        (repo/commit-node! :ROOT (get (:repo (builder/empty-session)) :ROOT))
        (t))
      (finally (reset! e/state saved)))))

(use-fixtures :each fresh)

(defn- run [input]
  (swap! e/state assoc :stack [])
  (e/eval-input input))

(defn- top [input]
  (let [r (run input)]
    (if (:error r) (:error r) (str/join " " (map p/show (:ok r))))))

(defn- heard
  "[onset program pitch] of each note x plays, in order."
  [input]
  (sort (for [ev (mt/events (peek (:ok (run input))))
              :when (= :note (:kind ev))]
          [(:onset ev) (:program ev) (long (first (:pitches ev)))])))

(def ^:private piece
  "[P: !acc:explicit {Kyrie: [KS: !i:oboe c4 d4] [KA: e2]} {Gloria: [GS: g2] [GA: !mf a4 !i:flute b4]}] R!")

(deftest pivot-turns-sections-into-lines-and-back
  (run piece)
  (is (= "{[!acc:explicit :KS :GS] [!acc:explicit :KA :GA]}" (top ":P R@ pivot")))
  (is (= "[!acc:explicit {:KS :KA} {:GS :GA}]" (top ":P R@ pivot pivot")))
  (is (= (heard ":P R@") (heard ":P R@ pivot")) "the same notes at the same times"))

(deftest a-shorter-part-is-filled-up-with-a-rest
  (is (= "{[[[C4/4] r] [E4]] [[D4/2] [F4/4]]}"
         (top "[{[c4] [d2]} {[e4] [f4]}] pivot"))))

(deftest a-section-with-another-number-of-parts-is-left-out
  (let [out (with-out-str
              (is (= "{[[C4/4] [E4]] [[D4] [F4]]}" (top "[{[c4] [d4]} {[e4] [f4]} {[g4]}] pivot"))))]
    (is (str/includes? out "left out number 2 - 1 parts, not 2"))))

(deftest pivot-refuses-what-is-no-grid
  (is (str/includes? (top "[c d] pivot") "needs parallels one after another")))

(deftest bang-writes-settings-into-each-named-part
  (run piece)
  (run ":P R@ pivot 0 @ ^{ !i:cello } ! R!!")
  (is (= "[KS: !i:cello C4/4 D4]" (top ":KS R@")) "replaced, and the piece's own part changed")
  (is (= "[GS: !i:cello G4/2]" (top ":GS R@")) "added")
  (is (= "[KA: E4/2]" (top ":KA R@")) "the other line is left")
  (is (= #{42} (set (for [[_ program pitch] (heard ":P R@") :when (#{60 62 67} pitch)] program)))))

(deftest a-setting-written-further-on-stays
  (run piece)
  (is (= "[GA: !i:viola !mf A4/4 !i:flute B4]" (top ":GA R@ ^{ !i:viola } !")))
  (is (= [41 73] (map second (heard ":GA R@ ^{ !i:viola } !"))))
  (is (= [69 71] (map last (heard ":GA R@"))) "nothing is stored by ! itself"))

(deftest bang-on-the-whole-piece-reaches-every-part
  (run piece)
  (is (= #{68} (set (map second (remove #(= 71 (last %)) (heard ":P R@ ^{ !i:oboe } !")))))))

(deftest bang-on-unnamed-music-writes-on-it
  (is (= "[!i:cello C4/4 D4]" (top "[c d] ^{ !i:cello } !"))))

(deftest bang-still-puts
  (is (= "[C4/4 G4]" (top "[c d] 1 g !")))
  (is (= "[C4/4 ^{ !mf }]" (top "[c d] 1 ^{ !mf } !"))))
