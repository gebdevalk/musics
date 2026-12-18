(ns musics.mu.print
  "Printing in mu is isomorphic to reading: what is printed can be typed
   back and gives the same value (doc/md/mu-repl.md). Musical values print
   as musics text, absolutely and with explicit durations (C4/4,
   <C4 E4 G4>4); a container prints its children and the instructions
   written among them (the walker keeps each one's text); everything
   else prints as Clojure prints it. A stream prints as a seq (leaves)
   or as data (anything else); one made by repeating prints as what it
   repeats ('[60 62] ~, '[60 62] 3 times), another endless one shows
   its first 16 elements and an ellipsis."
  (:require [clojure.string :as str]
            [musics.common.music-elements :as el]
            [musics.common.tuning :as tn]
            [musics.domain :as d]
            [musics.input.reader.builder :as builder]
            [musics.input.reader.leaf-parser :as lp]
            [musics.mu.value :as v]
            [musics.pattern :as pattern]
            [musics.repo :as repo]))

(def ^:private auto-id-re
  "The ids the walker assigns: the prefix of each container type (builder/id-prefixes: s p c d pat tr)
   and the names of the transient ones, then a number."
  (re-pattern (str "(?:[a-z]|" (str/join "|" (concat (distinct (vals builder/id-prefixes))
                                                      ["repeat" "tremolo" "transpose" "reverse" "decorated"]))
                   ")[0-9]+")))

(defn auto-id?
  "An id the walker assigned (s1, p2, c1, pat1, tr1 …), not one that was written."
  [id]
  (boolean (re-matches auto-id-re (name id))))

(def ^:dynamic *names*
  "false: print music without its names (eq compares it so)."
  true)

(def ^:dynamic *decimals*
  "nil: a floating point value is written in full, as text that reads back as it was (what
   a saved session and every rebuilt value need). A number of places: it is written with that
   many decimals, to be read by a person (show-display)."
  nil)

(defn- float-text
  "x, a floating point value, with *decimals* places, or nil when it is to be written in full."
  [x]
  (when (and *decimals* (float? x) (Double/isFinite (double x)))
    (String/format java.util.Locale/ROOT (str "%." *decimals* "f") (object-array [(double x)]))))

(defn- id-prefix [node]
  (when-let [id (and *names* (:id node))]
    (when-not (auto-id? id) (str (name id) ": "))))

(defn- data-element [data-type x]
  (case data-type
    :pitch    (str/replace (lp/pitch->mus x) #"/$" "")
    :duration (str "/" (lp/duration->mus (rationalize x)))
    :string   (pr-str x)
    (cond (keyword? x)    (if (= data-type :name) (name x) (str x))
          (nil? x)        "nil"
          (= :LOOP (:type x)) (str (data-element nil (:items x)) " ~")
          (:mu/repeat (meta x)) (str (data-element nil (first (:mu/repeat (meta x)))) " ~")
          (sequential? x) (str "'[" (str/join " " (map #(data-element nil %) x)) "]")
          :else           (or (float-text x) (str x)))))

(def ^:private typed-data
  "Data types whose elements need their type written to read back."
  #{:pitch :name :articulation})

(declare show-node)

(defn- committed?
  "Is the child id k the very node the repo holds under k? Then it is
   printed as its reference (:k), not expanded -- reading it back refers
   to the same node instead of defining it again."
  [repo k]
  (and (keyword? k) (some? (get repo k)) (identical? (get repo k) (repo/current k))))

(def ^:dynamic ^:private *last-dur*
  "While a value prints: the duration written last, as text, in reading
   order -- a note whose duration is the same leaves it out, as the
   reader then inherits it."
  nil)

(def ^:dynamic ^:private *last-drum*
  "While a value prints: the drum key written last -- a drum with the
   same key leaves it out, as the reader then inherits it."
  nil)

(defn- leaf-text [part]
  (let [d    (lp/duration-text part)
        part (if (= :DRUM (:type part))
               (if (= (:program part) @*last-drum*)
                 (dissoc part :program)
                 (do (reset! *last-drum* (:program part)) part))
               part)]
    (if (= d @*last-dur*)
      (lp/part->mus part false)
      (do (reset! *last-dur* d) (lp/part->mus part)))))

(defn- tuplet-of [x]
  (when (and (map? x) (#{:PITCHED :REST :DRUM :LEAF} (:type x))) (lp/tuplet-factor x)))

(defn- child-texts
  "A container's children as a vector of texts; consecutive notes whose
   length is no note value, sharing a tuplet factor, as one tuplet,
   3:2[C4/8 D4 E4]. Eager, run by run, so durations are written in
   reading order."
  [repo node]
  (into [] (mapcat (fn [run]
                               (if-let [f (tuplet-of (first run))]
                                 [(str (lp/tuplet-count f) "["
                                       (str/join " " (mapv #(leaf-text (assoc % :duration (/ (rationalize (:duration %)) f) :ratio nil)) run))
                                       "]")]
                                 (into [] (keep (fn [k] (if (committed? repo k)
                                                          (str k)
                                                          (show-node repo (if (keyword? k) (get repo k) k)))))
                                       run))))
                  (partition-by tuplet-of (:children node))))

(defn- show-children [repo node] (str/join " " (child-texts repo node)))

(defn- track-cells
  "A track's cells as written, a | between the measures of pattern p."
  [p t]
  (if (and p (< 1 (pattern/measures p)))
    (str/join "|" (map #(pattern/measure-cells p t %) (range (pattern/measures p))))
    (:values t)))

(defn- track-text
  "A track stored by itself as mu reads it: X[ kick x...x... ], named when it has a name."
  [node]
  (str "X[ " (id-prefix node) (pattern/drum-abbr (:program node)) " " (:values node) " ]"))

(defn- pattern-text
  "A drum pattern as mu reads it: X{ beat: 4/4 hhc x.x. kick x... }, the meter when it was written,
   the measures when it has no tracks to show them, a track stored apart as :name."
  [node]
  (let [kids (:children node)
        parts (concat (when-let [m (:meter node)] [(str (:num m) "/" (:den m))])
                      (when (empty? kids) [(str (pattern/measures node))])
                      (map (fn [k] (if (keyword? k)
                                     (str k)
                                     (str (pattern/drum-abbr (:program k)) " " (track-cells node k))))
                           kids))]
    (str "X{ " (id-prefix node) (str/join " " parts) (when (seq parts) " ") "}")))

(def ^:private ^:dynamic *pitches-only*
  "True while what is inside a [ ] with notes of its own prints: S[ ] is not read there."
  false)

(defn- degree-seq?
  "Can node be written S[ ]: its notes are all degree notes at their own degrees (rests and bar
   lines beside them), or nested seqs that can?"
  [repo node]
  (let [kids (map #(if (keyword? %) (get repo %) %) (:children node))
        ok?  (fn [k] (cond (= :PITCHED (:type k)) (lp/degree-note? k)
                           (= :SEQ (:type k))     (degree-seq? repo k)
                           ;; rests, bar lines and instructions go with either
                           :else (not (or (#{:PAR :GROUP :DRUM} (:type k)) (d/iterator? k)))))]
    (boolean (and (seq kids) (every? ok? kids)
                  (some :degrees kids)))))

(def ^:private ^:dynamic *written*
  "An atom holding the names already written out in this show, or nil outside one."
  nil)

(defn- written-before
  "The reference to write for a seq or parallel whose name this show has written out already
   (:n), else nil, its name noted. Two definitions of one name in a text read as one."
  [node]
  (when-let [id (and *written* (id-prefix node) (:id node))]
    (if (contains? @*written* id)
      (str ":" (name id))
      (do (swap! *written* conj id) nil))))

(defn- note-children?
  "Does node hold a note or a drum of its own?"
  [repo node]
  (some #(let [k (if (keyword? %) (get repo %) %)] (#{:PITCHED :DRUM} (:type k))) (:children node)))

(def ^:dynamic *lines*
  "True when a parallel too long for a line is written one part to a line
   (show-display, for a person to read)."
  false)
(def ^:dynamic *indent* "")

(declare show-node)

(defn- show-par
  "{ … } : on one line, or with *lines* one part to a line, indented, when
   it holds a part of that kind or is longer than 60 characters."
  [repo node]
  (let [pad   *indent*
        texts (binding [*indent* (if *lines* (str pad "  ") pad)] (child-texts repo node))
        one   (str "{" (id-prefix node) (str/join " " texts) "}")]
    (if (and *lines* (>= (count texts) 2)
             (or (> (count one) 60) (some #(str/includes? % "\n") texts)))
      (str "{" (id-prefix node) "\n"
           (str/join "\n" (map #(str pad "  " %) texts))
           "\n" pad "}")
      one)))

(defn- show-node [repo node]
  (cond
    (nil? node)        nil
    (d/bar? node)      (apply str (repeat (:count node) "|"))
    (d/jump? node)     (d/jump-text node)
    (d/iterator? node) (let [{n :count :keys [alternative]} (:params node)
                             src (:source node)]
                         (str (str "repeat " (when (= :TREMOLO (:type node)) "tremolo ")
                                   (if (= n :infinite) "~" n) " " (show-node repo src))
                              (when alternative (str " volta " (show-node repo alternative)))))
    (:raw node)        (:raw node)
    (d/pattern? node)  (pattern-text node)
    (d/track? node)    (track-text node)
    (d/container? node)
    (case (:type node)
      :PAR     (or (written-before node) (show-par repo node))
      :GROUP   (str "( " (show-children repo node) " )")
      :CONTEXT (str "^{ " (id-prefix node) (show-children repo node) " }")
      :DATA    (let [t (:data-type node)]
                 (str "'[" (when (typed-data t) (str (name t) " "))
                      (str/join " " (map #(data-element t %) (:children node))) "]"))
      (str (when (:shuffle node) "shuffle ") (when (:choose node) (str "choose " (some->> (:weights node) (str/join ",") (#(str % " "))))) (when (:alternate node) "alternate ") (when-let [k (:rotate node)] (str "rotate " k " "))
           (or (written-before node)
               (if (and (not *pitches-only*) (degree-seq? repo node))
                 (str "S[" (id-prefix node) (binding [lp/*degrees* true] (show-children repo node)) "]")
                 ;; beside notes of its own, what is nested prints as its pitches
                 (str "[" (id-prefix node)
                      (binding [*pitches-only* (or *pitches-only* (note-children? repo node))
                                lp/*degrees* false]
                        (show-children repo node))
                      "]")))))
    :else (leaf-text node)))

(declare show*)

(defn show
  "x as mu text. A duration or drum key the reader would inherit from
   the note before it is left out; the first one is always written."
  [x]
  (if *last-dur*
    (show* x)
    (binding [*last-dur* (atom nil) *last-drum* (atom nil) *written* (atom #{})] (show* x))))

(defn- show*
  [x]
  (cond
    (v/pcset? x)          (v/pcset-text x)
    (v/ref? x)            (:label x)
    (:mu/repeat (meta x)) (let [[body n] (:mu/repeat (meta x))]
                            (str (show body) " " (if (= n :infinite) "~" (str n " times"))))
    (v/material? x)  (show-node (:repo x) (v/node x))
    (fn? x)          "#fn"
    (v/quotation? x) (:source x)
    (v/mark? x)      (apply str (repeat (:count x 1) "|"))
    (v/later? x)     (str (:length x) " later")
    (v/settings? x)  (str "@{" (apply str (map (fn [[k v]] (str " " (pr-str k) " " (show v))) (:entries x))) " }")
    (v/curve? x)     (str/join " " (map-indexed (fn [i [t y r]] (str (show y) (when-not (and (zero? i) (zero? t)) (str "@" t)) ({:up "<" :down ">"} r))) (:points x)))
    (symbol? x)      (str "'" x)
    (instance? musics.common.music_elements.Key x) (el/key->str x)
    (instance? musics.common.music_elements.Meter x) (el/meter->str x)
    (and (map? x) (contains? x :cents) (contains? x :root)) (tn/spec x)
    (and (map? x) (#{:PITCHED :REST :DRUM :LEAF} (:type x))) (leaf-text x)
    (and (map? x) (d/bar? x)) (apply str (repeat (:count x) "|"))
    (and (map? x) (d/jump? x)) (d/jump-text x)
    (and (vector? x) (contains? (meta x) :data-type))
    (let [t (:data-type (meta x))]
      (str "'[" (when (typed-data t) (str (name t) " ")) (str/join " " (map #(data-element t %) x)) "]"))
    (and (sequential? x) (not (string? x)))
    (let [shown (take 17 x)
          more  (> (count shown) 16)
          items (str/join " " (map show (take 16 shown)))
          leaves? (and (seq shown) (every? #(and (map? %) (#{:PITCHED :REST :DRUM :LEAF} (:type %))) (take 16 shown)))]
      (str (if leaves? "[" "'[") items (when more " …") "]"))
    :else (or (float-text x) (pr-str x))))

(defn show-display
  "show for a person to read: a floating point value with two decimals (0.5234 is 0.52,
   1.0 is 1.00), everything else as show writes it. Not for text that is read again."
  [x]
  (binding [*decimals* 2 *lines* true *indent* ""] (show x)))
