(ns musics.common.tuning
  "Tunings: what each of the twelve keys of an octave sounds. A tuning is a plain map, {:name
   :cents :root}: :cents holds twelve values, the cents of each key above the table's start
   (nil for 12edo, where there is nothing to look up), and :root the pitch class the table
   starts on, nil to start on the tonic of the key in force."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]))

(def equal
  "The default: equal temperament."
  {:name "12edo" :cents nil :root nil})

(defn ratio->cents
  "The size of the interval r (3/2) in cents."
  [r]
  (/ (* 1200.0 (Math/log (double r))) (Math/log 2.0)))

(def ^:private built-ins
  "Name -> the twelve keys' cents, from the table's start."
  {"12edo"       nil
   ;; 5-limit just intonation
   "just"        (mapv ratio->cents [1 16/15 9/8 6/5 5/4 4/3 45/32 3/2 8/5 5/3 9/5 15/8])
   "pythagorean" (mapv ratio->cents [1 256/243 9/8 32/27 81/64 4/3 729/512 3/2 128/81 27/16 16/9 243/128])
   ;; quarter-comma meantone: the fifths a quarter of a comma narrow, the thirds pure
   "meantone"    [0.0 76.049 193.157 310.265 386.314 503.422 579.471 696.578 772.627 889.735
                  1006.843 1082.892]})

(def ^:private pc-names ["C" "C#" "D" "E&" "E" "F" "F#" "G" "A&" "A" "B&" "B"])

(defn spec
  "Tuning t as !tuning: writes it: just, just.D."
  [{:keys [name root]}]
  (cond-> name root (str "." (pc-names root))))

;; ── Scala .scl ────────────────────────────────────────────

(defn- scl-pitch
  "One pitch line of a .scl file, in cents: a value with a . is cents, else a ratio or a whole
   number; whatever follows it on the line is a comment."
  [line]
  (let [token (first (str/split (str/trim line) #"\s+"))]
    (cond
      (str/includes? token ".") (Double/parseDouble token)
      (re-matches #"\d+(/\d+)?" token)
      (let [[n d] (str/split token #"/")]
        (ratio->cents (/ (bigint n) (bigint (or d "1")))))
      :else (throw (ex-info (str "not a pitch: " token) {:line line})))))

(defn parse-scl
  "The twelve keys' cents of the .scl text: its description, the number of pitches, then a
   pitch a line, the last the period. ! starts a comment line. Only a scale of twelve pitches
   repeating at the octave fits the keys."
  [text]
  (let [[_description n & pitches] (remove #(str/starts-with? % "!") (str/split-lines text))
        n (some-> n str/trim (str/split #"\s+") first parse-long)]
    (when-not (= 12 n)
      (throw (ex-info (str "a tuning needs 12 pitches, this scale has " n) {:pitches n})))
    (let [cents  (mapv scl-pitch (take 12 pitches))
          period (peek cents)]
      (when-not (and (= 12 (count cents)) (< (abs (- period 1200.0)) 0.001))
        (throw (ex-info "a tuning needs 12 pitches, the last the octave (2/1)" {:cents cents})))
      (into [0.0] (pop cents)))))

(defn- scl-file
  "name.scl, in the working directory or in tunings/ under it."
  [name]
  (first (filter #(.isFile ^java.io.File %)
                 [(io/file (str name ".scl")) (io/file "tunings" (str name ".scl"))])))

;; ── spec ──────────────────────────────────────────────────

(def ^:private letter-pcs {"c" 0 "d" 2 "e" 4 "f" 5 "g" 7 "a" 9 "b" 11})

(defn- root-pc [s]
  (let [[_ letter accidental] (re-matches #"(?i)([a-g])([#&]?)" s)]
    (mod (+ (letter-pcs (str/lower-case letter)) (case accidental "#" 1 "&" -1 0)) 12)))

(defn tuning
  "The tuning spec names, as !tuning: writes it: a built-in or a .scl file's name, with .D or
   .F# after it to start the table there whatever the key."
  [spec]
  (let [[_ name root] (re-matches #"(.*?)(?:\.([A-Ga-g][#&]?))?" spec)
        cents (if (contains? built-ins name)
                (built-ins name)
                (if-let [f (scl-file name)]
                  (try (parse-scl (slurp f))
                       (catch Exception e
                         (throw (ex-info (str f ": " (ex-message e)) {:file (str f)} e))))
                  (throw (ex-info (str "no tuning " name ": " (str/join ", " (sort (keys built-ins)))
                                       ", or a file " name ".scl")
                                  {:tuning name}))))]
    {:name name :cents cents :root (some-> root root-pc)}))

(defn tune
  "The pitch (a MIDI number, perhaps fractional) as tuning t sounds it: its key's place in the
   table, which starts on t's root or else on tonic (a pitch class), the start itself staying
   where it was. A pitch between two keys takes the nearer one's, halfway the lower's."
  [{:keys [cents root]} tonic pitch]
  (if cents
    (let [k (long (Math/ceil (- (double pitch) 0.5)))
          i (Math/floorMod (long (- k (or root tonic))) 12)]
      (+ pitch (- (/ (nth cents i) 100.0) i)))
    pitch))
