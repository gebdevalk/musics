(ns ^:engine musics.midi.channels-test
  "The MIDI channel pool (musics.midi.channels): a part has a channel of
   its own while one is free, through a change of program or pan, sending
   only what changed; with none free it shares, else gets none.
   And render, which takes its channels from the same pool."
  (:require [clojure.test :refer [deftest is testing]]
            [musics.midi.channels :as ch]
            [musics.midi.file :as midi-file]
            [musics.mu]
            [musics.mu.eval :as e]
            [musics.mu.material :as mt]
            [musics.test-support :refer [with-fresh-session]])
  (:import (javax.sound.midi ShortMessage)))

(defn- takes
  "[pool [[channel sends] …]]: each [path key] taken in turn."
  [pool steps]
  (reduce (fn [[p out] [path key]]
            (let [[p c sends] (ch/take-channel p path key)] [p (conj out [c sends])]))
          [pool []] steps))

(deftest a-fresh-channel-gets-program-and-cc
  (let [[_ [[c sends]]] (takes ch/empty-pool [[[:TA 0] [40 {10 0}]]])]
    (is (= 1 c) "0 is the keyboard's")
    (is (= {:program 40 :cc {10 0}} sends))))

(deftest a-part-alone-keeps-its-channel
  (testing "a pan ramp: one channel, a CC 10 each step"
    (let [[_ out] (takes ch/empty-pool [[[:TA 0] [0 {10 0}]] [[:TA 0] [0 {10 64}]] [[:TA 0] [0 {10 127}]]])]
      (is (= [1 1 1] (map first out)) "one channel for the whole ramp")
      (is (= [{:cc {10 64}} {:cc {10 127}}] (map second (rest out))))))
  (testing "a program change: only the program"
    (let [[_ out] (takes ch/empty-pool [[[:TA 0] [0 {10 64}]] [[:TA 0] [40 {10 64}]]])]
      (is (= [1 1] (map first out)))
      (is (= {:program 40} (second (second out))))))
  (testing "nothing changed: nothing sent"
    (let [[_ out] (takes ch/empty-pool [[[:TA 0] [0 {10 64}]] [[:TA 0] [0 {10 64}]]])]
      (is (nil? (second (second out)))))))

(deftest parts-of-one-timbre-have-channels-of-their-own
  (let [[_ out] (takes ch/empty-pool [[[:TA 0] [0 {10 64}]] [[:TB 0] [0 {10 64}]]])]
    (is (= [1 2] (map first out)))))

(deftest the-channel-free-longest-is-taken
  (let [[pool _] (takes ch/empty-pool [[[:TA 0] [0 {10 64}]] [[:TB 0] [0 {10 64}]]])
        pool     (ch/release-voice (ch/release-voice pool :TB) :TA)
        [_ out]  (takes pool (for [i (range 14)] [[i 0] [0 {10 64}]]))]
    (is (= (concat (range 3 9) (range 10 16) [2 1]) (map first out)) "the unused ones, then as they were freed")))

(defn- full
  "A pool with every channel taken, part i playing program i."
  []
  (first (takes ch/empty-pool (for [i (range 14)] [[i 0] [i {10 64}]]))))

(deftest with-no-channel-free-equal-settings-share
  (let [pool (full)
        [pool [[c sends]]] (takes pool [[[:TZ 0] [3 {10 64}]]])]
    (is (= 4 c))
    (is (nil? sends))
    (testing "a shared channel is never changed: the part that changes leaves it"
      (let [[after [[c' sends']]] (takes pool [[[:TZ 0] [5 {10 64}]]])]
        (is (= 6 c'))
        (is (nil? sends'))
        (is (= [3 {10 64}] (get-in after [:claims 4 :key])))))
    (testing "one that stays equal stays, though a channel is free"
      (let [[_ [[c' sends']]] (takes (ch/release-voice pool 7) [[[:TZ 0] [3 {10 64}]]])]
        (is (= 4 c'))
        (is (nil? sends'))))
    (testing "one that changes takes the channel that is free"
      (let [[_ [[c' sends']]] (takes (ch/release-voice pool 7) [[[:TZ 0] [5 {10 0}]]])]
        (is (= 8 c'))
        (is (= {:program 5 :cc {10 0}} sends'))))))

(deftest with-no-channel-free-the-same-instrument-lends-its-settings
  (let [[pool c sends lent] (ch/take-channel (full) [:TZ 0] [3 {10 0}])
        [_ _ _ again] (ch/take-channel pool [:TZ 0] [3 {10 0}])]
    (is (= 4 c))
    (is (nil? sends))
    (is (= [3 {10 64}] (get-in pool [:claims 4 :key])) "as it was")
    (is (true? lent))
    (is (not again) "said once")
    (testing "it takes its own as soon as one is free"
      (let [[_ c sends] (ch/take-channel (ch/release-voice pool 7) [:TZ 0] [3 {10 0}])]
        (is (= 8 c))
        (is (= {:program 3 :cc {10 0}} sends))))))

(deftest with-no-channel-of-its-instrument-a-part-gets-none
  (let [pool (full)
        [after [[c sends]]] (takes pool [[[:TZ 0] [99 {10 64}]]])]
    (is (nil? c))
    (is (nil? sends))
    (is (= (:claims pool) (:claims after)) "no channel taken from another part")
    (testing "once a voice ends, the next note gets its channel"
      (let [[_ [[c _]]] (takes (ch/release-voice after 0) [[[:TZ 0] [99 {10 64}]]])]
        (is (= 1 c))))))

(defn- rendered
  "[notes ccs] render writes for x (mu text): each note-on as [tick pitch
   channel pan], pan the last CC 10 sent on its channel before it, and
   each CC 10 as [tick channel value]."
  [x]
  (let [s   (midi-file/events->sequence (mt/events (peek (e/run-text [] x))))
        evs (sort-by (fn [[t c]] [t (if (= c ShortMessage/NOTE_ON) 1 0)])
                     (for [tr (.getTracks s) i (range (.size tr))
                           :let [ev (.get tr i) m (.getMessage ev)] :when (instance? ShortMessage m)]
                       [(.getTick ev) (.getCommand ^ShortMessage m) (.getChannel ^ShortMessage m)
                        (.getData1 ^ShortMessage m) (.getData2 ^ShortMessage m)]))
        cc? (fn [[_ c _ d1]] (and (= c ShortMessage/CONTROL_CHANGE) (= d1 10)))]
    [(loop [es evs pan {} out []]
       (if-let [[t c chan d1 d2 :as ev] (first es)]
         (cond (cc? ev) (recur (rest es) (assoc pan chan d2) out)
               (= c ShortMessage/NOTE_ON) (recur (rest es) pan (conj out [t d1 chan (pan chan)]))
               :else (recur (rest es) pan out))
         out))
     (for [[t _ chan _ v :as ev] evs :when (cc? ev)] [t chan v])]))

(deftest render-pans-every-note-of-a-ramp-longer-than-the-pool
  (with-fresh-session
    (let [[notes ccs] (rendered "[!pan:-1.0< c16 d e f g a b c d e f g a b c d e f g a !pan:1.0 b] [!pan:0.0 C3/1] {2}")
          held  (first (filter #(= 48 (second %)) notes))
          ramp  (remove #(= 48 (second %)) notes)]
      (is (= 21 (count ramp)) "every note")
      (is (= (map #(long (Math/round (* 127.0 (/ % 20.0)))) (range 21)) (map #(nth % 3) ramp))
          "each at its own place, from left to right")
      (is (>= 2 (count (distinct (map #(nth % 2) ramp)))) "on one channel, or two -- sharing the held note's at its pan")
      (is (= [[0 (nth held 2) 64]] (filter #(= (nth held 2) (second %)) ccs))
          "the held note's channel set once, its pan untouched while it sounds"))))

(defn- key-events
  "[tick :on|:off channel pitch] of x's file, in the order of a player that takes the tracks in turn."
  [x]
  (let [s (midi-file/events->sequence (mt/events (peek (e/run-text [] x))))]
    (sort-by first
             (for [tr (.getTracks s) i (range (.size tr))
                   :let [ev (.get tr i) m (.getMessage ev)]
                   :when (and (instance? ShortMessage m)
                              (#{ShortMessage/NOTE_ON ShortMessage/NOTE_OFF} (.getCommand ^ShortMessage m)))]
               [(.getTick ev) (if (= ShortMessage/NOTE_ON (.getCommand ^ShortMessage m)) :on :off)
                (.getChannel ^ShortMessage m) (.getData1 ^ShortMessage m)]))))

(def one-channel (assoc ch/empty-pool :free [1]))

(deftest render-releases-a-shared-key-once-its-last-note-ends
  (with-redefs [ch/empty-pool one-channel]
   (with-fresh-session
    (testing "a unison of a short and a long note"
      (let [evs (key-events "{[!tempo:60 c4] [!tempo:60 c1]}")]
        (is (= [:on :on :off] (map second evs)))
        (is (< 3000 (first (last evs))))))
    (testing "a note ending as another voice starts its key"
      (let [evs (key-events "{[!tempo:60 !articulation:1 c4 r4] [!tempo:60 r4 c4]}")]
        (is (= [:on :off :on :off] (map second evs)))
        (is (= [0 999 1000] (map first (take 3 evs))) "off a tick before the next on")))
    (testing "a tie"
      (is (= [:on :off] (map second (key-events "[c4~ c~ c]"))))))))
