(ns musics.matrix
  "What plays of a drum pattern: its cells turned so time is the first index.

   A pattern (musics.pattern) has a string of cells for each drum, time along the string. `realise`
   turns that over into a `byte[][]` with an entry for each step. Entry t holds what sounds at step t
   as `[sound dynamic sound dynamic …]`, the sound the drum's MIDI key, the dynamic the offset to the
   volume (`pattern/cell-dynamic`: -20, 0, +20, +40), the sounds in the order of their keys; a step
   with nothing is one shared empty array (`silence`). Reading step t is one array and a loop over the
   sounds that are there: no lookup, no allocation, no decoding."
  (:require [musics.pattern :as p]))

(def silence
  "The one array every step with nothing in it is."
  (byte-array 0))

(def ^:private ^"[B" dynamic-of
  "The offset of a cell character, by its code."
  (let [a (byte-array 128)]
    (doseq [[c d] p/cell-dynamic] (aset a (int c) (byte d)))
    a))

(def ^:private ^"[Z" sounds-of
  "Does a cell character sound?"
  (let [a (boolean-array 128)]
    (doseq [c (keys p/cell-dynamic)] (aset a (int c) true))
    a))

(defn realise
  "The cells of pattern pat turned so time is the first index: a byte[][] with an entry for each step,
   that step's sounds as [key dynamic key dynamic …], a step with nothing the shared silence. Two
   passes over the tracks: one counts what sounds at each step, one fills."
  [pat]
  (let [n      (int (:length pat))
        tracks (vec (sort-by :program (filter p/track? (:children pat))))
        nr     (count tracks)
        counts (int-array n)]
    (doseq [t tracks]
      (when-not (= n (p/length t))
        (throw (ex-info (str "the track of " (p/drum-name (:program t)) " has " (p/length t)
                             " cells, the pattern " n) {:drum (:program t)}))))
    (dotimes [i nr]
      (let [^String v (:values (nth tracks i))]
        (dotimes [s n]
          (when (aget sounds-of (int (.charAt v (int s))))
            (aset counts s (inc (aget counts s)))))))
    (let [out  (object-array n)
          fill (int-array n)]
      (dotimes [s n]
        (aset out s (if (zero? (aget counts s)) silence (byte-array (* 2 (aget counts s))))))
      (dotimes [i nr]
        (let [t (nth tracks i) ^String v (:values t) k (byte (:program t))]
          (dotimes [s n]
            (let [c (int (.charAt v (int s)))]
              (when (aget sounds-of c)
                (let [^bytes col (aget out s) j (* 2 (aget fill s))]
                  (aset col j k)
                  (aset col (inc j) (aget dynamic-of c))
                  (aset fill s (inc (aget fill s)))))))))
      out)))

(defn sounds
  "How many sounds step t of realised form cols has."
  [^objects cols t]
  (quot (alength ^bytes (aget cols t)) 2))

(defn sound-at
  "The sound (MIDI key) of the i-th sound of step t."
  [^objects cols t i]
  (long (aget ^bytes (aget cols t) (* 2 i))))

(defn dynamic-at
  "The dynamic offset of the i-th sound of step t."
  [^objects cols t i]
  (long (aget ^bytes (aget cols t) (inc (* 2 i)))))

(defn step
  "What sounds at step t as a vector of [sound dynamic], for looking at (playing reads the array)."
  [^objects cols t]
  (mapv (fn [i] [(sound-at cols t i) (dynamic-at cols t i)]) (range (sounds cols t))))

(defn steps
  "Every step of cols as a vector of what step returns."
  [^objects cols]
  (mapv #(step cols %) (range (alength cols))))
