(ns musics.pattern-test
  "Drum patterns as data: the constructor from a meter and a number of measures, tracks of the five
   cells, the order of a grid, and a track's hits as a number."
  (:require [clojure.test :refer [deftest is testing]]
            [musics.common.music-data :as data]
            [musics.pattern :as pat]))

(defn- thrown-msg [f]
  (try (f) nil (catch clojure.lang.ExceptionInfo e (ex-message e))))

(deftest a-pattern-is-as-wide-as-its-meter-and-measures-make-it
  (testing "a cell is a sixteenth: 16 to a measure of 4/4"
    (is (= 16 (pat/cells-per-measure "4/4")))
    (is (= 12 (pat/cells-per-measure "3/4")))
    (is (= 12 (pat/cells-per-measure "6/8")))
    (is (= 14 (pat/cells-per-measure "7/8")))
    (is (= 20 (pat/cells-per-measure "5/4")))
    (is (= 24 (pat/cells-per-measure "12/8")))
    (is (= 4 (pat/cells-per-measure "1/4"))))
  (testing "one measure by default"
    (is (= 16 (:length (pat/pattern "4/4"))))
    (is (= 1 (pat/measures (pat/pattern "4/4")))))
  (testing "the measures are a number"
    (is (= 16 (:length (pat/pattern "4/4" 1))))
    (is (= 48 (:length (pat/pattern "3/4" 4))))
    (is (= 112 (:length (pat/pattern "7/8" 8)))))
  (testing "the meter is a Meter, a string or a map; the factors of its pulses too"
    (is (= 64 (:length (pat/pattern {:num 4 :den 4} 4))))
    (is (= 64 (:length (pat/pattern (pat/meter-of "4/4") 4))))
    (is (= 24 (pat/cells-per-measure "223")) "12/8 by the factors 2 2 3: 7 pulses of an eighth"))
  (testing "no tracks to begin with"
    (is (= [] (:children (pat/pattern "4/4")))))
  (testing "refused: a meter that does not fall on a sixteenth, no measures, a text that is no meter"
    (is (re-find #"does not divide into sixteenths" (thrown-msg #(pat/pattern "3/32"))))
    (is (re-find #"whole number of measures" (thrown-msg #(pat/pattern "4/4" 0))))
    (is (re-find #"whole number of measures" (thrown-msg #(pat/pattern "4/4" 1.5))))
    (is (some? (thrown-msg #(pat/pattern "four four"))))))

(deftest a-track-is-a-drum-and-a-string-of-cells
  (let [t (pat/track :kick 16)]
    (is (= {:type :TRACK :id nil :program 36 :values "................"} t) "all off, the drum by its key")
    (is (= 16 (pat/length t)))
    (is (false? (pat/used? t))))
  (testing "a drum is given as a key, a name, a short name or a keyword"
    (is (= [36 36 38 38 42] (map pat/drum-key [36 "kick" :snare 38 "hhc"])))
    (is (= 49 (pat/drum-key "crash")))
    (is (= "Bass Drum 1" (pat/drum-name 36)))
    (is (= "hhc" (pat/drum-abbr 42))))
  (testing "refused: a key that is no drum, a name that is none"
    (is (re-find #"is no drum" (thrown-msg #(pat/drum-key 20))))
    (is (re-find #"is no drum" (thrown-msg #(pat/drum-key 99))))
    (is (some? (thrown-msg #(pat/drum-key "zzzz"))))
    (is (re-find #"is no drum" (thrown-msg #(pat/drum-key nil))))))

(deftest a-cell-is-set-and-goes-round-its-five-states
  (let [t (pat/track :snare 8)]
    (testing "set and read"
      (is (= "....x..." (:values (pat/set-cell t 4 \x))))
      (is (= \x (pat/cell (pat/set-cell t 4 \x) 4)))
      (is (= \. (pat/cell t 0))))
    (testing "the cycle: off, hit, accent, marcato, ghost, off"
      (is (= [\. \x \> \^ \- \.] (take 6 (map #(pat/cell % 3) (iterate #(pat/cycle-cell % 3) t)))))
      (is (= [:off :hit :accent :marcato :ghost] (map pat/cell-names pat/cell-order))))
    (testing "the others are left as they were"
      (is (= "x.>^-..." (:values (-> t (pat/set-cell 0 \x) (pat/set-cell 2 \>) (pat/set-cell 3 \^) (pat/set-cell 4 \-))))))
    (testing "a track that is changed is a new value"
      (let [t' (pat/set-cell t 0 \x)]
        (is (= "........" (:values t)))
        (is (not= t t'))
        (is (= t' (pat/set-cell (pat/track 38 8) 0 \x)) "equal by what it holds")))
    (testing "refused: no such cell, a character that is none"
      (is (re-find #"outside the track" (thrown-msg #(pat/cell t 8))))
      (is (re-find #"outside the track" (thrown-msg #(pat/set-cell t (dec 0) \x))))
      (is (re-find #"is no cell" (thrown-msg #(pat/set-cell t 0 \y))))
      (is (re-find #"is no cell" (thrown-msg #(pat/next-cell \q)))))
    (testing "used"
      (is (true? (pat/used? (pat/set-cell t 7 \-)))))))

(deftest a-pattern-has-tracks-of-its-own-width
  (let [p (-> (pat/pattern "4/4" 2) (pat/add-track :kick) (pat/add-track "snare"))]
    (is (= #{36 38} (set (map :program (pat/tracks p)))))
    (is (every? #(= 32 (pat/length %)) (pat/tracks p)))
    (is (pat/valid? p))
    (testing "a track added twice is there once, with what it holds"
      (let [p' (-> p (pat/set-pattern-cell :kick 0 \x) (pat/add-track 36))]
        (is (= \x (pat/pattern-cell p' :kick 0)))
        (is (= 2 (count (pat/tracks p'))))))
    (testing "setting a cell adds the track when there is none"
      (let [p' (pat/set-pattern-cell p :hhc 2 \x)]
        (is (= \x (pat/pattern-cell p' 42 2)))
        (is (= 3 (count (pat/tracks p'))))))
    (testing "the cycle goes through the same states"
      (is (= [\. \x \> \^ \-] (map #(pat/pattern-cell % :kick 5)
                                    (take 5 (iterate #(pat/cycle-pattern-cell % :kick 5) p))))))
    (testing "a track is taken away"
      (is (= #{38} (set (map :program (pat/tracks (pat/remove-track p :kick)))))))
    (testing "a pattern is a value, a change a new one"
      (is (= (pat/pattern "4/4" 2) (pat/pattern "4/4" 2)))
      (is (not= p (pat/set-pattern-cell p :kick 0 \x))))
    (testing "refused: a track that is not there"
      (is (re-find #"no track for" (thrown-msg #(pat/pattern-cell p :crash 0)))))
    (testing "a measure of a track"
      (let [p' (-> p (pat/set-pattern-cell :kick 0 \x) (pat/set-pattern-cell :kick 16 \>))]
        (is (= "x..............." (pat/measure-cells p' (pat/track-of p' :kick) 0)))
        (is (= ">..............." (pat/measure-cells p' (pat/track-of p' :kick) 1)))))))

(deftest the-rows-of-a-grid-run-from-the-high-sounds-down
  (let [p (reduce pat/add-track (pat/pattern "4/4" 1)
                  [:kick :snare "hhc" "hho" :crash "tom-hi" "tom-lo" "clap" "ride" "cow" 56])]
    (testing "by family: cymbals, hi-hats, percussion, toms, snares, kicks"
      (is (= ["Cymbals" "Cymbals" "Hi-Hats" "Hi-Hats" "Percussion" "Toms" "Toms" "Snares" "Snares" "Kicks"]
             (map #(get-in data/drums [(:program %) :group]) (pat/ordered p)))))
    (testing "within a family the higher key first"
      (is (= [51 49 46 42 56 50 45 39 38 36] (map :program (pat/ordered p)))))))

(deftest a-tracks-hits-are-a-number-with-the-first-cell-the-highest-bit
  (let [row (fn [s] {:kind :drum :program 36 :values s})]
    (testing "a measure of 4/4 is four hex digits, one for a beat"
      (is (= "8888" (pat/hex (pat/hits-plane (row "x...x...x...x...")) 16)) "four on the floor")
      (is (= "0808" (pat/hex (pat/hits-plane (row "....x.......x...")) 16)) "backbeat")
      (is (= "AAAA" (pat/hex (pat/hits-plane (row "x.x.x.x.x.x.x.x.")) 16)) "eighths")
      (is (= "2222" (pat/hex (pat/hits-plane (row "..x...x...x...x.")) 16)) "the ands")
      (is (= "FFFF" (pat/hex (pat/hits-plane (row "xxxxxxxxxxxxxxxx")) 16)))
      (is (= "0100" (pat/hex (pat/hits-plane (row ".......-........")) 16)) "a ghost note sounds"))
    (testing "the planes of the other states"
      (let [r (row "x>^-....")]
        (is (= "F0" (pat/hex (pat/hits-plane r) 8)))
        (is (= "40" (pat/hex (pat/accents-plane r) 8)))
        (is (= "20" (pat/hex (pat/marcatos-plane r) 8)))
        (is (= "10" (pat/hex (pat/ghosts-plane r) 8)))))
    (testing "a pattern of four measures is 64 bits, as wide as the grid is"
      (let [r (row (apply str (repeat 4 "x...x...x...x...")))]
        (is (= "8888888888888888" (pat/hex (pat/hits-plane r) 64)))
        (is (= 16 (.bitCount (pat/hits-plane r))))))
    (testing "wider than a long: 5/4 over eight measures, 160 cells"
      (let [r (row (apply str (repeat 8 "x...................")))]
        (is (= 8 (.bitCount (pat/hits-plane r))))
        (is (= 40 (count (pat/hex (pat/hits-plane r) 160))))))
    (testing "the width of a number is kept: leading zeros are digits"
      (is (= "0001" (pat/hex (pat/hits-plane (row "...............x")) 16)))
      (is (= "0003" (pat/hex (pat/hits-plane (row "..............xx")) 16)))
      (is (= "2AAA" (pat/hex (pat/hits-plane (row "x.x.x.x.x.x.x.")) 14)) "7/8: 14 cells, 4 digits, the top two bits spare")
      (is (= "0AAA" (pat/hex (pat/hits-plane (row "..x.x.x.x.x.x.")) 14))))
    (testing "and back: a number as cells"
      (is (= "x...x...x...x..." (pat/plane->cells (BigInteger. "8888" 16) 16 \x)))
      (is (= "....x.......x..." (pat/plane->cells (BigInteger. "0808" 16) 16 \x)))
      (is (= (:values (row "x.x.x.x.x.x.x.x.")) (pat/plane->cells (pat/hits-plane (row "x.x.x.x.x.x.x.x.")) 16 \x))))))
