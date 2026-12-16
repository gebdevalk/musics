(ns musics.slide-test
  "\\gliss and \\port: a note's slide to the next one."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [musics.midi.channels :as ch]
            [musics.midi.file :as midi-file]
            [musics.mu.eval :as e]
            [musics.mu.library]
            [musics.mu.material :as mt]
            [musics.mu.print :as p]
            [musics.test-support :refer [with-fresh-session]])
  (:import (javax.sound.midi ShortMessage)))

(use-fixtures :each (fn [t] (with-fresh-session (t))))

(defn- value [text] (peek (e/run-text [] text)))

(defn- pitches [text]
  (vec (for [ev (mt/events (value text)) :when (= :note (:kind ev))] (:pitches ev))))

(defn- bends [text]
  (vec (for [track (.getTracks (midi-file/events->sequence (mt/events (value text)) 0))
             i (range (.size track))
             :let [m (.getMessage (.get track i))]
             :when (and (instance? ShortMessage m) (= ShortMessage/PITCH_BEND (.getCommand m)))]
         (+ (.getData1 m) (* 128 (.getData2 m))))))

(defn- bend-of [semitones] (Math/round (+ 8192.0 (* semitones (/ 8192 ch/bend-range)))))

(deftest a-glissando-plays-the-steps-to-the-next-note
  (is (= [[60] [61] [62] [63] [64]] (pitches "[c2\\gliss e]")))
  (is (= (pitches "[c2\\gliss e]") (pitches "[c2\\glissando e]")))
  (is (= [[64] [63] [62] [61] [60]] (pitches "[e2\\gliss c]")) "down too")
  (is (= [[60] [62] [64] [65] [67]] (pitches "[c2\\gliss:key G4]")) "the notes of the key")
  (is (= [[60 64] [61 65] [62]] (take 3 (conj (vec (take 2 (pitches "[<c e>2\\gliss <d f#>]"))) [62]))))
  (is (= [[60] [67]] (pitches "[c2\\gliss r G4]")) "nothing to slide to past a rest")
  (is (= [[60]] (pitches "[c2\\gliss]")))
  (let [onsets (map :onset (filter #(= :note (:kind %)) (mt/events (value "[c2\\gliss e]"))))]
    (is (= [0 13/32 7/16 15/32 1/2] onsets)
        "the run takes the last quarter, the next note on time"))
  (is (= [0 1/8 1/4 3/8 1/2]
         (map :onset (filter #(= :note (:kind %)) (mt/events (value "[c2\\gliss:1 e]")))))
      "or all of it"))

(deftest a-portamento-slides-the-pitch
  (is (= [[60] [64]] (pitches "[c2\\port e]")))
  (let [b (bends "[c1\\port G4]")]
    (is (< 3 (count b)))
    (is (apply < (butlast b)))
    (is (= (bend-of 7) (apply max b)) "arrives, more than the old range of 2")
    (is (= (bend-of 7) (last b)) "and stays there through the target"))
  (is (< (count (bends "[c1\\port e]")) (count (bends "[c1\\port:1 e]"))) "all of the note slides")
  (is (empty? (bends "[<c e>2\\port <d g>]")) "notes moving unlike cannot share a bend")
  (is (seq (bends "[<c e>2\\port <d f#>]"))))

(deftest slides-print-as-written
  (doseq [text ["[C4/2\\gliss E4]" "[C4/2\\gliss:key E4]" "[C4/2\\gliss:0.5 E4]" "[C4/2\\port E4]" "[C4/2\\port:1 E4]" "[C4/2\\port:0.5 E4]"]]
    (is (= text (p/show (value text)))))
  (is (thrown-with-msg? Exception #"port:2" (e/run-text [] "[c\\port:2 d]")))
  (is (thrown-with-msg? Exception #"gliss:fast" (value "[c\\gliss:fast d]"))))

(deftest an-octave-before-a-modifier-stays-an-octave
  (is (= [1/8 1/8 1/8] (map :duration (mt/elements (value "[C4/8\\volume:1 D4\\volume:2 E4]")))))
  (doseq [[text durations] [["[D4 D4\\f D4\\trill]" [1/4 1/4 1/4]] ["[c8 D4\\volume:2 D4~ D4]" [1/8 1/8 1/8 1/8]]
                            ["[C16 C4.]" [1/16 3/8]] ["[<C4 E4>8 D4]" [1/8 1/8]]]]
    (is (= durations (vec (take (count durations) (map :duration (mt/elements (value text)))))) text)))

(defn- notes [text]
  (for [track (.getTracks (midi-file/events->sequence (mt/events (value text)) 0))
        i (range (.size track))
        :let [ev (.get track i), m (.getMessage ev)]
        :when (and (instance? ShortMessage m)
                   (#{ShortMessage/NOTE_ON ShortMessage/NOTE_OFF} (.getCommand m)))]
    [(if (and (= ShortMessage/NOTE_ON (.getCommand m)) (pos? (.getData2 m))) :on :off)
     (.getData1 m) (.getTick ev)]))

(deftest a-portamento-holds-its-note-through-the-target
  (let [[on off & more] (notes "[c2\\port e]")]
    (is (= [:on 60 0] on))
    (is (= [:off 60] (take 2 off)))
    (is (= (nth off 2) (last (last (notes "[c2 e]")))) "to where e would end")
    (is (empty? more) "e is not struck"))
  (is (= [[:on 60] [:off 60]] (map #(take 2 %) (notes "[c4\\port e\\port g]"))) "a chain")
  (is (= (bend-of 7) (last (bends "[c4\\port e\\port g]"))))
  (is (< 4 (count (notes "[c4\\port e\\trill]"))) "an ornament is struck")
  (is (= [60 60 67 67] (map second (notes "[c2\\port e~ e G4]")))
      "a tie goes on, the note after it struck"))
