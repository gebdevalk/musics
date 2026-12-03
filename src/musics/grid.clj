(ns musics.grid
  "Drum patterns as mu's words: a pattern is music a word makes, changes and plays like any other, and R!
   stores. A function here is the mu word of its name, its arguments taken from the stack, the pattern
   first (see musics.music; musics.pattern is the pattern itself and what a cell is).

       \"4/4\" 4 grid                      a new pattern of 4 measures of 4/4, no tracks yet (\"4/4\" grid: 1)
       \"kick\" \"x...x...x...x...\" track  a drum's cells; written for one measure it goes round the pattern
       :beat R!   ->                      stored and played, once; 4 times, repeat it as any music"
  (:require [clojure.string :as str]
            [musics.domain :as d]
            [musics.input.reader.builder :as builder]
            [musics.mu.value :as v]
            [musics.pattern :as p]
            [musics.registries :as reg]
            [musics.repo :as repo]))

(defn- fail [& parts] (throw (ex-info (str/join " " parts) {})))

(defn- pattern-of
  "The pattern node x is, or an error naming word."
  [word x]
  (let [n (when (v/material? x) (v/node x))]
    (when-not (and (d/pattern? n) (every? p/track? (:children n)))
      (fail word "needs a drum pattern (\"4/4\" 4 grid), got" (pr-str (if (v/material? x) (:type n) x))))
    n))

(defn- changed
  "Material x with its pattern node changed by f."
  [word x f]
  (let [n (pattern-of word x)]
    (assoc-in x [:repo (:id x)] (f n))))

(defn- fresh-id
  "A pattern id (:pat1 …) neither stored nor given out, the counter spent as a read literal's is."
  []
  (let [prefix (get builder/id-prefixes :PATTERN)
        taken  (fn [k] (some? (repo/current k)))
        n      (loop [n (inc (get-in @reg/session [:auto-ids :PATTERN] 0))]
                 (if (taken (keyword (str prefix n))) (recur (inc n)) n))]
    (swap! reg/session assoc-in [:auto-ids :PATTERN] n)
    (keyword (str prefix n))))

(defn- drum-of [word d]
  (try (p/drum-key d)
       (catch clojure.lang.ExceptionInfo e (fail word (ex-message e)))))

(defn- cells-of
  "The cells written in s, spaces and bars left out, as a string of the pattern's length: one
   measure, or any part that goes into the pattern a whole number of times, is gone round."
  [word n s]
  (let [cs (str/replace s #"[\s|]" "")
        k  (count cs)]
    (doseq [c cs]
      (when-not (p/cell? c) (fail word (pr-str (str c)) "is no cell: . x > ^ or -")))
    (when (or (zero? k) (pos? (mod (:length n) k)))
      (fail word "needs cells that go round the pattern's" (:length n) "(" (p/measures n) "measures):" k "do not"))
    (apply str (repeat (quot (:length n) k) cs))))

(defn grid
  "A new drum pattern of a meter (\"4/4\", \"7/8\", \"223\") and a number of measures (1 when not given),
   with no tracks. A cell is a sixteenth note: 16 in a measure of 4/4. Its tracks are made with track,
   a cell changed with cell: \"4/4\" 2 grid, or \"4/4\" grid for one measure"
  {:mu {:optional {:measures integer?}}}
  ([meter] (grid meter 1))
  ([meter measures]
   (let [pat (try (p/pattern meter measures)
                  (catch clojure.lang.ExceptionInfo e (fail (ex-message e)))
                  (catch IllegalArgumentException _ (fail "no meter:" (pr-str meter) "-- \"4/4\", \"7/8\" or the factors \"223\"")))
         id  (fresh-id)]
     (v/->Material id {id (d/pattern-node id nil pat)}))))

(defn track
  "The pattern with drum d's cells set from a string: . off, x a hit, > accent, ^ marcato, - ghost
   (a quiet one). Cells for one measure, or any part that goes into the pattern evenly, go round it;
   spaces and | are for reading: x grid \"kick\" \"x...|x...|x...|x...\" track"
  [x d cells]
  (when-not (string? cells) (fail "needs the cells as a string, got" (pr-str cells)))
  (changed "track" x
           (fn [n]
             (let [k (drum-of "track" d)]
               (p/set-track-values n k (cells-of "track" n cells))))))

(defn untrack
  "The pattern without drum d's track."
  [x d]
  (changed "untrack" x #(p/remove-track % (drum-of "untrack" d))))

(defn cell
  "The pattern with cell i (from 0) of drum d set to c, a one-character string: . x > ^ or -. The drum's
   track is made when it has none: x \"snare\" 4 \">\" cell"
  [x d i c]
  (when-not (and (string? c) (= 1 (count c)) (p/cell? (first c)))
    (fail "cell: needs one of . x > ^ - as a string, got" (pr-str c)))
  (changed "cell" x
           (fn [n]
             (try (p/set-pattern-cell n (drum-of "cell" d) i (first c))
                  (catch clojure.lang.ExceptionInfo e (fail "cell:" (ex-message e)))))))

(defn hex
  "The hits of drum d as hex, a digit for each four cells, the first cell the high bit: four on the
   floor is 8888 per measure. For looking at a rhythm, a text of its own"
  [x d]
  (let [n (pattern-of "hex" x)
        t (or (p/track-of n (drum-of "hex" d)) (fail "hex: the pattern has no track for" (pr-str d)))]
    (p/hex (p/hits-plane t) (:length n))))
