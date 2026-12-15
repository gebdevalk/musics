(ns musics.common.tuning
  "Tunings: what each of the twelve keys of an octave sounds. A tuning is a table or a fifth,
   a plain map either way. A table is {:name :cents :root}: :cents holds twelve values, the
   cents of each key above the table's start (nil for 12edo, where there is nothing to look
   up), and :root the pitch class the table starts on, nil to start on the tonic of the key in
   force -- unless a .kbm file fixed the start (:start). A scale of fewer than twelve pitches is
   mapped onto the keys as the table is made, so tune knows nothing of it.

   An equal division (12edo, 19edo, ...) also holds :divisions, its steps to the octave, which the
   step marks ^ and _ count in.

   A tuning made of one fifth (pythagorean, meantone, 19edo) holds its size, :fifth, in cents:
   a note sounds by how many fifths its spelling stands from the start, so c# and d& differ.
   For a moment's notes it becomes a table (fifth-table), :root-fifths saying where on the
   chain a written .D stands."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]))

(def equal
  "The default: equal temperament."
  {:name "12edo" :cents nil :root nil :divisions 12})

(defn ratio->cents
  "The size of the interval r (3/2) in cents."
  [r]
  (/ (* 1200.0 (Math/log (double r))) (Math/log 2.0)))

(def ^:private built-ins
  "Name -> what the tuning is made of: the twelve keys' cents from the table's start, or a
   fifth."
  {"12edo"       {:cents nil :divisions 12}
   ;; 5-limit just intonation
   "just"        {:cents (mapv ratio->cents [1 16/15 9/8 6/5 5/4 4/3 45/32 3/2 8/5 5/3 9/5 15/8])}
   ;; pure fifths
   "pythagorean" {:fifth (ratio->cents 3/2)}
   ;; quarter-comma meantone: four fifths make a pure third
   "meantone"    {:fifth (/ (ratio->cents 5) 4)}
   ;; other meantones, the fifth narrowed by a part of the syntonic comma (81/80): Salinas's
   ;; third-comma (pure minor thirds), Zarlino's 2/7 and Silbermann's sixth
   "salinas"     {:fifth (- (ratio->cents 3/2) (/ (ratio->cents 81/80) 3))}
   "zarlino"     {:fifth (- (ratio->cents 3/2) (* 2/7 (ratio->cents 81/80)))}
   "silbermann"  {:fifth (- (ratio->cents 3/2) (/ (ratio->cents 81/80) 6))}})

(defn- divisions
  "{:fifth :divisions} for name as Nedo, n equal divisions of the octave: the step nearest a pure fifth;
   nil when name is not one."
  [name]
  (when-let [n (some-> (re-matches #"(\d{1,4})edo" name) second parse-long)]
    (let [fifth (if (zero? n) 0.0 (/ (* 1200.0 (Math/round (/ (* n (ratio->cents 3/2)) 1200.0))) n))]
      ;; outside 4/7 to 3/5 of the octave the chain of fifths no longer spells a scale
      (when-not (<= 685.7 fifth 720.0)
        (throw (ex-info (str name " has no fifth that note names can follow") {:tuning name})))
      {:fifth fifth :divisions n})))

(def ^:private letter-fifths
  "Where each natural stands on the chain of fifths, C 0."
  {\f -1 \c 0 \g 1 \d 2 \a 3 \e 4 \b 5})

(defn fifths
  "Where [letter accidental] stands on the chain of fifths, C 0: D is 2, C# 7, D& -5."
  [[letter accidental]]
  (+ (letter-fifths letter) (* 7 accidental)))

(defn offset
  "The cents a note k fifths from the start sounds off its key, under fifths of size fifth."
  [fifth k]
  (* k (- fifth 700.0)))

(def ^:private usual-chain
  "key from the start -> fifths, for the keys no sounding note says: E& up to G# on C."
  (into {} (map (fn [k] [(Math/floorMod (* 7 k) 12) k])) (range -3 9)))

(defn fifth-table
  "The twelve keys' cents from the start under fifths of size fifth, for notes standing ks
   fifths from it: each note's key as it is spelled (the last wins a key two spell), the others
   as usual."
  [fifth ks]
  (let [by (reduce (fn [m k] (assoc m (Math/floorMod (* 7 (long k)) 12) k)) usual-chain ks)]
    (mapv (fn [i] (+ (* 100.0 i) (offset fifth (by i)))) (range 12))))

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
  "The pitches of the .scl text, in cents above its 1/1, which leads them; the period, the
   octave, is left out. The text is a description, the number of pitches, then a pitch a line,
   the last the period; ! starts a comment line. A tuning takes 1 to 12 pitches an octave, to
   fit the keys; a scale (most) of any number."
  ([text] (parse-scl text 12))
  ([text most]
  (let [[_description n & pitches] (remove #(str/starts-with? % "!") (str/split-lines text))
        n (some-> n str/trim (str/split #"\s+") first parse-long)]
    (when-not (and n (<= 1 n most))
      (throw (ex-info (str "a tuning has 1 to " most " pitches an octave, this scale has " n) {:pitches n})))
    (let [cents (mapv scl-pitch (take n pitches))]
      (when-not (and (= n (count cents)) (< (abs (- (peek cents) 1200.0)) 0.001))
        (throw (ex-info (str "a tuning needs its " n " pitches, the last the octave (2/1)")
                        {:cents cents})))
      (into [0.0] (pop cents))))))

;; ── the keys ──────────────────────────────────────────────

(defn- default-map
  "Which of the twelve keys (from the table's start) plays each of n steps: five on C D E G A,
   seven on the white keys, any other number spread evenly."
  [n]
  (let [keys (case n
               5 [0 2 4 7 9]
               7 [0 2 4 5 7 9 11]
               (mapv #(Math/round (/ (* 12.0 %) n)) (range n)))]
    (mapv (zipmap keys (range n)) (range 12))))

(defn table
  "The twelve keys' cents for a scale's steps (cents, the 1/1 first) laid out by degrees, one
   for each key from the table's start: the step it plays, counting on into higher octaves, or
   nil. A key with none sounds as the nearest mapped key below it does."
  [steps degrees]
  (let [n     (count steps)
        cents (fn [d] (+ (nth steps (Math/floorMod (long d) (long n))) (* 1200.0 (Math/floorDiv (long d) (long n)))))
        own   (mapv #(some-> % cents) degrees)]
    (when-not (some some? own)
      (throw (ex-info "the mapping leaves every key out" {})))
    (let [last-own (- (peek (vec (remove nil? own))) 1200.0)]
      (vec (rest (reductions (fn [below c] (or c below)) last-own own))))))

(defn parse-kbm
  "The .kbm text as {:middle :note :frequency :degrees}: the key that plays the 1/1, a key and
   the frequency it sounds, and the scale degree of each of the twelve keys from the middle one
   (nil for x, or a line left off). The lines, ! starting a comment: the map's size, the first
   and last keys retuned (not used: all are), the middle key, the reference key, its
   frequency, the degree of the octave, then the degrees. Only a map of twelve keys to the
   octave of an n-step scale fits."
  [text n]
  (let [[size _first _last middle note frequency octave & degrees]
        (for [line (str/split-lines text)
              :let [t (str/trim line)]
              :when (not (or (str/blank? t) (str/starts-with? t "!")))]
          (first (str/split t #"\s+")))
        [size middle note octave] (map #(some-> % parse-long) [size middle note octave])
        frequency (some-> frequency parse-double)]
    (when-not (and size middle note frequency octave)
      (throw (ex-info "a mapping needs its seven header lines" {})))
    (when-not (= 12 size)
      (throw (ex-info (str "a mapping of 12 keys is needed, this one has " size) {:size size})))
    (when-not (= n octave)
      (throw (ex-info (str "the octave is degree " n " of this scale, the mapping says " octave)
                      {:octave octave})))
    {:middle middle :note note :frequency frequency
     :degrees (mapv (fn [i] (let [d (nth degrees i "x")]
                              (when-not (= "x" (str/lower-case d))
                                (or (parse-long d) (throw (ex-info (str "not a degree: " d) {}))))))
                    (range 12))}))

(defn mapped
  "The table and the start {:cents :start} of a scale's steps under a parsed .kbm: the middle
   key starts the table, and every entry is moved so that the reference key sounds at its
   frequency."
  [steps {:keys [middle note frequency degrees]}]
  (let [cents (table steps degrees)
        i     (Math/floorMod (long (- note middle)) 12)
        ;; the reference frequency as a MIDI number, A4 (69) being 440 Hz
        wanted (+ 69 (/ (* 12 (Math/log (/ frequency 440.0))) (Math/log 2.0)))
        shift  (* 100.0 (- wanted (+ (- note i) (/ (nth cents i) 100.0))))]
    {:cents (mapv #(+ % shift) cents) :start (mod middle 12)}))

(defn- tuning-files
  "[scl kbm] of the tuning name: files here or in tunings/ under it, else the ones that come
   with mu (resources/musics/tunings, in the jar); kbm nil when there is none beside the scl;
   nil when there is no scl."
  [name]
  (let [here  (fn [ext] (for [dir ["" "tunings/"]
                              :let [f (io/file (str dir name ext))]]
                          (when (.isFile f) f)))
        mine  (some (fn [[scl kbm]] (when scl [scl kbm])) (map vector (here ".scl") (here ".kbm")))
        ships (fn [ext] (io/resource (str "musics/tunings/" name ext)))]
    (or mine (when-let [scl (ships ".scl")] [scl (ships ".kbm")]))))

(defn- read-file
  "(f (slurp file)), its failure naming the file."
  [file f]
  (try (f (slurp file))
       (catch Exception e
         (throw (ex-info (str file ": " (ex-message e)) {:file (str file)} e)))))

(defn- from-files
  "The table of name.scl, laid on the keys by name.kbm when there is one beside it."
  [name]
  (if-let [[scl kbm] (tuning-files name)]
    (let [steps (read-file scl parse-scl)]
      (if kbm
        (read-file kbm #(mapped steps (parse-kbm % (count steps))))
        {:cents (table steps (default-map (count steps)))}))
    (throw (ex-info (str "no tuning " name ": " (str/join ", " (sort (keys built-ins)))
                         ", Nedo (19edo), or a file " name ".scl")
                    {:tuning name}))))

;; ── scales ────────────────────────────────────────────────

(defn scale-steps
  "The cents above the tonic of each step of the scale name, the tonic 0.0 first and the octave
   left out, or nil: the pitches of a .scl file of that name (your own, else one that comes
   with mu), of any number, or the keys of a built-in table (just). A scale is the same file as
   a tuning, read for its pitches rather than laid on the twelve keys."
  [name]
  (if-let [[scl _] (tuning-files name)]
    (read-file scl #(parse-scl % 1000))
    (some-> (built-ins name) :cents vec)))

;; ── spec ──────────────────────────────────────────────────

(def ^:private letter-pcs {"c" 0 "d" 2 "e" 4 "f" 5 "g" 7 "a" 9 "b" 11})

(defn- root-pc [s]
  (let [[_ letter accidental] (re-matches #"(?i)([a-g])([#&]?)" s)]
    (mod (+ (letter-pcs (str/lower-case letter)) (case accidental "#" 1 "&" -1 0)) 12)))

(defn- root-fifths [s]
  (let [[_ letter accidental] (re-matches #"(?i)([a-g])([#&]?)" s)]
    (fifths [(first (str/lower-case letter)) (case accidental "#" 1 "&" -1 0)])))

(defn tuning
  "The tuning spec names, as !tuning: writes it: a built-in, Nedo or a .scl file's name, with
   .D or .F# after it to start the table there whatever the key."
  [spec]
  (let [[_ name root] (re-matches #"(.*?)(?:\.([A-Ga-g][#&]?))?" spec)
        found (or (built-ins name)
                  (when (tuning-files name) (from-files name)) ; a file of that name wins over Nedo
                  (divisions name)
                  (from-files name))]
    (cond-> (assoc found :name name :root (some-> root root-pc))
      (and root (:fifth found)) (assoc :root-fifths (root-fifths root)))))

(defn tune
  "The pitch (a MIDI number, perhaps fractional) as tuning t sounds it: its key's place in the
   table, which starts on t's root, else where its .kbm says, else on tonic (a pitch class).
   Without a .kbm the start itself stays where it was. A pitch between two keys takes the
   nearer one's, halfway the lower's."
  [{:keys [cents root start]} tonic pitch]
  (if cents
    (let [k (long (Math/ceil (- (double pitch) 0.5)))
          i (Math/floorMod (long (- k (or root start tonic))) 12)]
      (+ pitch (- (/ (nth cents i) 100.0) i)))
    pitch))

(defn reference-shift
  "The semitones a written A frequency a4 (Hz) moves a tuned pitch: from 440, on which the
   keys of a tuning stand, or for a tuning a .kbm fixed, from what its A sounds -- so that A
   then sounds at a4."
  [{:keys [start] :as tuning} a4]
  (- (/ (* 12 (Math/log (/ a4 440.0))) (Math/log 2.0))
     (if start (- (tune tuning start 69) 69) 0)))

(defn octave-offsets
  "The cents by which each key of the octave from C sounds off equal temperament under tuning
   with its table on tonic, and A at a4 Hz when one is written: what a channel is retuned by.
   nil when nothing moves, or a key moves further than the 100 cents the message holds."
  [{:keys [cents] :as tuning} tonic a4]
  (when (or cents a4)
    (let [shift   (if a4 (reference-shift tuning a4) 0)
          offsets (mapv (fn [k]
                          (let [p (+ 60 k)]
                            (/ (Math/round (* 10000.0 (- (+ (tune tuning tonic p) shift) p))) 100.0)))
                        (range 12))]
      (when (and (some (complement zero?) offsets)
                 (every? #(<= (abs %) 100.0) offsets))
        offsets))))
