;; context_keys.clj
;; The context-key registry: every !key: a musics text can set, with its
;; aliases, type, default and range. Numeric ranges and defaults come
;; from musics.common.music-data/quantities -- the one source of truth -- never
;; from a table of their own.

(ns musics.common.context-keys
  (:require [musics.common.music-data :as data]
            [musics.common.music-elements :as el]
            [musics.common.tuning :as tuning]))

;; ============================================================
;; Context key defaults
;; ============================================================

;; 11. CONTEXT KEYS
;; Note: defaults are derived from musics.common.context-keys
;;       where a corresponding range entry exists.
;; ============================================================

(def ^:private context-keys-registry (atom {}))

(defn- reg!
  "Register a context key. With :quantity, its default, range and scale
   come from musics.common.music-data/quantities; otherwise :default' is given."
  [kw type description & {:keys [quantity default' aliases category limits]}]
  (let [q  (when quantity (data/quantity quantity))
        ck {:name (name kw)
            :type type
            :default (if q (:default q) default')
            :description description
            :range (when q [(:min q) (:max q)])
            ;; bounds a written value must keep, for a key no slider shows
            :limits limits
            :scale (:scale q)
            :aliases aliases
            :category (or category :leaf)}]
    (swap! context-keys-registry assoc (name kw) ck)
    (doseq [a aliases] (swap! context-keys-registry assoc (name a) ck))
    kw))

;; World keys (uppercase)
(reg! :Algorithm :str "Algorithm name for the performer"
      :default' "" :aliases [:A] :category :world)
(reg! :Chord :str "Chord symbol or harmonic context"
      :default' "" :aliases [:C] :category :world)
(reg! :Delay :float "Echo: the seconds between a note and its repeats; 0 none"
      :quantity :delay :aliases [:D :delay] :category :world)
(reg! :Expression :float "Expression 0.0-1.0, followed while notes sound"
      :quantity :expression :aliases [:expression] :category :world)
(reg! :Form :str "Form/section markers"
      :default' "" :aliases [:F] :category :world)
(reg! :Key :any "Key: tonic and scale (!K:D.major)"
      :default' (el/key :C :major) :aliases [:K :key :k] :category :world)
(reg! :Meter :meter "Time signature"
      :default' (el/parse-meter-str "4/4") :aliases [:M :meter] :category :world)
(reg! :Orchestration :str "Orchestration preset name"
      :default' "" :aliases [:O] :category :world)
(reg! :Pedal :float "Sustain pedal: down from 0.5; written again, it is changed (lifted and pressed)"
      :quantity :pedal :aliases [:pedal] :category :world)
(reg! :QuantMode :str "Quantization mode"
      :default' "grid" :aliases [:Q] :category :world)
(reg! :Reverb :float "Reverb amount 0.0-1.0"
      :quantity :reverb :aliases [:R :reverb] :category :world)
(reg! :Chorus :float "Chorus amount 0.0-1.0"
      :quantity :chorus :aliases [:chorus] :category :world)
(reg! :Scale :str "Scale/mode name"
      :default' "major" :aliases [:S] :category :world)
(reg! :Tempo :int "Beats per minute"
      :quantity :tempo :aliases [:T :tempo] :category :world)
(reg! :a4 :float "The frequency of A, Hz (!a4:432); unset, 440 or what a .kbm tuning says"
      :limits [300 600] :category :world)
(reg! :tuning :any "Tuning: what the twelve keys sound (!tuning:just, !tuning:just.D)"
      :default' tuning/equal :category :world)
(reg! :Vibrato :float "Vibrato depth 0.0-1.0"
      :quantity :vibrato :aliases [:vibrato] :category :world)
(reg! :Voice :str "Voice name or selection"
      :default' "" :aliases [:V] :category :world)
(reg! :Width :float "Stereo width 0.0-1.0"
      :quantity :width :aliases [:W] :category :world)

;; Leaf keys (lowercase)
(reg! :accidentals :any "Bare-letter accidental mode: :implied (key-implied) or :explicit (literal, LilyPond-style)"
      :default' :implied :aliases [:acc])
(reg! :articulation :float "Note duration multiplier"
      :quantity :articulation :aliases [:a])
(reg! :bend :float "Pitch bend depth in semitones"
      :quantity :bend :aliases [:b])
(reg! :conformity :float "Rhythmic/algorithmic conformity"
      :quantity :conformity :aliases [:c])
(reg! :density :int "Subdivisions per beat"
      :quantity :density :aliases [:d])
(reg! :humanization :float "Random spread of onset and velocity"
      :quantity :humanization :aliases [:h])
(reg! :instrument :int "MIDI program number"
      :quantity :instrument :aliases [:i :timbre :program :prog])
(reg! :micro :float "Micro-timing offset in seconds"
      :quantity :micro :aliases [:m])
(reg! :octave :int "Octave shift"
      :quantity :octave :aliases [:o])
(reg! :panning :float "Stereo panning -1.0 .. +1.0"
      :quantity :panning :aliases [:p :pan])
(reg! :quantStrength :float "Quantization strength"
      :quantity :quant-strength :aliases [:q])
(reg! :rate :float "Envelope rate scaling"
      :quantity :ratio :aliases [:r])
(reg! :swing :float "Swing ratio: the long note's share of a pair"
      :quantity :swing :aliases [:s])
(reg! :kit :int "Drum kit: the drum channel's program (0 standard, 25 tr808, 40 brush)"
      :quantity :kit)
(reg! :accent :keyword "Accents heard: metric (by level in the bar), barlow (by Barlow's ranking), agogic (by length), none"
      :default' nil)
(reg! :accentDepth :float "How much !accent: weighs, 0..1"
      :quantity :accent-depth)
(reg! :groove :float "Laid back (+) or pushed (-), by the weakness of a note's place in the bar"
      :quantity :groove)
(reg! :swingUnit :ratio "The note value swung, in pairs (8 or 1/8: eighths)"
      :quantity :swing-unit)
(reg! :transposition :int "Semitone transposition"
      :quantity :semitones :aliases [:t :transpose])
(reg! :durScale :float "Duration scaling multiplier"
      :quantity :ratio :aliases [:u])
(reg! :volume :int "Volume, a whole number 0-100"
      :quantity :volume :aliases [:v :vol])
(reg! :window :int "Algorithmic window size"
      :quantity :window :aliases [:w])

;; ── Lookup API ──────────────────────────────────────────────

(defn context-key [kw]
  (let [ck (get @context-keys-registry (name kw))]
    (when (nil? ck) (throw (ex-info (str "Unknown context key: " kw) {:key kw})))
    ck))

(defn canonical-key
  "Resolve kw through the alias registry to its canonical keyword (e.g.
   :timbre/:program/:prog/:i -> :instrument). Unregistered keys (custom,
   algorithm-specific context values) pass through unchanged."
  [kw]
  (if-let [ck (get @context-keys-registry (name kw))]
    (keyword (:name ck))
    kw))

(defn root-defaults []
  (into {} (for [[name ck] @context-keys-registry :when (= name (:name ck))]
             [name (:default ck)])))

(defn context-keys
  "Every registered context key's own full config ({:name :type
   :default :description :range :aliases :category}), keyed by its
   CANONICAL keyword -- one entry per key, aliases collapsed out
   (context-keys-registry itself stores the identical config map under
   every alias too, e.g. :volume and :v/:vol all point at the same
   map; iterating the raw registry directly would repeat each entry
   once per alias). This is THE single source of truth for every
   registered key's own numeric range -- any other ns wanting to show
   or edit a context key's bounds (musics.gui.state's param-specs, for
   one) should read through this rather than hand-copying its own
   parallel {:min :max} table that could silently drift from it, the
   way an earlier GUI slider spec once did (hardcoded 0-128 for
   :volume against this registry's real 0-100)."
  []
  (->> @context-keys-registry
       vals
       distinct
       (map (fn [ck] [(keyword (:name ck)) ck]))
       (into {})))

(defn whole
  "v, a decimal number of an :int key (50.0, an interpolated 72.5), as the
   whole number it is (50, 73); anything else as it is."
  [kw v]
  (let [ck (get @context-keys-registry (name kw))]
    (if (and ck (= :int (:type ck)) (float? v)) (Math/round (double v)) v)))

(defn conform
  "v as the registry has key hold it: a whole number for an :int key, and a
   number outside the range of a linear key (volume, panning …) refused with
   the range. A log-scale key's range is only where its slider goes (a swing
   unit may be written 16 for a sixteenth); anything else, a custom key, a
   ratio, a name, as it is."
  [kw v]
  (let [ck (get @context-keys-registry (name kw))]
    (if (and ck (number? v) (not (ratio? v)))
      (let [v'      (whole kw v)
            [lo hi] (:range ck)]
        (when (and lo hi (= :linear (:scale ck)) (not (<= lo v' hi)))
          (throw (ex-info (str (:name ck) " is " lo ".." hi ", got " v) {:key kw :value v})))
        (when-let [[lo hi] (:limits ck)]
          (when-not (<= lo v' hi)
            (throw (ex-info (str (:name ck) " is " lo ".." hi ", got " v) {:key kw :value v}))))
        v')
      v)))

(defn volume->midi [vol]
  (-> vol (* 1.27) double Math/round (max 0) (min 127) int))
