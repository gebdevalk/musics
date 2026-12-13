(ns ^:repl musics.microtone-test
  "Pitches between the keys: c%25 (a percent of a semitone), a fractional MIDI number as a note
   (60.25/4), how they print and read back, and how they sound: a pitch bend on a channel of its
   own for each distinct bend, the range set first (musics.midi.channels/micro-groups)."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [musics.midi.channels :as ch]
            [musics.midi.file :as midi-file]
            [musics.mu.eval :as e]
            [musics.mu.library]
            [musics.mu.material :as mt]
            [musics.mu.print :as p]
            [musics.test-support :refer [with-fresh-session]])
  (:import (javax.sound.midi ShortMessage)))

(use-fixtures :each (fn [t] (with-fresh-session (t))))

(defn- mu [text] (peek (e/run-text [] text)))
(defn- run [text] (p/show (mu text)))

(deftest a-percent-of-a-semitone-after-a-note
  (is (= "[C4/4 C4%25 D4%-14 E4%50/8]" (run "[c4 c%25 d%-14 e%50/8]")))
  (is (= "[C4%25/4 D4 E4]" (run "[c%25 d e]")) "the cents are its note's alone: d follows c, not c%25")
  (is (= "[C4%25/4 D4%10]" (run "[C4%25/4 D4%10]")) "an absolute pitch too, a duration after the slash")
  (is (= "[C4%25/4 <C4%25 E4 G4>]" (run "[C4%25/4 <c%25 e g>4]")) "in a chord")
  (is (= "[D#4%-46/4 D4]" (run "[c%254 d]")) "up to three digits: 254 percent")
  (is (= "[C4%25/4~ C4%25]" (run "[c%25~ c%25]")) "ties keep"))

(deftest a-pitch-between-the-keys-is-a-ratio-of-semitones
  (is (= [241/4 3093/50] (vec (mu "[c%25 d%-14] pitches"))) "exact: 60.25 and 61.86")
  (is (re-find #"D&4%25/4 E&4%-14\]$" (run "[c%25 d%-14] 1 +")) "transposing adds a semitone and keeps the cents")
  (is (= "[E4%-25/4 D4%25 C4%25]" (run "[c%25 d%25 e%-25] [R]")))
  (is (= "[C4%25/4 G#3%50]" (run "[c%25 e] [I]")) "inversion mirrors about the pitch, halfway rounding down")
  (is (= 3/4 (mu "[c%25 d e] duration"))))

(deftest a-fractional-midi-number-is-a-note
  (is (= "[C4%25/4 E4%50/8 D4]" (run "[60.25/4 64.5/8 d]")) "with a decimal point, in a seq")
  (is (= "[C4%25/4]" (run "[60.25/4]")))
  (is (thrown-with-msg? Exception #"127" (e/run-text [] "[130.5/4 c]")) "above the top key")
  (testing "whole numbers stay data written without its quote"
    (is (thrown-with-msg? Exception #"numbers in a list are data" (e/run-text [] "[1 2 3]")))))

(deftest whole-and-fractional-numbers-mix-in-data
  (is (= "'[60.25 62]" (run "'[60.25 62]")))
  (is (= [1/4 1/8] (mapv #(rationalize %) (mu "'[0.25 0.125]"))))
  (is (= "[C4%25/4 D4/8]" (run "'[1/4 1/8] '[60.25 62] zip")) "zip takes it as pitches")
  (is (thrown-with-msg? Exception #"mixes" (e/run-text [] "'[1/4 0.5]")) "a ratio and a float are still two kinds"))

(deftest notes-between-the-keys-are-grouped-by-their-bend
  (is (= [[nil [60 62]]] (ch/micro-groups [60 62])) "whole keys: one group, no bend")
  (is (= [[9216 [60]]] (ch/micro-groups [241/4])) "a quarter of a semitone is a quarter of 4096 above the centre")
  (is (= [[9216 [60 64]] [nil [67]] [7168 [62]]]
         (ch/micro-groups [241/4 257/4 67 (- 62 1/4)]))
      "notes of one bend sound together, in order of first appearance")
  (is (= [[nil [60]]] (ch/micro-groups [60.0])) "a whole float is a whole key")
  (is (= [[10240 [60]]] (ch/micro-groups [121/2])) "halfway goes to the key below, bent up"))

(deftest a-bent-channel-goes-back-to-the-centre
  (let [pool (-> ch/empty-pool (ch/take-channel [:TA 0] [0 {10 64 :bend 9216}]) first)
        [_ c sends] (ch/take-channel pool [:TA 0] [0 {10 64}])]
    (is (= 0 c) "alone, it stays on its channel")
    (is (= {:cc {:bend 8192}} sends) "and is bent back, nothing else sent")))

(defn- messages
  "[tick command channel d1 d2] of the ShortMessages render writes for x (mu text)."
  [x]
  (let [s (midi-file/events->sequence (mt/events (peek (e/run-text [] x))))]
    (sort-by first
             (for [tr (.getTracks s) i (range (.size tr))
                   :let [ev (.get tr i) m (.getMessage ev)] :when (instance? ShortMessage m)]
               [(.getTick ev) (.getCommand ^ShortMessage m) (.getChannel ^ShortMessage m)
                (.getData1 ^ShortMessage m) (.getData2 ^ShortMessage m)]))))

(deftest render-bends-each-microtone-on-a-channel-of-its-own
  (let [msgs   (messages "[<A3%25 C4%-14 E4>1]")
        bends  (for [[_ c ch d1 d2] msgs :when (= c ShortMessage/PITCH_BEND)] [ch (+ d1 (* 128 d2))])
        ons    (for [[_ c ch d1] msgs :when (= c ShortMessage/NOTE_ON)] [ch d1])
        range! (for [[_ c ch d1 d2] msgs :when (and (= c ShortMessage/CONTROL_CHANGE) (= d1 6))] [ch d2])]
    (is (= 3 (count (distinct (map first ons)))) "three bends (up 25, down 14, none): three channels")
    (is (= #{9216 7619} (set (map second bends))) "9216 is 8192 + a quarter of 4096; 7619, 14 cents below")
    (is (= (set (map first bends)) (set (map first range!))) "each bent channel was told the range first")
    (is (every? #(= ch/bend-range (second %)) range!))
    (is (= #{57 60 64} (set (map second ons))) "the keys themselves: A3, C4, E4")))

(deftest render-leaves-whole-notes-alone
  (is (empty? (for [[_ c] (messages "[c d e f g]") :when (= c ShortMessage/PITCH_BEND)] c)) "no bend, no range")
  (testing "a note on a key after a bent one is bent back"
    (let [bends (for [[_ c _ d1 d2] (messages "[A3%25/4 A3]") :when (= c ShortMessage/PITCH_BEND)] (+ d1 (* 128 d2)))]
      (is (= [9216 8192] bends) "the voice, alone on its channel, is bent back before the next note"))))

(defn- sounded
  "The pitches of the notes x (mu text) plays."
  [x]
  (mapv :pitches (filter #(= :note (:kind %)) (mt/events (mu x)))))

(deftest a-degree-is-a-step-of-the-keys-scale
  (is (= [[60] [64] [67]] (sounded "S[1 3 5]")) "C major without a key; 1 is the tonic in middle C's octave")
  (is (= [[62] [66] [69]] (sounded "S[!K:D.major 1 3 5]")) "D F# A")
  (is (= [[69] [72] [76] [81]] (sounded "S[!K:A.minor 1 3 5 8]")) "8 is the tonic an octave up")
  (is (= [[60] [59] [57]] (sounded "S[1 0 -1]")) "0 and below go under the tonic")
  (is (= [[62 66 69]] (sounded "S[!K:D.major <1 3 5>]")) "a chord")
  (is (= [[125/2]] (sounded "S[!K:D.major 1%50]")) "cents on top of the degree"))

(deftest degrees-print-as-degrees
  (is (= "S[1/4 3 5]" (run "S[1 3 5]")))
  (is (= "S[1/4 0 -1 8 <1 3 5>2 r 3%-14]" (run "S[1 0 -1 8 <1 3 5>2 r 3%-14]")))
  (is (= "S[1/4 S[5 3] 2]" (run "S[1 S[5 3] 2]")) "nested in degrees")
  (is (= "{S[1/4 2] S[5 6]}" (run "{S[1 2] S[5 6]}")) "parts")
  (is (= "S[5/4 3 1]" (run "S[1 3 5] [R]")) "a word that only moves notes keeps them degrees")
  (is (re-find #"D4/4 F#4\]$" (run "S[1 3] 2 +")) "one that changes their pitch leaves notes")
  (is (= [60 64] (vec (mu "S[1 3] pitches"))) "words see the pitches of the key they were written in"))

(deftest a-degree-seq-that-is-not-one
  (is (thrown-with-msg? Exception #"can't read" (e/run-text [] "S{1 2}")))
  (is (thrown-with-msg? Exception #"can't read" (e/run-text [] "[$1]")))
  (is (thrown-with-msg? Exception #"can't read" (e/run-text [] "[c d S[5 3]]")) "note names or degrees, not both")
  (is (thrown-with-msg? Exception #"degree 200 .* off the MIDI keys" (doall (sounded "S[200]")))))
