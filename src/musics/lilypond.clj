(ns musics.lilypond
  "What a performance would be on paper: the events of musics.events, read with
   :written? true, as LilyPond text -- a staff for each voice, the highest
   first. Repeats, shuffles and algorithms are written out as they play;
   pitches are the ones that sound, spelled as they were written; a note's
   length is its written one, so a fermata or a trill stays a mark. LilyPond
   splits a note over a bar line and ties it itself.

   Left out: drums, dynamics, slurs, slides, swells and repeat signs; a pitch
   between the keys is written as the nearest one."
  (:require [clojure.string :as str]
            [musics.common.music-data :as data]
            [musics.common.music-elements :as el]
            [musics.domain :as d]
            [musics.input.reader.leaf-parser :as lp]))

;; ============================================================
;; Pitches and keys
;; ============================================================

(def ^:private accidentals {"" "" "n" "" "#" "is" "##" "isis" "&" "es" "&&" "eses"})

(defn- pitch->ly
  "Absolute musics pitch text (\"B&3/\") as LilyPond's (\"bes\"): c' is C4."
  [text]
  (when-let [[_ letter acc octave] (re-matches #"([A-G])(##|&&|#|&|n)?([0-9])/" text)]
    (let [marks (- (parse-long octave) 3)]
      (str (str/lower-case letter) (accidentals (or acc ""))
           (apply str (repeat (abs marks) (if (pos? marks) "'" ",")))))))

(defn- ly-pitches
  "leaf's pitches, moved by shift semitones, as LilyPond names."
  [leaf shift ks warn!]
  (let [exact (map #(+ % shift) (:pitches leaf))
        keys' (map #(long (Math/round (double %))) exact)]
    (when (some true? (map (fn [p k] (not (== p k))) exact keys'))
      (warn! "a pitch between the keys is written as the nearest one"))
    (vec (map (fn [text midi] (or (pitch->ly text) (pitch->ly (lp/spell-pitch midi nil ks))))
              (lp/pitch-texts leaf keys' ks)
              keys'))))

(def ^:private modes
  {:major "major" :minor "minor" :ionian "ionian" :dorian "dorian" :phrygian "phrygian"
   :lydian "lydian" :mixolydian "mixolydian" :aeolian "aeolian" :locrian "locrian"
   :harmonic-minor "minor" :melodic-minor "minor"})

(defn- ly-key [ks]
  (when-let [mode (some-> ks :scale :name modes)]
    (let [tonic (first (str/split (el/key->str ks) #"\."))]
      ;; octave 3 is LilyPond's unmarked one: \key takes a note name
      (str "\\key " (pitch->ly (str (subs tonic 0 1) (str/replace (subs tonic 1) "b" "&") "3/"))
           " \\" mode))))

;; ============================================================
;; Durations
;; ============================================================

(def ^:private note-values
  [[4 "\\longa"] [2 "\\breve"] [1 "1"] [1/2 "2"] [1/4 "4"] [1/8 "8"]
   [1/16 "16"] [1/32 "32"] [1/64 "64"] [1/128 "128"]])

(defn- power-of-two? [n] (let [n (biginteger n)] (= 1 (.bitCount n))))

(defn- tuplet-of
  "The factor a length that is no sum of note values is played at: 2/3 for a
   twelfth, a triplet eighth; nil for any other."
  [r]
  (let [den (if (ratio? r) (denominator r) 1)
        odd (loop [n den] (if (even? n) (recur (quot n 2)) n))]
    (when (> odd 1)
      (/ (loop [p 1] (if (< (* 2 p) odd) (recur (* 2 p)) p)) odd))))

(defn- written-values
  "r, a sum of powers of two, as note values with up to two dots, longest
   first: 5/8 is (\"2\" \"8\")."
  [r]
  (loop [r r out []]
    (if-let [[v nm] (first (filter #(<= (first %) r) note-values))]
      (let [dots (cond (>= r (* v 7/4)) 2 (>= r (* v 3/2)) 1 :else 0)]
        (recur (- r (* v (- 2 (/ 1 (bit-shift-left 1 dots)))))
               (conj out (str nm (apply str (repeat dots "."))))))
      out)))

;; ============================================================
;; One note or rest
;; ============================================================

(def ^:private ornaments
  #{"prall" "upprall" "downprall" "prallprall" "lineprall" "prallmordent" "mordent"
    "upmordent" "downmordent" "trill" "turn" "reverseturn" "shortfermata" "fermata"
    "longfermata" "verylongfermata"})

(defn- marks
  "[tremolo post] -- what is written right after the duration, and after that."
  [leaf]
  (let [modifiers (into {} (:modifiers leaf))
        tremolo   (some->> (modifiers "tremolo") (str ":"))
        art       (when (d/pitched? leaf)
                    (lp/articulation-spelling [(:articulation leaf) (or (:dynamic leaf) 0)]))
        ornament  (some-> (modifiers "ornament") (str/replace "\\" "") ornaments)]
    [(str tremolo)
     (str (when (not= art "\\ghost") art) (some->> ornament (str "\\")))]))

(defn- item-text
  "An item as LilyPond: its note values, tied to each other when it has pitches."
  [{:keys [dur pitches marks tie?]}]
  (let [[tremolo post] marks
        head  (cond (nil? pitches)       "r"
                    (= 1 (count pitches)) (first pitches)
                    :else                (str "<" (str/join " " pitches) ">"))
        texts (map-indexed (fn [i v] (str head v tremolo (when (zero? i) post)))
                           (written-values dur))]
    (str (str/join (if pitches "~ " " ") texts) (when (and tie? pitches) "~"))))

;; ============================================================
;; One voice
;; ============================================================

(defn- timed [dur]
  (if-let [k (tuplet-of dur)]
    {:dur (/ dur k) :k k :real dur}
    {:dur dur :k nil :real dur}))

(defn- holds
  "Where the score pauses: written onset -> [length mark] of the longest note
   or rest with a fermata there, in any voice."
  [noted]
  (reduce (fn [out {:keys [at written]}]
            (let [[_ post] (marks written)
                  mark (re-find #"\\[a-z]*fermata" post)
                  dur  (d/part-duration written)]
              (if (and mark (> dur (first (get out at [0]))))
                (assoc out at [dur mark])
                out)))
          (sorted-map)
          noted))

(defn- silence
  "Rests from from to to; where the others have a fermata, a rest of that
   length with it, so a voice that waits waits as long as they play."
  [holds from to]
  (let [[out pos] (reduce (fn [[out pos] [at [dur mark]]]
                            (if (and (>= at pos) (<= (+ at dur) to))
                              [(-> out
                                   (cond-> (< pos at) (conj (timed (- at pos))))
                                   (conj (assoc (timed dur) :marks ["" mark])))
                               (+ at dur)]
                              [out pos]))
                          [[] from]
                          (subseq holds >= from < to))]
    (cond-> out (< pos to) (conj (timed (- to pos))))))

(defn- untie
  "items with no tie on the last one: nothing follows that it could go on to."
  [items]
  (cond-> items (seq items) (assoc-in [(dec (count items)) :tie?] false)))

(defn- voice-items
  "A voice's events as they come as items {:dur :k :real :pitches :marks
   :tie? :pre}, the gaps between them filled with rests, up to end. :pre is
   what is written before the item: the meter, key and tempo where they
   change. A tie ends with the voice (a :voice event), as the sound does."
  [events end holds tempo? warn!]
  (loop [[e & more :as es] events, pos 0, out [], held nil, meter nil, ks nil, tempo nil]
    (cond
      (empty? es)
      (cond-> (untie out) (< pos end) (into (silence holds pos end)))

      (= :voice (:kind e))
      (recur more pos (untie out) nil meter ks tempo)

      :else
      (let [{:keys [written at kind shift]} e
            dur    (d/part-duration written)
            n      (count out)
            out    (cond-> out (< pos at) (into (silence holds pos at)))
            m      (some-> (:meter e) (select-keys [:num :den]))
            k'     (ly-key (:key e))
            bpm    (when (and tempo? (:tempo e)) (Math/round (double (:tempo e))))
            pre    (cond-> []
                     (and m (not= m meter)) (conj (str "\\time " (:num m) "/" (:den m)))
                     (and (nil? meter) (:partial e))
                     (conj (str "\\partial " (first (written-values (:partial e)))))
                     (and k' (not= k' ks)) (conj k')
                     (and bpm (not= bpm tempo)) (conj (str "\\tempo 4 = " bpm)))
            ;; after a tie the note goes on, whatever is written there, a rest too
            pitches (or held
                        (when (= kind :note)
                          (ly-pitches written shift (or (:key written) (:key e)) warn!)))
            tie?   (boolean (:tied written))
            ;; a voice that comes in late has its meter and key before its first rest
            late?  (and (zero? n) (zero? pos) (pos? at))
            out    (cond-> out late? (assoc-in [0 :pre] pre))
            item   (assoc (timed dur)
                          :pitches pitches
                          :marks (marks written)
                          :tie? tie?
                          :pre (if late? [] pre))]
        (when (< at pos) (warn! "notes that overlap in one voice are written one after another"))
        (recur more (+ (max pos at) dur) (conj out item)
               (when tie? pitches) (or m meter) (or k' ks) (or bpm tempo))))))

(defn- tuplet-groups
  "items as text, a run at one tuplet factor inside \\tuplet, closed when it
   fills a note value."
  [items]
  (loop [[i & more :as is] items, out []]
    (if (empty? is)
      out
      (if-let [k (:k i)]
        (let [[group others]
              (loop [group [] [x & xs :as left] is sum 0]
                (cond
                  (or (empty? left) (not= k (:k x))) [group left]
                  :else (let [sum (+ sum (:real x))
                              group (conj group x)]
                          (if (power-of-two? (if (ratio? sum) (denominator sum) 1))
                            [group xs]
                            (recur group xs sum)))))]
          (recur others
                 (conj out (str (str/join " " (mapcat :pre group))
                                (when (some (comp seq :pre) group) " ")
                                "\\tuplet " (denominator k) "/" (numerator k) " { "
                                (str/join " " (map item-text group))
                                " }"))))
        (recur more (conj out (str/join " " (concat (:pre i) [(item-text i)]))))))))

;; ============================================================
;; The score
;; ============================================================

(defn- mean-pitch [events]
  (let [ps (mapcat :pitches events)]
    (if (seq ps) (/ (reduce + ps) (count ps)) 0)))

(defn- clef [pitch]
  (cond (>= pitch 60) "treble" (>= pitch 53) "\"treble_8\"" :else "bass"))

(defn- instrument [events]
  (let [p (some :program events)
        p (if (vector? p) (first p) p)]
    ;; program 0, the piano, is what nothing set plays as: no name for it
    (when (and p (pos? p))
      (some-> (data/program->name p) name (str/replace "-" " ")))))

(defn- lines
  "words as lines of about 90 characters."
  [words]
  (reduce (fn [out w]
            (let [line (peek out)]
              (if (and line (< (+ (count line) (count w)) 90))
                (conj (pop out) (str line " " w))
                (conj (or out []) w))))
          nil words))

(defn- var-name
  "The LilyPond variable of the i-th voice: voiceA, voiceB … voiceZ, voiceAA …
   (a variable's name is letters only)."
  [i]
  (str "voice" (loop [i i out ()]
                 (let [out (cons (char (+ 65 (mod i 26))) out)]
                   (if (< i 26) (apply str out) (recur (dec (quot i 26)) out))))))

(defn- staff
  "[definition use] of one voice: its music is a variable of its own, set
   before the score, so that a reader finds each voice as a block of its own
   (mu loads a .ly file part by part when the parts are separate)."
  [var path events end holds tempo? warn!]
  [(str "% " (pr-str path) "\n"
        var " = {\n"
        "  \\clef " (clef (mean-pitch events)) "\n"
        (str/join (map #(str "  " % "\n")
                       (lines (tuplet-groups (voice-items events end holds tempo? warn!)))))
        "  \\bar \"|.\"\n"
        "}\n\n")
   (str "    \\new Staff"
        (some->> (instrument events) (format " \\with { instrumentName = \"%s\" }"))
        " \\" var "\n")])

(defn ->ly
  "{:text :warnings} for events read with :written? true: the LilyPond text of
   the score and what could not be written as it sounds."
  [events]
  (let [warnings (atom [])
        warn!    (fn [w] (swap! warnings (fn [ws] (if (some #{w} ws) ws (conj ws w)))))
        events   (vec events)
        _        (when (some #(= :drum (:kind %)) events) (warn! "drums are left out"))
        noted    (filter #(and (:written %) (#{:note :rest} (:kind %))) events)
        part?    #(or (and (:written %) (#{:note :rest} (:kind %)))
                      (and (= :voice (:kind %)) (= :end (:phase %))))
        voices   (->> (group-by :path (filter part? events))
                      (filter (fn [[_ es]] (some #(= :note (:kind %)) es)))
                      (sort-by (fn [[path es]] [(- (mean-pitch es)) path])))
        end      (reduce max 0 (map #(+ (:at %) (d/part-duration (:written %))) noted))]
    (when (empty? voices) (warn! "there is no note to write"))
    (let [staves (vec (map-indexed (fn [i [path es]] (staff (var-name i) path es end (holds noted) (zero? i) warn!)) voices))]
      {:text (str "\\version \"2.24.0\"\n\n"
                  (str/join (map first staves))
                  "\\score {\n  <<\n"
                  (str/join (map second staves))
                  "  >>\n"
                  ;; LilyPond splits a note over a bar line itself
                  "  \\layout {\n    \\context {\n      \\Voice\n"
                  "      \\remove Note_heads_engraver \\consists Completion_heads_engraver\n"
                  "      \\remove Rest_engraver \\consists Completion_rest_engraver\n"
                  "    }\n  }\n}\n")
       :warnings @warnings})))
