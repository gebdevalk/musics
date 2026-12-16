(ns musics.pedal-bend-echo-test
  "The sustain pedal (!Pedal:), the pitch bend (!bend:) and the echo (!echo:), read off the
   MIDI file a text renders to."
  (:require [clojure.test :refer [deftest is]]
            [musics.engine :as engine]
            [musics.midi.file :as midi-file]
            [musics.mu.eval :as e]
            [musics.mu.library]
            [musics.mu.material :as mt]
            [musics.mu.store :as store]
            [musics.repo :as repo]
            [musics.test-support :refer [with-fresh-session]])
  (:import (javax.sound.midi Receiver ShortMessage)))

(clojure.test/use-fixtures :each (fn [t] (with-fresh-session (t))))

(defn- mu [text] (peek (e/run-text [] text)))

(defn- sent
  "[[tick data1 data2] ...] of the messages of one command in the file text renders to, by time."
  [text command]
  (->> (for [track (.getTracks (midi-file/events->sequence (mt/events (mu text)) 0))
             i (range (.size track))
             :let [e (.get track i)
                   m (.getMessage e)]
             :when (and (instance? ShortMessage m) (= command (.getCommand m)))]
         [(.getTick e) (.getData1 m) (.getData2 m)])
       (sort-by first)
       vec))

(defn- pedal [text]
  (vec (for [[t n v] (sent text ShortMessage/CONTROL_CHANGE) :when (= n 64)] [t v])))

(defn- bends [text]
  (vec (for [[t lsb msb] (sent text ShortMessage/PITCH_BEND)] [t (+ lsb (* 128 msb))])))

(defn- strikes [text]
  (vec (for [[t p v] (sent text ShortMessage/NOTE_ON) :when (pos? v)] [t p])))

(deftest the-pedal-is-controller-64
  (is (= [] (pedal "[c d]")) "nothing unless asked")
  (is (= [50 127] (first (pedal "[!Pedal:1 c d]"))) "pressed once the first note sounds")
  (is (= [127 0] (map second (take 2 (pedal "[!Pedal:1 c !Pedal:0 d]")))) "lifted at the next note")
  (is (= [127 0 127 0] (map second (pedal "[!Pedal:1 c d !Pedal:1 e f]")))
      "written again it is changed, and lifted as the voice ends")
  (is (= [127 0] (map second (pedal "[!Pedal:1 c !Pedal:0 r]"))) "a rest lifts it")
  (is (= 1200 (first (second (pedal "[!Pedal:1 c c !Pedal:0 r]")))) "at the rest, not at the voice's end"))

(deftest a-bend-is-the-pitch-wheel
  (is (= [] (bends "[c d]")))
  (is (= [[0 8533]] (bends "[!bend:1 c d]")) "a semitone up, sent once")
  (is (= [8533 8192] (map second (bends "[!bend:1 c !bend:0 d]"))))
  (is (= [8533 8192] (map second (bends "[c\\bend:1 d]"))) "one note's own")
  (let [glide (map second (bends "[!bend:0<1:1 c1 d]"))]
    (is (< 3 (count glide)) "moves while the note sounds")
    (is (apply < glide))
    (is (= 8533 (last glide))))
  (is (= [8362] (map second (bends "[!bend:0.25 c%25]"))) "added to what a pitch between keys needs"))

(deftest an-echo-repeats-a-note
  (is (= 1 (count (strikes "[c]"))))
  (let [[[a p] & more] (strikes "[!echo:0.25 c]")]
    (is (= [[(+ a 250) p] [(+ a 500) p] [(+ a 750) p]] more)))
  (is (= [50 30 18 11]
         (let [[_ & _ :as ons] (for [[_ _ v] (sent "[!echo:0.25 c]" ShortMessage/NOTE_ON) :when (pos? v)] v)]
           (map #(int (Math/round (* 50.0 (/ % (first ons))))) ons))) "each softer")
  (is (= 8 (count (strikes "[!echo:0.1 x4\\kick x]"))) "drums too"))

(defn- played
  "[[command data1 data2] ...] sent to the synth while :v, what text stores, plays on the
   engine until (done? sent); stop? stops it then, else it is left to end."
  [text done? stop?]
  (let [log (atom [])
        rcv (reify Receiver
              (send [_ m _]
                (when (instance? ShortMessage m)
                  (let [^ShortMessage m m]
                    (swap! log conj [(.getCommand m) (.getData1 m) (.getData2 m)]))))
              (close [_]))]
    (store/read! text)
    (let [eng (engine/engine rcv (repo/registry) :ROOT)]
      (binding [engine/*engine* eng]
        (engine/play :v)
        (loop [waited 0]
          (when (and (< waited 3000) (or (not (done? @log)) (and (not stop?) (engine/busy?))))
            (Thread/sleep 5)
            (recur (+ waited 5))))
        (when stop? (engine/stop! eng))))
    @log))

(defn- pedals [log] (vec (for [[c n v] log :when (and (= c ShortMessage/CONTROL_CHANGE) (= n 64))] v)))

(defn- ons [log] (for [[c p v] log :when (and (= c ShortMessage/NOTE_ON) (pos? v))] p))

(deftest the-engine-lifts-the-pedal
  (let [down? (fn [log] (= [127] (pedals log)))]
    (is (= [127 0] (pedals (played "[v: !tempo:240 !Pedal:1 c1]" down? true))) "at stop")
    (is (= [127 0] (pedals (played "[v: !tempo:300 !Pedal:1 c8]" down? false))) "as the voice ends")))

(deftest the-engine-lifts-the-sostenuto
  (let [log (played "[v: !tempo:300 !Sostenuto:1 c8]" (fn [log] (seq (ons log))) false)]
    (is (= [127 0] (for [[c n v] log :when (and (= c ShortMessage/CONTROL_CHANGE) (= n 66))] v)))))

(deftest the-engine-echoes-and-bends
  (let [log (played "[v: !tempo:300 !echo:0.05 c8]"
                    (fn [log] (and (= 4 (count (ons log)))
                                   (some (fn [[c _ _]] (= c ShortMessage/NOTE_OFF)) log)))
                    false)]
    (is (= 4 (count (ons log))) "the note and three repeats")
    (is (let [[c _ v] (last (filter (fn [[c _ _]] (#{ShortMessage/NOTE_ON ShortMessage/NOTE_OFF} c)) log))]
          (or (= c ShortMessage/NOTE_OFF) (zero? v)))
        "let go after the last of them, which may overlap"))
  (let [log (played "[v: !tempo:300 !bend:1 c8]" #(seq (ons %)) false)]
    (is (some (fn [[c l m]] (and (= c ShortMessage/PITCH_BEND) (= 8533 (+ l (* 128 m))))) log))))

(defn- control [text n]
  (vec (for [[t c v] (sent text ShortMessage/CONTROL_CHANGE) :when (= c n)] [t v])))

(deftest the-sostenuto-goes-down-once-the-note-sounds
  (is (= [50 127] (first (control "[!Sostenuto:1 c d]" 66))))
  (is (= [127 0] (map second (control "[!Sostenuto:1 c !Sostenuto:0 r]" 66))))
  (is (= [] (control "[!Sostenuto:1 c]" 64)) "not the sustain pedal"))

(deftest the-soft-pedal-and-the-sound-controls
  (is (= [127 0] (map second (control "[!Soft:1 c !Soft:0 d]" 67))))
  (doseq [[k n] {"Resonance" 71 "Release" 72 "Attack" 73 "Brightness" 74 "Decay" 75}]
    (is (= [] (control (str "[!" k ":0.5 c]") n)) "0.5 is the instrument's own")
    (is (= [127 64] (map second (control (str "[!" k ":1 c !" k ":0.5 d]") n))) k)))

(deftest recede-and-approach-are-gradual
  (let [cc (fn [text n] (keep #(get (:cc %) n) (filter #(= :note (:kind %)) (mt/events (mu text)))))]
    (is (apply < (cc "[!recede c d e !far f]" 91)) "more reverb")
    (is (apply > (cc "[!recede c d e !far f]" 11)) "softer")
    (is (= [102 102 57 13] (cc "[!far c !approach d e !near f]" 91)) "drier, from where it was")
    (is (apply <= (drop-last (cc "[!far c !approach d e !near f]" 11))))))
