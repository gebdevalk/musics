;; music_data.clj
;; Clojure port of pymusics musics/common/data/ — consolidated reference data.
;;
;; Sections: Quantities, Pitches, Note Lengths, Dynamics, Articulations,
;;   Drums, MIDI, Time Signatures, Scales, Tempos, Keys.
;;
;; Requires nothing: every other musics/common/ ns and every algo builds on it.
;; QUANTITIES is the one source of truth for numeric ranges and defaults
;; -- musics.common.context-keys registers context keys from it, algo :algo
;; metadata refers to it (quantity), the GUI sliders read its :scale.
;;
;; Python source files: pitches.py, durations.py, dynamics.py,
;;   articulations.py, drums.py, midi.py, meters.py, scales.py,
;;   tempos.py, xkeys.py, context_keys.py

(ns musics.common.music-data
  (:require [clojure.string :as str]))

;; ============================================================
;; 0. QUANTITIES
;; ============================================================

(def quantities
  "Every numeric quantity: name -> {:type :min :max :default :scale :doc},
   the same spec shape an algo param has. :scale :log marks a quantity
   heard as ratios (tempo, note values, multipliers): a slider moves it
   in equal ratios, and its default sits at the log middle of its range,
   which is also the middle of what we perceive or use."
  {;; heard as ratios -- :log
   :tempo          {:type :int    :min 30   :max 300   :default 100 :scale :log :doc "beats per minute; 100 is the log middle and the preferred tapping rate"}
   :note-value     {:type :ratio  :min 1/64 :max 4     :default 1/4 :scale :log :doc "note length, a whole note = 1; 1/4 is the log middle"}
   :ratio          {:type :ratio  :min 1/16 :max 16    :default 1   :scale :log :doc "a multiplier; 1 = unchanged"}
   ;; linear
   :pitch          {:type :int    :min 24   :max 119   :default 60  :scale :linear :doc "MIDI pitch, the range musics text writes (octaves 1-8)"}
   :semitones      {:type :int    :min -36  :max 36    :default 0   :scale :linear :doc "transposition in semitones"}
   :volume         {:type :int :min 0  :max 100 :default 50 :scale :linear :doc "0-100 authoring scale"}
   :panning        {:type :double :min -1.0 :max 1.0   :default 0.0 :scale :linear :doc "left -1 .. right +1"}
   :delay          {:type :double :min 0.0  :max 2.0   :default 0.0 :scale :linear :doc "seconds"}
   :reverb         {:type :double :min 0.0  :max 1.0   :default (/ 40 127.0) :scale :linear :doc "reverb send, 0 dry to 1; the default is the synth's own, controller 91 at 40"}
   :chorus         {:type :double :min 0.0  :max 1.0   :default 0.0 :scale :linear :doc "chorus send, 0 none to 1; controller 93"}
   :vibrato        {:type :double :min 0.0  :max 1.0   :default 0.0 :scale :linear :doc "vibrato depth, 0 none to 1; the modulation wheel, controller 1"}
   :expression     {:type :double :min 0.0  :max 1.0   :default 1.0 :scale :linear :doc "loudness that can change while a note sounds, controller 11; 1 is full"}
   :pedal          {:type :double :min 0.0  :max 1.0   :default 0.0 :scale :linear :doc "sustain pedal, controller 64; down from 0.5"}
   :width          {:type :double :min 0.0  :max 1.0   :default 0.5 :scale :linear :doc "stereo width"}
   :articulation   {:type :double :min 0.2  :max 2.0   :default 0.9 :scale :linear :doc "sounding fraction of a note's duration"}
   :bend           {:type :double :min -2.0 :max 2.0   :default 0.0 :scale :linear :doc "pitch bend, semitones"}
   :conformity     {:type :double :min 0.0  :max 1.0   :default 0.0 :scale :linear :doc "rhythmic/algorithmic conformity"}
   :density        {:type :int    :min 1    :max 16    :default 1   :scale :linear :doc "subdivisions per beat"}
   :humanization   {:type :double :min 0.0  :max 1.0   :default 0.0 :scale :linear :doc "random spread of onset and velocity; :spread is how far, either way, at 1.0"
                    :spread {:secs 0.03 :velocity 16}}
   :instrument     {:type :int    :min 0    :max 127   :default 0   :scale :linear :doc "MIDI program"}
   :kit            {:type :int    :min 0    :max 127   :default 0   :scale :linear :doc "drum kit: the drum channel's program"}
   :micro          {:type :double :min -0.5 :max 0.5   :default 0.0 :scale :linear :doc "onset offset, seconds"}
   :octave         {:type :int    :min -3   :max 3     :default 0   :scale :linear :doc "octave shift"}
   :quant-strength {:type :double :min 0.0  :max 1.0   :default 1.0 :scale :linear :doc "quantization strength"}
   :swing          {:type :double :min 0.5  :max 0.75  :default 0.5 :scale :linear :doc "the long note's share of a swung pair: 0.5 straight, 0.6 jazz swing, 2/3 a triplet shuffle, 0.75 dotted"}
   :accent-depth   {:type :double :min 0.0  :max 1.0   :default 0.5 :scale :linear :doc "how much !accent: weighs: the weakest note loses, the strongest gains, up to a quarter of its velocity at 1.0"}
   :groove         {:type :double :min -1.0 :max 1.0   :default 0.0 :scale :linear :doc "laid back (+) or pushed (-): the weaker a note's place in the bar, the further it moves, up to a 32nd"}
   :swing-unit     {:type :ratio  :min 1/64 :max 1     :default 1/8 :scale :log    :doc "the note value swung, in pairs: 1/8 eighths, 1/16 sixteenths"}
   :window         {:type :int    :min 0    :max 64    :default 0   :scale :linear :doc "algorithmic window size"}})

(defn quantity
  "A quantity's spec, with `overrides` merged in:
     (quantity :pitch)
     (quantity :pitch {:default 72 :doc \"highest value\"})"
  ([q] (quantity q {}))
  ([q overrides]
   (merge (or (get quantities q)
              (throw (ex-info (str "No quantity " q " in musics.common.music-data/quantities") {:quantity q})))
          overrides)))

;; ============================================================
;; 1. PITCHES
;; ============================================================

(def note-names-sharp ["c" "c#" "d" "d#" "e" "f" "f#" "g" "g#" "a" "a#" "b"])
(def note-names-flat  ["c" "db" "d" "eb" "e" "f" "gb" "g" "ab" "a" "bb" "b"])

(def note-name->pitch-class
  {"c" 0, "d" 2, "e" 4, "f" 5, "g" 7, "a" 9, "b" 11})

(def pitch-class-sharp ["C" "C#" "D" "D#" "E" "F" "F#" "G" "G#" "A" "A#" "B"])
(def pitch-class-flat  ["C" "Db" "D" "Eb" "E" "F" "Gb" "G" "Ab" "A" "Bb" "B"])

(def tunings
  {:a4 440.0, :baroque-a4 415.0, :classical-a4 430.0,
   :devine-nine 432.0, :modern-a4 442.0})

(def just-intervals
  {:unison [1 0.0], :minor-second [16/15 111.731],
   :major-second [9/8 203.910], :minor-third [6/5 315.641],
   :major-third [5/4 386.314], :perfect-fourth [4/3 498.045],
   :augmented-fourth [45/32 590.224], :perfect-fifth [3/2 701.955],
   :minor-sixth [8/5 813.686], :major-sixth [5/3 884.359],
   :minor-seventh [9/5 1017.596], :major-seventh [15/8 1088.269],
   :octave [2 1200.0]})


;; LilyPond pitch-name languages: {language {suffix semitones}}, for
;; reading real LilyPond source (musics.input.lilypond-import detects the
;; file's \language). musics text itself only has the symbols # ## & && n
;; (musics.ebnf), which musics.input.reader.leaf-parser/accidental-semitones
;; handles before ever consulting this table. Another letter-based
;; language (deutsch, svenska, ...) is one more entry here.
(def accidental-tables
  {:nederlands {"is" 1, "isis" 2, "es" -1, "eses" -2, "s" -1, "ses" -2}
   :english    {"s" 1, "ss" 2, "x" 2, "f" -1, "ff" -2}})

;; ============================================================
;; 2. NOTE LENGTHS
;; ============================================================

(def note-lengths
  {:whole            {:length 1    :display "whole"           :dotted? false :triplet? false}
   :half             {:length 1/2  :display "half"            :dotted? false :triplet? false}
   :quarter          {:length 1/4  :display "quarter"         :dotted? false :triplet? false}
   :eighth           {:length 1/8  :display "eighth"          :dotted? false :triplet? false}
   :sixteenth        {:length 1/16 :display "sixteenth"       :dotted? false :triplet? false}
   :thirtysecond     {:length 1/32 :display "thirtysecond"    :dotted? false :triplet? false}
   :dotted-whole     {:length 3/2  :display "dotted whole"    :dotted? true  :triplet? false}
   :dotted-half      {:length 3/4  :display "dotted half"     :dotted? true  :triplet? false}
   :dotted-quarter   {:length 3/8  :display "dotted quarter"  :dotted? true  :triplet? false}
   :dotted-eighth    {:length 3/16 :display "dotted eighth"   :dotted? true  :triplet? false}
   :half-triplet     {:length 1/3  :display "half triplet"    :dotted? false :triplet? true}
   :quarter-triplet  {:length 1/6  :display "quarter triplet" :dotted? false :triplet? true}
   :eighth-triplet   {:length 1/12 :display "eighth triplet"  :dotted? false :triplet? true}})

(def dotted-map {:whole :dotted-whole, :half :dotted-half,
                 :quarter :dotted-quarter, :eighth :dotted-eighth})
(def triplet-map {:half :half-triplet, :quarter :quarter-triplet, :eighth :eighth-triplet})

;; ============================================================
;; 3. DYNAMICS
;; ============================================================

(def dynamics
  {:silence 0, :pppp 10, :ppp 20, :pp 30, :p 40,
   :mp 50, :mf 60, :f 70, :ff 80, :fff 90, :ffff 100})


;; ============================================================
;; 4. ARTICULATIONS
;; ============================================================

(def articulations
  {:staccatissimo {:duration 0.25 :dynamic 0}, :stopped {:duration 0.30 :dynamic 0},
   :staccato {:duration 0.40 :dynamic 0}, :marcato {:duration 0.55 :dynamic 10},
   :portato {:duration 0.80 :dynamic 0}, :accent {:duration 0.90 :dynamic 5},
   :legato {:duration 1.00 :dynamic 0}, :tenuto {:duration 1.00 :dynamic 0},
   :sfz {:duration nil :dynamic 10}, :fermata {:duration nil :dynamic 0},
   :ghost {:duration nil :dynamic -20}})

(def articulation-shorthand
  {"-!" :staccatissimo, "-." :staccato, "-+" :stopped,
   "-^" :marcato, "-_" :portato, "->" :accent, "--" :tenuto})

;; ============================================================
;; 5. DRUMS
;; ============================================================

(def drums
  {35 {:name "Acoustic Bass Drum" :abbr "dba"  :group "Kicks"}
   36 {:name "Bass Drum 1"        :abbr "db1"  :group "Kicks"}
   37 {:name "Side Stick"         :abbr "sts"   :group "Snares"}
   38 {:name "Acoustic Snare"     :abbr "sna"  :group "Snares"}
   39 {:name "Hand Clap"          :abbr "clh"  :group "Snares"}
   40 {:name "Electric Snare"     :abbr "sne"  :group "Snares"}
   41 {:name "Low Floor Tom"      :abbr "tfl" :group "Toms"}
   42 {:name "Closed Hi-Hat"      :abbr "hhc"  :group "Hi-Hats"}
   43 {:name "High Floor Tom"     :abbr "tfh" :group "Toms"}
   44 {:name "Pedal Hi-Hat"       :abbr "hhp"  :group "Hi-Hats"}
   45 {:name "Low Tom"            :abbr "tl"  :group "Toms"}
   46 {:name "Open Hi-Hat"        :abbr "hho"  :group "Hi-Hats"}
   47 {:name "Low-Mid Tom"        :abbr "tml" :group "Toms"}
   48 {:name "Hi-Mid Tom"         :abbr "tmh" :group "Toms"}
   49 {:name "Crash Cymbal 1"     :abbr "cyc1"  :group "Cymbals"}
   50 {:name "High Tom"           :abbr "th"  :group "Toms"}
   51 {:name "Ride Cymbal 1"      :abbr "cyr1"  :group "Cymbals"}
   52 {:name "Chinese Cymbal"     :abbr "cych"  :group "Cymbals"}
   53 {:name "Ride Bell"          :abbr "blr"  :group "Cymbals"}
   54 {:name "Tambourine"         :abbr "tam"  :group "Percussion"}
   55 {:name "Splash Cymbal"      :abbr "cys"  :group "Cymbals"}
   56 {:name "Cowbell"            :abbr "cow"  :group "Percussion"}
   57 {:name "Crash Cymbal 2"     :abbr "cyc2"  :group "Cymbals"}
   58 {:name "Vibraslap"          :abbr "vib"  :group "Percussion"}
   59 {:name "Ride Cymbal 2"      :abbr "cyr2"  :group "Cymbals"}
   60 {:name "Hi Bongo"           :abbr "boh"  :group "Percussion"}
   61 {:name "Low Bongo"          :abbr "bol"  :group "Percussion"}
   62 {:name "Mute Hi Conga"      :abbr "cghm" :group "Percussion"}
   63 {:name "Open Hi Conga"      :abbr "cgho" :group "Percussion"}
   64 {:name "Low Conga"          :abbr "cgl"  :group "Percussion"}
   65 {:name "High Timbale"       :abbr "tih"  :group "Percussion"}
   66 {:name "Low Timbale"        :abbr "til"  :group "Percussion"}
   67 {:name "High Agogo"         :abbr "agh"  :group "Percussion"}
   68 {:name "Low Agogo"          :abbr "agl"  :group "Percussion"}
   69 {:name "Cabasa"             :abbr "cab"  :group "Percussion"}
   70 {:name "Maracas"            :abbr "mar"  :group "Percussion"}
   71 {:name "Short Whistle"      :abbr "whs"  :group "Percussion"}
   72 {:name "Long Whistle"       :abbr "whl"  :group "Percussion"}
   73 {:name "Short Guiro"        :abbr "gus"  :group "Percussion"}
   74 {:name "Long Guiro"         :abbr "gul"  :group "Percussion"}
   75 {:name "Claves"             :abbr "clv"  :group "Percussion"}
   76 {:name "Hi Wood Block"      :abbr "bwh"  :group "Percussion"}
   77 {:name "Low Wood Block"     :abbr "bwl"  :group "Percussion"}
   78 {:name "Mute Cuica"         :abbr "cum"  :group "Percussion"}
   79 {:name "Open Cuica"         :abbr "cuo"  :group "Percussion"}
   80 {:name "Mute Triangle"      :abbr "trm" :group "Percussion"}
   81 {:name "Open Triangle"      :abbr "tro" :group "Percussion"}})
(defn- or-list
  "\"a\", \"a or b\", \"a, b or c\"."
  [xs]
  (if (next xs) (str (str/join ", " (butlast xs)) " or " (last xs)) (str (first xs))))

(defn matches
  "The entries of m k names, compared through norm: the one whose key is
   k, else every one whose key begins with it."
  [m k norm]
  (let [s     (norm k)
        exact (filter #(= s (norm (key %))) m)]
    (if (seq exact) exact (filter #(str/starts-with? (norm (key %)) s) m))))

(defn smart-get
  "The value m holds under k, or else under the keys k begins: a prefix
   finds what it can only mean (:te finds :tempo's value, pizz the
   pizzicato strings). Keys and k are compared through norm (name by
   default: (smart-get m k #(str/lower-case (name %))) ignores case).
   No match is nil; a prefix of keys holding different values throws,
   naming one key for each: 'viol' could be viola or violin."
  ([m k] (smart-get m k name))
  ([m k norm]
   (let [hits (matches m k norm)
         by-v (group-by val hits)]
     (case (count by-v)
       0 nil
       1 (val (first hits))
       (let [names (sort (for [[_ es] by-v] (name (key (apply max-key (comp count name key) es)))))]
         (throw (ex-info (str "'" (name k) "' could be " (or-list names))
                         {:prefix (name k) :matches (vec names)})))))))

(defn- loose
  "A name as names are compared: any case, no - _ or space (birdTweet,
   bird-tweet and Bird Tweet are one)."
  [x]
  (str/replace (str/lower-case (name x)) #"[-_ ]" ""))

;; Drum name -> MIDI note lookup (user-facing names)
(def drum-name->midi
  (merge
   ;; Build from :abbr fields
   (into {} (for [[midi {:keys [abbr]}] drums] [abbr midi]))
   ;; Common aliases
   {"kick"   36, "bd"     36,
    "snare"  38, "sd"     38,
    "clap"   39,
    "hihat"  42, "hh"     42, "hat" 42,
    "tom"    45, "tom-lo" 45,
    "tom-hi" 50, "tom-mid" 47,
    "crash"  49,
    "ride"   51,
    "cowbell" 56, "cow"   56,
    "tamb"   54, "tambourine" 54,
    "bongo"  60, "bongo-hi" 60, "bongo-lo" 61,
    "conga"  63, "conga-hi" 63, "conga-lo" 64,
    "maracas" 70,
    "claves"  75,
    "whistle" 71}))

(def ^:private drum-names
  "Every name a drum goes by: short (bd1), alias (kick) and General MIDI
   name (Acoustic Bass Drum)."
  (merge drum-name->midi (into {} (for [[k {:keys [name]}] drums] [name k]))))

(defn drum-matches
  "Every drum name (a drum's start of a name, its key as digits) could
   mean, by key: {:key :name :short :also}, :also its other names."
  [name]
  (let [also (group-by val (apply dissoc drum-name->midi (map :abbr (vals drums))))
        ks   (if (re-matches #"\d+" name) [(Integer/parseInt name)] (sort (distinct (map val (matches drum-names name loose)))))]
    (for [k ks :let [{n :name a :abbr} (drums k)] :when n]
      {:key k :name n :short a :also (sort (map key (also k)))})))

(defn resolve-drum
  "Resolve a drum name or integer string to a MIDI note number: a name
   in any case, or the start of one that can only mean one drum (cow,
   closed, splash); nil if unknown, an error naming the drums an
   ambiguous start could be (cyc: Crash Cymbal 1, Crash Cymbal 2 or Chinese Cymbal)."
  [name]
  (if (re-matches #"\d+" name)
    (Integer/parseInt name)
    (smart-get drum-names name loose)))


;; ============================================================
;; 6. MIDI
;; ============================================================


(def midi-cc
  {:modulation 1, :breath 2, :foot 4, :volume 7, :balance 8,
   :pan 10, :expression 11, :sustain 64, :portamento 65, :sostenuto 66,
   :soft-pedal 67, :legato 68, :hold-2 69, :sound-variation 70, :timbre 71,
   :brightness 74, :effects-depth 91, :reverb 91, :tremolo 92, :chorus 93,
   :detune 94, :phaser 95, :data-increment 96, :data-decrement 97,
   :all-sound-off 120, :all-controllers-off 121, :local-control 122, :all-notes-off 123})

(def gm-sound-set
  "General MIDI programs by name; :prog is the MIDI program number
   (0-127, one below the 1-128 printed in GM tables), what !instrument:
   and a program change take."
  {:acoustic-grand {:prog 0 :abbr "AcGd"}, :bright-acoustic {:prog 1 :abbr "BrAc"},
   :electric-grand {:prog 2 :abbr "ElGr"}, :honky-tonk {:prog 3 :abbr "Hnky"},
   :electric-piano-1 {:prog 4 :abbr "EP1"}, :electric-piano-2 {:prog 5 :abbr "EP2"},
   :harpsichord {:prog 6 :abbr "Hpsd"}, :clavinet {:prog 7 :abbr "Clav"},
   :celesta {:prog 8 :abbr "Cel"}, :glockenspiel {:prog 9 :abbr "Glck"},
   :music-box {:prog 10 :abbr "MBox"}, :vibraphone {:prog 11 :abbr "Vib"},
   :marimba {:prog 12 :abbr "Mar"}, :xylophone {:prog 13 :abbr "Xyl"},
   :tubular-bells {:prog 14 :abbr "TbB"}, :dulcimer {:prog 15 :abbr "Dul"},
   :drawbar-organ {:prog 16 :abbr "DrOr"}, :percussive-organ {:prog 17 :abbr "PcOr"},
   :rock-organ {:prog 18 :abbr "RkOr"}, :church-organ {:prog 19 :abbr "ChOr"},
   :reed-organ {:prog 20 :abbr "RdOr"}, :accordion {:prog 21 :abbr "Acc"},
   :harmonica {:prog 22 :abbr "Harm"}, :tango-accordion {:prog 23 :abbr "TngAc"},
   :acoustic-guitar-nylon {:prog 24 :abbr "AcGtN"}, :acoustic-guitar-steel {:prog 25 :abbr "AcGtS"},
   :electric-guitar-jazz {:prog 26 :abbr "ElGtJ"}, :electric-guitar-clean {:prog 27 :abbr "ElGtC"},
   :electric-guitar-muted {:prog 28 :abbr "ElGtM"}, :overdriven-guitar {:prog 29 :abbr "OvGt"},
   :distortion-guitar {:prog 30 :abbr "DsGt"}, :guitar-harmonics {:prog 31 :abbr "GtHr"},
   :acoustic-bass {:prog 32 :abbr "AcBs"}, :electric-bass-finger {:prog 33 :abbr "ElBsF"},
   :electric-bass-pick {:prog 34 :abbr "ElBsP"}, :fretless-bass {:prog 35 :abbr "FrBs"},
   :slap-bass-1 {:prog 36 :abbr "SlB1"}, :slap-bass-2 {:prog 37 :abbr "SlB2"},
   :synth-bass-1 {:prog 38 :abbr "SyB1"}, :synth-bass-2 {:prog 39 :abbr "SyB2"},
   :violin {:prog 40 :abbr "Vln"}, :viola {:prog 41 :abbr "Vla"},
   :cello {:prog 42 :abbr "Clo"}, :contrabass {:prog 43 :abbr "CBs"},
   :tremolo-strings {:prog 44 :abbr "TrSt"}, :pizzicato-strings {:prog 45 :abbr "PzSt"},
   :orchestral-harp {:prog 46 :abbr "OHp"}, :timpani {:prog 47 :abbr "Tmp"},
   :string-ensemble-1 {:prog 48 :abbr "StE1"}, :string-ensemble-2 {:prog 49 :abbr "StE2"},
   :synth-strings-1 {:prog 50 :abbr "SyS1"}, :synth-strings-2 {:prog 51 :abbr "SyS2"},
   :choir-aahs {:prog 52 :abbr "ChAh"}, :voice-oohs {:prog 53 :abbr "VoOh"},
   :synth-voice {:prog 54 :abbr "SyVo"}, :orchestra-hit {:prog 55 :abbr "OrHt"},
   :trumpet {:prog 56 :abbr "Tpt"}, :trombone {:prog 57 :abbr "Tbn"},
   :tuba {:prog 58 :abbr "Tba"}, :muted-trumpet {:prog 59 :abbr "MTpt"},
   :french-horn {:prog 60 :abbr "FHn"}, :brass-section {:prog 61 :abbr "BrSc"},
   :synth-brass-1 {:prog 62 :abbr "SyBr1"}, :synth-brass-2 {:prog 63 :abbr "SyBr2"},
   :soprano-sax {:prog 64 :abbr "SpSx"}, :alto-sax {:prog 65 :abbr "AlSx"},
   :tenor-sax {:prog 66 :abbr "TnSx"}, :baritone-sax {:prog 67 :abbr "BrSx"},
   :oboe {:prog 68 :abbr "Ob"}, :english-horn {:prog 69 :abbr "EnHn"},
   :bassoon {:prog 70 :abbr "Bsn"}, :clarinet {:prog 71 :abbr "Cl"},
   :piccolo {:prog 72 :abbr "Pic"}, :flute {:prog 73 :abbr "Fl"},
   :recorder {:prog 74 :abbr "Rec"}, :pan-flute {:prog 75 :abbr "PnFl"},
   :blown-bottle {:prog 76 :abbr "BnBt"}, :shakuhachi {:prog 77 :abbr "Skh"},
   :whistle {:prog 78 :abbr "Whs"}, :ocarina {:prog 79 :abbr "Oca"},
   :lead-1 {:prog 80 :abbr "Ld1"}, :lead-2 {:prog 81 :abbr "Ld2"},
   :lead-3 {:prog 82 :abbr "Ld3"}, :lead-4 {:prog 83 :abbr "Ld4"},
   :lead-5 {:prog 84 :abbr "Ld5"}, :lead-6 {:prog 85 :abbr "Ld6"},
   :lead-7 {:prog 86 :abbr "Ld7"}, :lead-8 {:prog 87 :abbr "Ld8"},
   :pad-1 {:prog 88 :abbr "Pd1"}, :pad-2 {:prog 89 :abbr "Pd2"},
   :pad-3 {:prog 90 :abbr "Pd3"}, :pad-4 {:prog 91 :abbr "Pd4"},
   :pad-5 {:prog 92 :abbr "Pd5"}, :pad-6 {:prog 93 :abbr "Pd6"},
   :pad-7 {:prog 94 :abbr "Pd7"}, :pad-8 {:prog 95 :abbr "Pd8"},
   :fx-1 {:prog 96 :abbr "FX1"}, :fx-2 {:prog 97 :abbr "FX2"},
   :fx-3 {:prog 98 :abbr "FX3"}, :fx-4 {:prog 99 :abbr "FX4"},
   :fx-5 {:prog 100 :abbr "FX5"}, :fx-6 {:prog 101 :abbr "FX6"},
   :fx-7 {:prog 102 :abbr "FX7"}, :fx-8 {:prog 103 :abbr "FX8"},
   :sitar {:prog 104 :abbr "Sit"}, :banjo {:prog 105 :abbr "Bnj"},
   :shamisen {:prog 106 :abbr "Smi"}, :koto {:prog 107 :abbr "Kot"},
   :kalimba {:prog 108 :abbr "Kmb"}, :bagpipe {:prog 109 :abbr "Bgp"},
   :fiddle {:prog 110 :abbr "Fdl"}, :shanai {:prog 111 :abbr "Shn"},
   :tinkle-bell {:prog 112 :abbr "TnBl"}, :agogo {:prog 113 :abbr "Ago"},
   :steel-drums {:prog 114 :abbr "StDm"}, :woodblock {:prog 115 :abbr "WBlk"},
   :taiko-drum {:prog 116 :abbr "TkDm"}, :melodic-tom {:prog 117 :abbr "MlTm"},
   :synth-drum {:prog 118 :abbr "SyDm"}, :reverse-cymbal {:prog 119 :abbr "RvCy"},
   :guitar-fret-noise {:prog 120 :abbr "GtFr"}, :breath-noise {:prog 121 :abbr "BrNs"},
   :seashore {:prog 122 :abbr "Sea"}, :bird-tweet {:prog 123 :abbr "Brd"},
   :telephone-ring {:prog 124 :abbr "Tel"}, :helicopter {:prog 125 :abbr "Hel"},
   :applause {:prog 126 :abbr "Apl"}, :gunshot {:prog 127 :abbr "Gun"}})

(def program->name (into {} (map (fn [[k v]] [(:prog v) k]) gm-sound-set)))

(def gm-groups
  "General MIDI's groups of eight programs, in order: group i holds
   programs 8i to 8i+7."
  ["piano" "chromatic-percussion" "organ" "guitar" "bass" "strings" "ensemble" "brass"
   "reed" "pipe" "synth-lead" "synth-pad" "synth-effects" "ethnic" "percussive" "sound-effects"])

(defn- camel [k] (let [[a & r] (str/split (name k) #"-")] (apply str a (map str/capitalize r))))

(def ^:private instrument-names
  "Every name an instrument goes by: its General MIDI name, camelCase as
   musics text writes it (birdTweet), and its short name (brd)."
  (into {} (concat (for [[k v] gm-sound-set] [(camel k) (:prog v)])
                   (for [[_ v] gm-sound-set] [(str/lower-case (:abbr v)) (:prog v)]))))

(defn instrument-matches
  "Every instrument x (a name, a short name or the start of one) could
   mean, by program: {:program :name :short}, the name camelCase."
  [x]
  (for [p (sort (distinct (map val (matches instrument-names x loose))))
        :let [k (program->name p)]]
    {:program p :name (camel k) :short (str/lower-case (:abbr (gm-sound-set k)))}))

(defn program-of
  "The MIDI program a General MIDI name gives (seashore, :bird-tweet, or
   camelCase as musics text writes it, birdTweet, electricPiano1), or its
   short name (sea, acgd, ep1), in any case -- or the start of a name
   that can only mean one instrument (trump, pizz, glock); else nil. A
   start that could be several throws, naming them (viol: viola or
   violin). Only instruments: a drum's names are drums' (resolve-drum),
   never these -- vib here is the vibraphone, as a drum the vibraslap."
  [x]
  (when (or (keyword? x) (string? x))
    (smart-get instrument-names x loose)))

;; ---- instruments that blend ------------------------------------------------
;; Orchestration practice, as a rule of thumb (two unsourced summaries): sounds
;; fuse when their spectra, registers, attacks and dynamics are alike. A blend is
;; graded :harmonious (fuses), :possible (works with care: register, balance,
;; articulation, a role as contrast) or :harsh (prone to clash; composers use it
;; on purpose for tension). A grade belongs to how, where and how loudly a pair is
;; played, not to the pair for ever. Instruments are General MIDI names
;; (gm-sound-set); a side may also be a family.

(def orchestral-families
  "Family -> its instruments. Within a family the blend is the most natural."
  {:strings   [:violin :viola :cello :contrabass]
   :woodwinds [:piccolo :flute :oboe :clarinet :bassoon]
   :brass     [:french-horn :trumpet :muted-trumpet :trombone :tuba]})

(defn- pair
  "A blend: grade, the two sides (each a vector of instruments or families that
   serve), why, and what else is known (:how :unison/:octave, :note, :contexts)."
  [grade a b why & {:as more}]
  (merge {:grade grade :between [a b] :why why} more))

(def blend-pairs
  "The blends the practice names, across families and between instruments of
   one. :between holds two sides; any of one side with any of the other."
  [(pair :harmonious [:strings] [:woodwinds] "among the most forgiving: the woodwinds soften the strings' bite and the composite is rounder and warmer" :note "the woodwinds are heard best placed higher or louder than the strings")
   (pair :harmonious [:flute] [:oboe] "the flute smooths the oboe's nasal quality: a fuller, rounder sound" :how :unison)
   (pair :harmonious [:oboe] [:clarinet] "a mysterious composite colour neither makes alone" :how :unison)
   (pair :harmonious [:violin] [:trumpet] "a string-brass unison Rimsky-Korsakov recommended" :how :unison)
   (pair :harmonious [:viola] [:french-horn] "a string-brass unison Rimsky-Korsakov recommended" :how :unison)
   (pair :harmonious [:cello] [:french-horn] "shared mid-low pitches: a beautifully blended, soft, creamy unison" :how :unison :contexts [:orchestral :melody :film])
   (pair :harmonious [:flute] [:violin] "similar lightness; the flute adds sheen or a floating quality" :how :unison :contexts [:doubling])
   (pair :harmonious [:flute] [:orchestral-harp] "airy, delicate, dreamlike" :contexts [:orchestral :impressionist])
   (pair :harmonious [:oboe] [:muted-trumpet] "a softened metallic edge with reedy colour" :note "stands for the muted trombone; General MIDI has no muted trombone" :substitute :trombone :contexts [:colour])
   (pair :harmonious [:acoustic-guitar-nylon :acoustic-guitar-steel] [:acoustic-grand :violin :cello] "harmonic and melodic interplay, versatile across genres" :contexts [:popular :folk :chamber])
   (pair :harmonious [:clarinet] [:brass] "the (bass) clarinet's dark, unassuming quality softens the edge of a full brass section" :note "the bass clarinet" :substitute :clarinet)
   (pair :possible [:strings] [:brass] "never as perfect a blend as strings and woodwinds, unless horns join the violins" :how :unison :note "a horn on a violin line in the right register can be excellent")
   (pair :possible [:flute] [:clarinet] "removes the oboe's bite, but the clarinet dominates and the flute mostly thickens the tone" :how :unison :note "the flute in a non-brilliant register")
   (pair :possible [:oboe] [:bassoon] "the bassoon can't play the oboe's range, so the octave is sonorous and full" :how :octave)
   (pair :possible [:acoustic-grand] [:strings :woodwinds] "the piano refuses to blend; it works as textural contrast, in chamber music with flute, clarinet or violins" :contexts [:chamber :sonata])
   (pair :possible [:harpsichord] [:strings] "sharp attack and quick decay against sustained strings: give the harpsichord a role as rhythmic punctuation" :note "a rhythmic role, not sustained harmony")
   (pair :possible [:clarinet] [:viola] "their tessituras overlap: close parallel motion in the shared middle register is muddy" :note "clarinet in the clarion register, viola on its lower strings" :contexts [:chamber :film])
   (pair :possible [:woodwinds] [:french-horn] "doubling in unison can harm the melodic clarity; use with caution" :how :unison :note "soft brass with woodwind warmth; the bassoon often takes the bass")
   (pair :possible [:acoustic-grand] [:clarinet] "a rich dialogue of melody and harmony, as contrast more than fusion" :contexts [:classical :jazz :contemporary])
   (pair :harsh [:piccolo] [:clarinet] "a classic spectral clash: a bright piccolo with a dark bass clarinet gives a hybrid with two spectral peaks" :how :unison :note "the bass clarinet" :substitute :clarinet)
   (pair :harsh [:flute] [:trumpet :trombone :tuba :french-horn] "a soft soloist against loud brass is inaudible: masked, not blended" :note :dynamics)])

(def blends-not-in-general-midi
  "Clashes the practice names that General MIDI can't sound and has nothing to
   stand for, kept apart from blend-pairs: the instruments exist, the effect
   does not."
  [(pair :harsh [:bagpipe] [:acoustic-grand :church-organ :drawbar-organ :percussive-organ :rock-organ :reed-organ]
         "the bagpipe is tuned in just intonation, the piano and organ in equal temperament; the chanter drowns the piano"
         :missing :just-intonation :note "every General MIDI sound is in equal temperament")
   (pair :harsh [:oboe] [:violin :viola :cello :contrabass]
         "a smooth legato line over col legno strings: a dry, percussive underlay"
         :missing :col-legno :note "General MIDI has tremolo and pizzicato strings, no col legno")])

(def blend-factors
  "What makes sounds blend, what makes them clash, the intervals a doubling uses."
  {:factors [:similar-timbre :dark-spectrum :clean-attack :parallel-motion :onset-synchrony
             :consonant-intervals :matching-attack-and-decay :matching-dynamics
             :register-overlap :avoid-extreme-contrast]
   :clash-causes [:spectral-opposition :tuning-system :envelope-conflict :frequency-masking
                  :bright-or-noisy-attacks :dynamic-mismatch :articulation-conflict
                  :high-register-brass-partials]
   :doubling [:unison :octave :fifth]
   :blend-least ["percussion" "plucked strings" "with sustained tones"]
   :bridge [:french-horn]
   :notes {:french-horn "blends best with other brass when softer than the trumpet and trombone; a bridge between brass, strings and woodwinds"
           :muted-brass "softens the edges for a tighter fusion"
           :octave-doubling "a high-timbre instrument with a medium or low one at the octave adds volume and projection without a spectral fight"
           :same-family "two of a kind lose nothing of their quality and gain power; the blend is stable, the variety a little less"
           :brass-partials "the upper partials of trumpet and trombone lie close and beat: the brass edge, abrasive when massed and loud"}})

(defn- family-of [k] (some (fn [[f members]] (when (some #{k} members) f)) orchestral-families))

(defn- side-has? [side k fam] (boolean (some #(or (= % k) (and fam (= % fam))) side)))

(defn blend-partners
  "What blends with an instrument (a General MIDI name, camelCase or short
   name): {:instrument k :family f :same-family [...] :pairs [...]}, each pair
   as in blend-pairs plus :partners, the other side."
  [instrument]
  (let [k   (program->name (program-of instrument))
        fam (family-of k)]
    {:instrument  k
     :family      fam
     :same-family (vec (remove #{k} (orchestral-families fam)))
     :pairs       (vec (for [{[a b] :between :as pr} blend-pairs
                             :when (or (side-has? a k fam) (side-has? b k fam))]
                         (assoc pr :partners (vec (if (side-has? a k fam) b a)))))}))

(defn blend-grade
  "How two instruments blend: :harmonious, :possible or :harsh, from the pair
   that names them (an instrument before a family); two of one family are
   :harmonious; nil where the practice says nothing."
  [x y]
  (let [kx (program->name (program-of x)) ky (program->name (program-of y))
        fx (family-of kx) fy (family-of ky)
        hit (fn [specific?]
              (first (for [{[a b] :between :as pr} blend-pairs
                           :when (or (and (side-has? a kx (when-not specific? fx)) (side-has? b ky (when-not specific? fy)))
                                     (and (side-has? b kx (when-not specific? fx)) (side-has? a ky (when-not specific? fy))))]
                       (:grade pr))))]
    (or (hit true)
        (when (and fx (= fx fy)) :harmonious)
        (hit false))))

(def drum-kits
  "Drum kits by name: the program a program change on the drum channel
   selects (the GS/GM2 numbering most soundfonts follow; General MIDI 1
   has the standard kit only)."
  {"standard" 0 "room" 8 "power" 16 "electronic" 24 "tr808" 25
   "jazz" 32 "brush" 40 "orchestra" 48 "sfx" 56})

(defn kit-matches
  "Every drum kit x (a name or the start of one) could mean:
   {:name :program}."
  [x]
  (for [[n p] (sort-by val (matches drum-kits x loose))] {:name n :program p}))

(defn kit-of
  "The program a drum kit's name gives (brush, tr808; any case), or the
   start of one that can only mean one kit (elec, orch), else nil."
  [x]
  (when (or (keyword? x) (string? x)) (smart-get drum-kits x loose)))

;; ============================================================
;; 7. TIME SIGNATURES
;; ============================================================

(def time-signatures
  {"2/2" {:num 2 :den 2}, "2/4" {:num 2 :den 4}, "2/8" {:num 2 :den 8},
   "3/2" {:num 3 :den 2}, "3/4" {:num 3 :den 4}, "3/8" {:num 3 :den 8},
   "4/2" {:num 4 :den 2}, "4/4" {:num 4 :den 4}, "4/8" {:num 4 :den 8},
   "6/8" {:num 6 :den 8}, "6/4" {:num 6 :den 4}, "9/8" {:num 9 :den 8},
   "9/4" {:num 9 :den 4}, "12/8" {:num 12 :den 8}, "12/4" {:num 12 :den 4},
   "5/8-23" {:num 5 :den 8 :subdivisions [2 3]}, "5/8-32" {:num 5 :den 8 :subdivisions [3 2]},
   "5/4-23" {:num 5 :den 4 :subdivisions [2 3]}, "5/4-32" {:num 5 :den 4 :subdivisions [3 2]},
   "7/8-223" {:num 7 :den 8 :subdivisions [2 2 3]}, "7/8-232" {:num 7 :den 8 :subdivisions [2 3 2]},
   "7/8-322" {:num 7 :den 8 :subdivisions [3 2 2]}, "7/4-223" {:num 7 :den 4 :subdivisions [2 2 3]},
   "7/4-232" {:num 7 :den 4 :subdivisions [2 3 2]}, "7/4-322" {:num 7 :den 4 :subdivisions [3 2 2]},
   "8/8-332" {:num 8 :den 8 :subdivisions [3 3 2]}, "8/8-323" {:num 8 :den 8 :subdivisions [3 2 3]},
   "8/8-233" {:num 8 :den 8 :subdivisions [2 3 3]},
   "10/8-2233" {:num 10 :den 8 :subdivisions [2 2 3 3]},
   "10/8-3322" {:num 10 :den 8 :subdivisions [3 3 2 2]},
   "10/8-2323" {:num 10 :den 8 :subdivisions [2 3 2 3]}})

;; ============================================================
;; 8. SCALES
;; ============================================================

(def scales
  {:major {:intervals [0 2 4 5 7 9 11] :display "Major" :offset 0 :alternatives [:ionian]}
   :minor {:intervals [0 2 3 5 7 9 10] :display "Natural Minor" :offset -3
           :alternatives [:natural-minor :aeolian]}
   :harmonic-minor {:intervals [0 2 3 5 7 8 11] :display "Harmonic Minor" :offset -3}
   :melodic-minor {:intervals [0 2 3 5 7 9 11] :display "Melodic Minor" :offset -3}
   :ionian {:intervals [0 2 4 5 7 9 11] :display "Ionian" :offset 0 :alternatives [:major]}
   :aeolian {:intervals [0 2 3 5 7 9 10] :display "Aeolian" :offset -3
             :alternatives [:minor :natural-minor]}
   :dorian {:intervals [0 2 3 5 7 9 10] :display "Dorian" :offset 2}
   :mixolydian {:intervals [0 2 4 5 7 9 10] :display "Mixolydian" :offset 7}
   :phrygian {:intervals [0 1 3 5 7 8 10] :display "Phrygian" :offset 4}
   :lydian {:intervals [0 2 4 6 7 9 11] :display "Lydian" :offset 5}
   :locrian {:intervals [0 1 3 5 6 8 10] :display "Locrian" :offset -1}
   :pentatonic-major {:intervals [0 2 4 7 9] :display "Major Pentatonic" :offset 0}
   :pentatonic-minor {:intervals [0 3 5 7 10] :display "Minor Pentatonic" :offset 0}
   :blues-major {:intervals [0 2 3 4 7 9] :display "Major Blues" :offset 0}
   :blues-minor {:intervals [0 3 5 6 7 10] :display "Minor Blues" :offset 0}
   :whole-tone {:intervals [0 2 4 6 8 10] :display "Whole Tone" :offset 0}
   :diminished-hw {:intervals [0 1 3 4 6 7 9 10] :display "Diminished (Half-Whole)" :offset 0
                   :alternatives [:octatonic-hw]}
   :diminished-wh {:intervals [0 2 3 5 6 8 9 11] :display "Diminished (Whole-Half)" :offset 0
                   :alternatives [:octatonic-wh]}
   :phrygian-dominant {:intervals [0 1 4 5 7 8 10] :display "Phrygian Dominant" :offset 0
                       :alternatives [:spanish-phrygian]}
   :hungarian-minor {:intervals [0 2 3 6 7 8 11] :display "Hungarian Minor" :offset 0}
   :double-harmonic {:intervals [0 1 4 5 7 8 11] :display "Double Harmonic" :offset 0
                     :alternatives [:gypsy]}
   :bebop-dominant {:intervals [0 2 4 5 7 9 10 11] :display "Bebop Dominant" :offset 0}
   :bebop-major {:intervals [0 2 4 5 7 8 9 11] :display "Bebop Major" :offset 0}})

;; ============================================================
;; 8b. CHORD QUALITIES (chord symbols)
;; ============================================================

(def chord-qualities
  "Root-relative {scale-step -> semitone-offset} for musics.ebnf's
   chord symbols' quality words -- LilyPond's OWN common/extended chord
   modifiers (Notation Reference, \"Common chord modifiers\"/\"Extended
   and altered chords\"), not invented. Step-KEYED, not a flat interval
   list, specifically so walk-chord-symbol's own '.step[+/-]'
   addition and '^step' removal syntax (LilyPond's own general
   alteration mechanism, applied ON TOP of whichever entry here a
   Quality word picked) can target/override/drop an exact scale degree
   -- 'later entries for a given step override earlier entries', per
   LilyPond's own docs, is only expressible if a step number is a real
   key, not just a position in a vector.

   :5 is LilyPond's own documented 'power chord' special case (root+
   fifth only, no third); :maj is a bare alias for :maj7 (LilyPond:
   writing maj alone still adds the raised/major 7th, since a plain
   major triad needs no modifier at all). 9/11/13 follow LilyPond's own
   additive rule verbatim: 'the chord is constructed by sequentially
   adding thirds to the root until the specified number has been
   reached', and 'the seventh step added as part of an extended chord
   will be the minor or flatted seventh, not the major seventh'. The
   11-omission wrinkle ('since an unaltered 11 does not sound good
   combined with an unaltered 13, the 11 is removed from a :13 major
   chord unless added explicitly') applies to :13/:maj13 (major 3rd)
   but not :m13 (minor 3rd), which keeps its 11 by default -- matching
   walk-chord-symbol's own '.11' addition syntax for restoring it,
   same shape LilyPond's own :13.11 uses."
  {:3    {1 0, 3 4}
   :5    {1 0, 5 7}
   :m    {1 0, 3 3, 5 7}
   :aug  {1 0, 3 4, 5 8}
   :dim  {1 0, 3 3, 5 6}
   :7    {1 0, 3 4, 5 7, 7 10}
   :maj7 {1 0, 3 4, 5 7, 7 11}
   :maj  {1 0, 3 4, 5 7, 7 11}
   :dim7 {1 0, 3 3, 5 6, 7 9}
   :m7   {1 0, 3 3, 5 7, 7 10}
   :6    {1 0, 3 4, 5 7, 6 9}
   :m6   {1 0, 3 3, 5 7, 6 9}
   :sus2 {1 0, 2 2, 5 7}
   :sus4 {1 0, 4 5, 5 7}
   :9     {1 0, 3 4, 5 7, 7 10, 9 14}
   :m9    {1 0, 3 3, 5 7, 7 10, 9 14}
   :maj9  {1 0, 3 4, 5 7, 7 11, 9 14}
   :11    {1 0, 3 4, 5 7, 7 10, 9 14, 11 17}
   :m11   {1 0, 3 3, 5 7, 7 10, 9 14, 11 17}
   :maj11 {1 0, 3 4, 5 7, 7 11, 9 14, 11 17}
   :13    {1 0, 3 4, 5 7, 7 10, 9 14, 13 21}
   :m13   {1 0, 3 3, 5 7, 7 10, 9 14, 11 17, 13 21}
   :maj13 {1 0, 3 4, 5 7, 7 11, 9 14, 13 21}
   ;; Shorthand, as chord symbols write them (m stays minor): M major
   ;; -- the triad, a word of its own here, so a chord symbol can name
   ;; it; M7 and up the major-seventh chords --, d
   ;; diminished, A augmented, s suspended (a bare s the fourth).
   :M    {1 0, 3 4, 5 7}
   :M7   {1 0, 3 4, 5 7, 7 11}
   :M9   {1 0, 3 4, 5 7, 7 11, 9 14}
   :M11  {1 0, 3 4, 5 7, 7 11, 9 14, 11 17}
   :M13  {1 0, 3 4, 5 7, 7 11, 9 14, 13 21}
   :d    {1 0, 3 3, 5 6}
   :d7   {1 0, 3 3, 5 6, 7 9}
   :A    {1 0, 3 4, 5 8}
   :A7   {1 0, 3 4, 5 8, 7 10}
   :s    {1 0, 4 5, 5 7}
   :s2   {1 0, 2 2, 5 7}
   :s4   {1 0, 4 5, 5 7}})

(def chord-step-defaults
  "The canonical, UNALTERED semitone offset for each scale step a
   chord's '.step[+/-]' addition can name -- LilyPond's own general
   alteration mechanism (Notation Reference, \"Extended and altered
   chords\"): a bare '.step' uses this value as-is, '.step+'/'.step-'
   raise/lower it by one semitone, ALWAYS computed fresh from this
   table rather than relative to whatever value (if any) the base
   Quality word already gave that step -- confirmed directly from
   LilyPond's own worked example, 'c1:3.5.5-.5+' resolving to an
   augmented triad (the THIRD entry for step 5 wins outright, not a
   cumulative -1 then +1 from a running value). Step 7 defaults to
   MINOR (10), matching the same 'extended chords default to a
   flatted/minor seventh' rule chord-qualities' own entries already
   follow -- this is one shared table, not a second, potentially
   drifting copy of the same fact."
  {1 0, 2 2, 3 4, 4 5, 5 7, 6 9, 7 10, 9 14, 11 17, 13 21})

;; ============================================================
;; 8c. CHORUSES
;; ============================================================

(def choruses
  "Chord choruses, from doc/md/lilypond-chordmode-chords.md, as roman
   numerals in musics.algo.harmonic.progression's notation (bars split
   by |, a bar's chords sharing it; a numeral, then a chord quality), in
   4/4, :tonic the key the PDF writes them in -- any other plays them
   there (prog/->mus :jazz-chorus {:tonic \"F\"})."
  {:blues-chorus
   {:tonic "C"
    :doc   "Twelve-bar blues: three four-bar phrases on I, IV and V, all dominant sevenths, the quick change (IV in bar 2) and V in the last bar"
    :scheme "I7 | IV7 | I7 | I7 | IV7 | IV7 | I7 | I7 | V7 | IV7 | I7 | V7"}
   :jazz-chorus
   {:tonic "B&"
    :doc   "Rhythm changes, the 32-bar AABA form of I Got Rhythm: A circles I-VI-II-V, the bridge a cycle of dominants (III7 VI7 II7 V7) two bars each, the last A ending on the tonic"
    :scheme (str "IM7 VI7 | IIm7 V7 | IIIm7 VI7 | IIm7 V7 | Vm7 I7 | IVM7 #IVd7 | IIIm7 VI7 | IIm7 V7 | "
                 "IM7 VI7 | IIm7 V7 | IIIm7 VI7 | IIm7 V7 | Vm7 I7 | IVM7 #IVd7 | IIIm7 VI7 | IIm7 V7 | "
                 "III7 | III7 | VI7 | VI7 | II7 | II7 | V7 | V7 | "
                 "IM7 VI7 | IIm7 V7 | IIIm7 VI7 | IIm7 V7 | Vm7 I7 | IVM7 #IVd7 | IIIm7 VI7 | IM7")}
   :jazz-ii-V-I-chorus
   {:tonic "C"
    :doc   "The ii-V-I four times, with the usual substitutions: plain, a secondary dominant (VI7 flat nine) back to the ii, plain, the tritone substitute (bII7) and a turnaround"
    :scheme "IIm7 V7 | IM7 | IIm7 V7 | IM7 VI7.9- | IIm7 V7 | IM7 | IIm7 bII7 | IM7 V7"}})

;; ============================================================
;; 9. TEMPOS
;; ============================================================

(def tempo-markings
  {:larghissimo 24, :adagissimo 24, :grave 35, :largo 50, :lent 52, :lento 52,
   :larghetto 63, :adagio 71, :adagietto 76, :marciaModerato 84, :andante 92,
   :andantino 94, :andanteModerato 102, :moderato 114, :allegretto 116,
   :allegroModerato 118, :allegro 138, :vivace 166, :vivacissimo 174,
   :allegrissimo 174, :allegroVivace 174, :presto 184, :prestissimo 200})

(def tempo-categories
  {:largo [40 60], :lento [45 60], :adagio [60 70], :andante [70 85],
   :moderato [85 100], :allegro [100 130], :vivace [130 160],
   :presto [160 200], :prestissimo [200 250]})


;; ============================================================
;; Instruction → context mapping
;; ============================================================

(def instruction-context
  "Map of !BANG_CONST keyword -> [context-key value].
   Merges dynamics, tempo-markings, and manual entries."
  (merge
   (into {} (for [[k v] dynamics]       [k [:volume v]]))
   (into {} (for [[k v] tempo-markings] [k [:Tempo v]]))
   ;; Dynamic changes (TODO: replace with envelope ramps)
   {:cresc [:volume 80] :decresc [:volume 30] :dim [:volume 30]}
   ;; Meter
   {:commonTime  [:Meter "4/4"]  :cutTime  [:Meter "2/2"]}
   ;; Swing / feel
   {:straight    [:swing 0.5]    :swing    [:swing 0.6]
    :shuffle     [:swing (/ 2.0 3)]
    :laidBack    [:groove 0.5]   :pushed   [:groove -0.5]}
   ;; Panning
   {:left       [:panning -1.0]  :center   [:panning 0.0]
    :right      [:panning 1.0]}
   ;; Stage position (panning proxy)
   {:stageLeft    [:panning -0.7]  :stageCenter [:panning 0.0]
    :stageRight   [:panning 0.7]
    :near         [:panning 0.0]   :far         [:panning 0.0]}
   ;; Style hints
   {:jazz         [:Algorithm "jazz"]
    :latin        [:Algorithm "latin"]
    :rock         [:Algorithm "rock"]
    :classical    [:Algorithm "classical"]
    :swingFeel    [:Algorithm "swing"]}))

;; ============================================================
;; 10. KEYS
;; ============================================================

(def signatures
  {:C  {:accidental 0  :tonic-pc 0  :display "C"}
   :G  {:accidental 1  :tonic-pc 7  :display "G"}
   :D  {:accidental 2  :tonic-pc 2  :display "D"}
   :A  {:accidental 3  :tonic-pc 9  :display "A"}
   :E  {:accidental 4  :tonic-pc 4  :display "E"}
   :B  {:accidental 5  :tonic-pc 11 :display "B"}
   :F# {:accidental 6  :tonic-pc 6  :display "F#" :alternative "G&"}
   :Gb {:accidental -6 :tonic-pc 6  :display "G&" :alternative "F#"}
   :Db {:accidental -5 :tonic-pc 1  :display "D&" :alternative "C#"}
   :Ab {:accidental -4 :tonic-pc 8  :display "A&" :alternative "G#"}
   :Eb {:accidental -3 :tonic-pc 3  :display "E&" :alternative "D#"}
   :Bb {:accidental -2 :tonic-pc 10 :display "B&" :alternative "A#"}
   :F  {:accidental -1 :tonic-pc 5  :display "F"}
   ;; beyond the circle above: the 7-sharp/-flat majors and the minors
   ;; spelled with a sharp tonic (G#.minor, 5 sharps). :accidental only
   ;; gives the side (sharps or flats) here.
   :C# {:accidental 7  :tonic-pc 1  :display "C#" :alternative "D&"}
   :Cb {:accidental -7 :tonic-pc 11 :display "C&" :alternative "B"}
   :G# {:accidental 8  :tonic-pc 8  :display "G#" :alternative "A&"}
   :D# {:accidental 9  :tonic-pc 3  :display "D#" :alternative "E&"}
   :A# {:accidental 10 :tonic-pc 10 :display "A#" :alternative "B&"}})

;; Natural letter <-> pitch-class/degree tables, shared between
;; leaf-parser (pitch resolution) and music-elements (key-implied
;; accidentals) -- previously duplicated as leaf-parser privates.
;; NOTE: signatures' own :accidental count is the tonic's *major*-key
;; signature specifically (D minor shares :D's entry, 2 sharps, but a
;; real D minor key signature is 1 flat) -- it's only meaningful when
;; scale is actually :major, so deriving which letters a key signature
;; alters must go through the Key's own computed :pitches (correct for
;; any 7-note scale-steps entry, mode or minor variant included), never
;; through this count directly -- confirmed by checking D minor against
;; it before settling on that approach.
(def diatonic-pcs
  "Note letter (lowercase) -> diatonic pitch class (C=0 through B=11)."
  {\c 0, \d 2, \e 4, \f 5, \g 7, \a 9, \b 11})

(def diatonic-degree
  "Note letter (lowercase) -> plain scale-degree 0..6 (c=0 .. b=6), with
   no pitch-class/semitone information at all."
  {\c 0, \d 1, \e 2, \f 3, \g 4, \a 5, \b 6})

(def letter-order
  "Natural letters in consecutive (alphabetical/scale-degree) order --
   degree N of any 7-note scale is letter-order[(tonic-degree + N) mod 7]."
  [\c \d \e \f \g \a \b])

;; ============================================================
;; REPL smoke-test
;; ============================================================

(comment
  (get note-name->pitch-class "c")       ;; => 0
  (:mf dynamics)                          ;; => 60
  (get articulations :staccato)           ;; => {:duration 0.4, :dynamic 0}
  (get articulation-shorthand "-.")       ;; => :staccato
  (get-in drums [38 :abbr])               ;; => "sna"
  (:pan midi-cc)                          ;; => 10
  (get-in scales [:dorian :intervals])    ;; => [0 2 3 5 7 9 10]
  (:tonic-pc (signatures :D))                   ;; => 2
  (quantity :tempo)                       ;; => {:type :int :min 30 :max 300 :default 100 :scale :log ...}
  )