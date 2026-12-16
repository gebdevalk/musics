(ns musics.pedal-bend-delay-test
  "The sustain pedal (!Pedal:), the pitch bend (!bend:) and the echo (!Delay:), read off the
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
  (is (= [[0 12288]] (bends "[!bend:1 c d]")) "a semitone up, sent once")
  (is (= [12288 8192] (map second (bends "[!bend:1 c !bend:0 d]"))))
  (is (= [12288 8192] (map second (bends "[c\\bend:1 d]"))) "one note's own")
  (let [glide (map second (bends "[!bend:0<1:1 c1 d]"))]
    (is (< 3 (count glide)) "moves while the note sounds")
    (is (apply < glide))
    (is (= 12288 (last glide))))
  (is (= [10240] (map second (bends "[!bend:0.25 c%25]"))) "added to what a pitch between keys needs"))

(deftest a-delay-repeats-a-note
  (is (= 1 (count (strikes "[c]"))))
  (let [[[a p] & more] (strikes "[!Delay:0.25 c]")]
    (is (= [[(+ a 250) p] [(+ a 500) p] [(+ a 750) p]] more)))
  (is (= [50 30 18 11]
         (let [[_ & _ :as ons] (for [[_ _ v] (sent "[!Delay:0.25 c]" ShortMessage/NOTE_ON) :when (pos? v)] v)]
           (map #(int (Math/round (* 50.0 (/ % (first ons))))) ons))) "each softer")
  (is (= 8 (count (strikes "[!Delay:0.1 x4\\kick x]"))) "drums too"))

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

(deftest the-engine-echoes-and-bends
  (let [log (played "[v: !tempo:300 !Delay:0.05 c8]"
                    (fn [log] (and (= 4 (count (ons log)))
                                   (some (fn [[c _ _]] (= c ShortMessage/NOTE_OFF)) log)))
                    false)]
    (is (= 4 (count (ons log))) "the note and three repeats")
    (is (let [[c _ v] (last (filter (fn [[c _ _]] (#{ShortMessage/NOTE_ON ShortMessage/NOTE_OFF} c)) log))]
          (or (= c ShortMessage/NOTE_OFF) (zero? v)))
        "let go after the last of them, which may overlap"))
  (let [log (played "[v: !tempo:300 !bend:1 c8]" #(seq (ons %)) false)]
    (is (some (fn [[c l m]] (and (= c ShortMessage/PITCH_BEND) (= 12288 (+ l (* 128 m))))) log))))
