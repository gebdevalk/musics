(ns ^:parsing musics.input.reader.command-walk-test
  (:require [clojure.test :refer [deftest is testing are]]
            [musics.mu.value :as v]
            [musics.domain.context :as c]
            [musics.domain :as d]
            [musics.common.music-elements :as el]
            [musics.mu.eval :as e]
            [musics.mu.store :as store]
            [musics.repo :as repo]
            [musics.test-support :refer [with-fresh-session]]))

;; ── Helpers ─────────────────────────────────────────────────

(defn- resolve-child [tree child]
  (if (keyword? child) (get tree child) child))

(defn- tokens
  "Parse + walk text via the grammar parser, return top-level tokens
   (the root container's direct children, keyword refs resolved)."
  [text]
  (let [{:keys [tree root-id]} (v/read-domain text)
        root (get tree root-id)]
    (mapv (partial resolve-child tree) (:children root))))

(defn- first-token [text] (first (tokens text)))

(defn- wrapped-tokens
  "Like tokens, but wraps text in [ ] first and returns the WRAPPER's own
   children -- for content whose own top-level command is transient
   (transpose/reverse/grace splice their children into whatever's
   enclosing them, rather than registering their own container), so it
   can no longer sit bare at Program's own top level at all (see
   musics.ebnf's own TopElement comment: transient commands replay any
   instruction written inside them onto whatever's on the stack when
   they pop, which is :ROOT itself at the bare top level -- :ROOT is
   meant to be a read-only, guaranteed-value endpoint)."
  [text]
  (let [{:keys [tree root-id]} (v/read-domain (str "[" text "]"))
        root    (get tree root-id)
        wrapper (resolve-child tree (first (:children root)))]
    (mapv (partial resolve-child tree) (:children wrapper))))

(defn- first-wrapped-token [text] (first (wrapped-tokens text)))

;; ── Duration ratio (tuplets) ────────────────────────────────
;; No dedicated command at all -- a note's own Duration carries an
;; optional *Ratio suffix instead (see musics.ebnf's own DurationRatio),
;; inherited by every later note that omits its own Duration, until an
;; explicit new one is written again.

(deftest a-tuplet-scales-its-notes
  (testing "3:2[ ... ]: three in the time of two, each note at 2/3 of its written value"
    (let [ts (wrapped-tokens "a4 3:2[ c8 d e ] f")]
      (is (= [1/4 1/12 1/12 1/12 1/8] (map :duration ts)) "f after it inherits the written eighth, unscaled")
      (is (= [nil 2/3 2/3 2/3 nil] (map :ratio ts)) "the notes inside keep the factor, to print as a tuplet")))
  (testing "rests and drums inside are scaled too"
    (is (= [1/12 1/12 1/12] (map :duration (wrapped-tokens "3:2[ c8 r x ]")))))
  (testing "5/4: five in the time of four"
    (is (every? #(= 1/20 (:duration %)) (wrapped-tokens "5:4[ a16 b c d e ]"))))
  (testing "nested tuplets multiply"
    (is (= [1/12 1/36 1/36 1/36] (map :duration (wrapped-tokens "3:2[ c8 3:2[ d16 e f ] ]")))))
  (testing "a note's own factor applies within the tuplet's"
    (is (= [1/18] (map :duration (wrapped-tokens "3:2[ c8*2/3 ]"))))))

(deftest a-note-value-is-a-power-of-two
  (is (thrown-with-msg? Exception #"/3 is no note value.*3:2\[ c8 d e \]" (wrapped-tokens "c3")))
  (is (thrown-with-msg? Exception #"/20 is no note value" (wrapped-tokens "c20")))
  (is (= [2 4] (map :duration (wrapped-tokens "c\\breve d\\longa"))) "breve and longa read"))

(deftest duration-ratio-scales-and-is-inherited
  (testing "c4*2/3 scales duration by 2/3, inherited by later notes with
            no explicit Duration of their own"
    (let [ts (wrapped-tokens "c4*2/3 d e")]
      (is (= 3 (count ts)))
      (is (every? #(= 1/6 (:duration %)) ts)
          "1/4 * 2/3 = 1/6, inherited by d4 and e4")))

  (testing "c2*3/4 scales duration by 3/4"
    (let [ts (wrapped-tokens "c2*3/4 d2*3/4")]
      (is (= 2 (count ts)))
      (is (every? #(= 3/8 (:duration %)) ts)
          "1/2 * 3/4 = 3/8")))

  (testing "c8*4/5 -- 5 in the time of 4 -- scales duration by 4/5"
    (let [ts (wrapped-tokens "c8*4/5 d e f g")]
      (is (= 5 (count ts)))
      (is (every? #(= 1/10 (:duration %)) ts)
          "1/8 * 4/5 = 4/40 = 1/10")))

  (testing "an explicit new Duration with no ratio of its own clears the
            inherited ratio back to 1, not just the base duration"
    (let [ts (wrapped-tokens "c4*1/3 d e f4 g")]
      (is (= [1/12 1/12 1/12 1/4 1/4] (mapv :duration ts))))))

(deftest a-whole-factor-on-a-rest-is-the-multi-measure-rest
  (testing "r1*4 is R1*4: four whole notes"
    (is (= [4] (map :duration (wrapped-tokens "r1*4"))))
    (is (= (map :duration (wrapped-tokens "R1*4")) (map :duration (wrapped-tokens "r1*4")))))
  (testing "the next note keeps the duration it had, as after R1*4"
    (is (= (mapv :duration (wrapped-tokens "c4 R1*4 d")) (mapv :duration (wrapped-tokens "c4 r1*4 d"))))
    (is (= [1/4 4 1/4] (mapv :duration (wrapped-tokens "c4 r1*4 d")))))
  (testing "a whole factor on a note multiplies its value, and is inherited as a ratio is"
    (is (= [1/2 1/2] (mapv :duration (wrapped-tokens "c4*2 d"))))))

;; ── Transpose ───────────────────────────────────────────────

(deftest transpose-shifts-pitches
  (testing "transpose c d shifts pitches up by 2 semitones"
    (let [base  (wrapped-tokens "c4 d4")
          trans (wrapped-tokens "transpose c d [ c4 d4 ]")]
      (is (= 2 (count trans)))
      (is (= (mapv (partial + 2) (:pitches (first base)))
             (:pitches (first trans))))
      (is (= (mapv (partial + 2) (:pitches (second base)))
             (:pitches (second trans))))))

  (testing "transpose c g shifts pitches up by 7 semitones"
    (let [base  (wrapped-tokens "c4")
          trans (wrapped-tokens "transpose c g [ c4 ]")]
      (is (= (mapv (partial + 7) (:pitches (first base)))
             (:pitches (first trans)))))))

;; ── Reverse ─────────────────────────────────────────────────

(deftest reverse-reorders-children
  (testing "reverses a flat run of leaves -- order only, pitches/durations
            on each leaf itself are untouched"
    (let [base (wrapped-tokens "c4 d4 e4")
          rev  (wrapped-tokens "retrograde [ c4 d4 e4 ]")]
      (is (= (reverse (mapv :pitches base)) (mapv :pitches rev)))
      (is (= (mapv :duration base) (mapv :duration rev))
          "same durations, just in reverse order along with everything else"))))

;; transpose and reverse reach into nested seqs, references and repeats
;; (builder/deep-children!); a part referenced from outside changes as a copy.

(deftest reverse-recurses-into-nested-lines
  (let [{:keys [tree]} (v/read-domain "[verse: retrograde [ c4 [inner: d4 e4] f4 ]]")
        verse (get tree :verse)
        inner (get tree :inner)]
    (is (= [65 :inner 60] (mapv (fn [c] (if (keyword? c) c (first (:pitches c)))) (:children verse)))
        "the top level reversed")
    (is (= [[64] [62]] (mapv :pitches (:children inner))) "and the seq inside it too")))

(deftest transpose-recurses-and-copies-a-reference
  (let [{:keys [tree]} (v/read-domain "[mot: c4 d4] [song: transpose c d [ e4 [inner: f4] :mot repeat 2 [g4] ]]")
        song (get tree :song)
        [_ inner-id copy-id it] (:children song)]
    (is (= [[67]] (mapv :pitches (:children (get tree inner-id)))) "a nested seq moves")
    (is (not= :mot copy-id) "a referenced part is copied")
    (is (= [[62] [64]] (mapv :pitches (:children (get tree copy-id)))) "and the copy moves")
    (is (= [[60] [62]] (mapv :pitches (:children (get tree :mot)))) "the original keeps its pitches")
    (is (= [[69]] (mapv :pitches (:children (:source it)))) "a repeat's body moves")))

(deftest a-name-inside-a-nameless-body-is-refused
  (doseq [t ["[transpose c d [ x: c4 d4 ]]" "[retrograde [ x: c4 d4 ]]" "[3:2[ x: c8 d e ]]"]]
    (is (thrown-with-msg? Exception #"x: a name inside .* would be lost" (v/read-domain t)) t))
  (testing "a seq of its own inside it keeps its name"
    (is (contains? (:tree (v/read-domain "[transpose c d [ [x: c4 d4] ]]")) :x))))

(defn- pitches-of [text id] (mapv (comp first :pitches) (:children (get (:tree (v/read-domain text)) id))))

(deftest transpose-by-semitones
  (is (= [65 67] (pitches-of "[x: transpose 5 [ c4 d4 ]]" :x)))
  (is (= [48 50] (pitches-of "[x: transpose -12 [ c4 d4 ]]" :x))))

(deftest the-row-forms
  (testing "a name and its letter"
    (doseq [[long short want] [["retrograde" nil [67 64 62 60]] ["inversion" nil [60 58 56 53]]
                               ["retrograde-inversion" nil [53 56 58 60]] ["mirror" nil [66 64 62 59]]]]
      (is (= want (pitches-of (str "[x: " long " [ c4 d4 e4 g4 ]]") :x)) long)
      (when short
        (is (= want (pitches-of (str "[x: " short " [ c4 d4 e4 g4 ]]") :x)) short))))
  (is (= [65 63 61 58] (pitches-of "[x: inversion 5 [ c4 d4 e4 g4 ]]" :x)) "I5: inverted, then up 5")
  (testing "R alone is still a bar's rest"
    (is (= [:REST 64 62] (mapv #(if (= :REST (:type %)) :REST (first (:pitches %)))
                               (:children (get (:tree (v/read-domain "[x: R1 retrograde [ d4 e4 ]]")) :x))))))
  (is (= [true false] (mapv :tied (remove #(= 62 (first (:pitches %))) (:children (get (:tree (v/read-domain "[x: retrograde [ c4~ c8 d4 ]]")) :x)))))
      "a tie turns round with its notes")
  (is (thrown-with-msg? Exception #"jumps" (v/read-domain "[retrograde [ c4 d4 $ e4 DC ]]"))))

(deftest transpose-by-its-name
  (is (= [65 67] (pitches-of "[x: transpose 5 [ c4 d4 ]]" :x)))
  (is (= [62 64] (pitches-of "[x: transpose c d [ c4 d4 ]]" :x))))

(deftest choose-takes-one-weight-per-element
  (is (= [3 1] (:weights (get (:tree (v/read-domain "[x: choose 3,1 [[c4] [d4]]]"))
                              (first (:children (get (:tree (v/read-domain "[x: choose 3,1 [[c4] [d4]]]")) :x)))))))
  (is (thrown-with-msg? Exception #"1 weights for 2 elements" (v/read-domain "[choose 3 [[c4] [d4]]]")))
  (is (thrown-with-msg? Exception #"must not all be 0" (v/read-domain "[choose 0,0 [[c4] [d4]]]"))))

(deftest rotate-stays-a-part
  (is (= 1 (:rotate (get (:tree (v/read-domain "[x: rotate 1 [c4 d4]]")) (first (:children (get (:tree (v/read-domain "[x: rotate 1 [c4 d4]]")) :x))))))
      "rotate n [ … ] stays a part, rotated as it plays"))

(deftest reverse-refuses-a-repeat-with-endings
  (is (thrown-with-msg? Exception #"volta endings can't be played backwards"
                        (v/read-domain "[retrograde [ c4 repeat 2 [d4 e4] volta [f4] ]]"))))

;; ── Key-implied accidentals ─────────────────────────────────
;; A bare (unmarked) pitch letter resolves against the active key's own
;; implied accidental by default (:accidentals :implied) -- an explicit
;; accidental always overrides it outright, same as real notation.
;; :accidentals :explicit switches back to literal/LilyPond-style
;; (bare letter always natural, key ignored), and C major (the context
;; default when no !key: is ever set) implies nothing either way, so
;; any piece that never sets a key is completely unaffected.

(defn- leaf-tokens
  "Every leaf reachable from text's own root, at any depth -- a bare
   !key:/!acc:/etc. instruction can no longer sit directly at
   Program's own top level (see musics.ebnf's own TopElement comment:
   it would write straight into :ROOT's context, which is meant to be a
   read-only, guaranteed-value endpoint), so callers wrap their content
   in a real container and this recurses into it, rather than reading
   only :ROOT's own direct children the way `tokens` does."
  [text]
  (let [{:keys [tree root-id]} (v/read-domain text)]
    (letfn [(walk [node]
              (cond
                (d/pitched? node)      [node]
                (d/container? node) (mapcat walk (map (partial resolve-child tree) (:children node)))
                :else               []))]
      (vec (walk (get tree root-id))))))

(deftest key-implies-accidentals-on-bare-letters
  (testing "D major sharps F and C; other bare letters stay natural"
    (let [ts (leaf-tokens "[!key:D.major c4 d e f g a b c]")]
      (is (= [61 62 64 66 67 69 71 73] (mapv (comp first :pitches) ts))
          "C# D E F# G A B C#, i.e. every pitch class altered exactly where D major alters it")))
  (testing "F major flats B only"
    ;; b is a major 7th from the default relative reference (c4) --
    ;; \relative's nearest-fourth rule folds that down an octave, so b
    ;; lands at octave 3, not 4 (58 = Bb3, key-implied flat); the
    ;; following c folds back up to octave 4 (60 = C4, unaltered).
    (let [ts (leaf-tokens "[!key:F.major b4 c]")]
      (is (= [58 60] (mapv (comp first :pitches) ts)) "Bb3, then C4 (unaltered)")))
  (testing "C major (no key set) implies nothing"
    (let [ts (leaf-tokens "[c4 f4]")]
      (is (= [60 65] (mapv (comp first :pitches) ts))))))

(deftest explicit-accidental-overrides-key
  (testing "an explicit accidental always wins, key notwithstanding"
    (let [ts (leaf-tokens "[!key:D.major fn4 f4]")]
      (is (= [65 66] (mapv (comp first :pitches) ts))
          "explicit natural first (65, F), then bare f deferring to the key (66, F#)"))))

(deftest accidentals-explicit-mode-disables-key-implication
  (testing "!acc:explicit makes every bare letter literal again, regardless of key"
    (let [ts (leaf-tokens "[!key:D.major !acc:explicit c4 f4]")]
      (is (= [60 65] (mapv (comp first :pitches) ts)) "natural C, natural F -- key ignored")))
  (testing "!accidentals: -- the key's own name -- still reads the same"
    (let [ts (leaf-tokens "[!key:D.major !accidentals:explicit c4 f4]")]
      (is (= [60 65] (mapv (comp first :pitches) ts))))))

(deftest pulse-letter-builds-a-pulse-not-a-leaf
  (testing "p<duration> -- PitchLetterRel's own p slot -- builds a Pulse,
            not an ordinary pitched note (confirmed live before this fix:
            resolving p as an actual pitch threw a NullPointerException,
            since musics.common.music-data/diatonic-pcs has no p entry)"
    (let [t (first-wrapped-token "p4")]
      (is (d/skeleton? t))
      (is (= 1/4 (:duration t)))
      (is (= 1 (:value t)) "fixed default value for now -- see doc/md/why/decisions.md")))
  (testing "duration follows the same rules as any other leaf -- an
            explicit Duration, or falling back to the last one written"
    (let [ts (wrapped-tokens "p4 p8 p")]
      (is (= [1/4 1/8 1/8] (mapv :duration ts)))
      (is (every? d/skeleton? ts))))
  (testing "a p pulse never disturbs :last-pitch -- the next relative
            note still resolves against whatever was last actually sounded"
    (let [ts (wrapped-tokens "c4 p8 d4")]
      (is (= [60 nil 62] (mapv (fn [t] (first (:pitches t))) ts))
          "d resolves as the nearest fourth/fifth from c, not from p (which has no pitch)")))
  (testing "a p pulse letter inside a chord is a genuine PARSE-time error --
            musics.ebnf's own ChordPitch excludes it via a negative lookahead
            (!'p'), so it never even reaches the walker (confirmed live: this
            used to hit a NullPointerException at walk time before the
            walker-level guard, then a walk-time ex-info after that guard was
            added, and now a real instaparse parse failure since the grammar
            change)"
    (let [data (try (first-wrapped-token "<c e p>4")
                    (catch clojure.lang.ExceptionInfo e (ex-data e)))]
      (is (= 1 (get-in data [:failure :line])))
      (is (= 7 (get-in data [:failure :column]))
          "column 7 in \"[<c e p>4]\" -- right where p sits"))))

(deftest transpose-respell-uses-real-diatonic-spelling
  (testing "a transposed note that lands on a key's own scale degree is spelled with that degree's letter"
    ;; e (pc 4) transposed up a whole tone -> pc 6 (F#/Gb). Under D
    ;; major, pc 6 is genuinely the (sharped) 3rd scale degree, so it
    ;; should spell as f#, not gb (D major's own signature is sharps,
    ;; but more importantly pc 6 really is F# *in this key's scale*,
    ;; not just an arbitrary sharp-vs-flat sign guess).
    (let [t (first (leaf-tokens "[!key:D.major transpose c d [ e4 ]]"))]
      (is (= "f#4" (:id t))))))

;; ── Grace ───────────────────────────────────────────────────

(deftest grace-borrows-duration
  (testing "grace borrows a capped duration from the main note (never zero)"
    ;; c8 (1/8) wants to borrow from d4 (1/4); cap = 1/4 * 1/4 = 1/16,
    ;; so the grace note is clamped down to 1/16.
    (let [t (first-wrapped-token "grace c8 d4")]
      (is (= 1/16 (:duration t)))))

  (testing "grace adds grace modifier"
    (let [t (first-wrapped-token "grace c8 d4")]
      (is (some #(= "grace" (first %)) (:modifiers t)))))

  (testing "grace shrinks the main note by exactly the borrowed amount"
    (let [ts (wrapped-tokens "grace c8 d4")]
      (is (= 3/16 (:duration (second ts)))))))

(deftest acciaccatura-tags-type
  (testing "acciaccatura tags with acciaccatura and borrows duration"
    (let [t (first-wrapped-token "acciaccatura c8 d4")]
      (is (= 1/16 (:duration t)))
      (is (some #(and (= "grace" (first %))
                      (= "acciaccatura" (second %)))
                (:modifiers t))))))

(deftest appoggiatura-tags-type
  (testing "appoggiatura tags with appoggiatura and borrows duration"
    (let [t (first-wrapped-token "appoggiatura c8 d4")]
      (is (= 1/16 (:duration t)))
      (is (some #(and (= "grace" (first %))
                      (= "appoggiatura" (second %)))
                (:modifiers t))))))

;; ── Tremolo (note/chord) ────────────────────────────────────

(deftest tremolo-note-modifier
  (testing "c4:32 preserves duration and adds tremolo modifier"
    (let [t (first-wrapped-token "c4:32")]
      (is (= 1/4 (:duration t)))
      (is (some #(and (= "tremolo" (first %))
                      (= 32 (second %)))
                (:modifiers t))))))

(deftest tremolo-chord-modifier
  (testing "<c e>4:32 adds tremolo modifier to chord"
    (let [t (first-wrapped-token "<c e>4:32")]
      (is (= 1/4 (:duration t)))
      (is (some #(= "tremolo" (first %)) (:modifiers t)))
      (is (< 1 (count (:pitches t)))
          "chord should have multiple pitches"))))

;; ── Chord symbols ──────────────────────────────────────────
;; root:quality/bass, LilyPond's chordmode spelling as a leaf of its own.
;; Absolute (uppercase) roots throughout so each assertion is
;; self-evident against a known anchor (C4 = 60).

(deftest chord-symbol-common-qualities
  (testing "Each common-chord modifier resolves to LilyPond's own
            documented intervals (Notation Reference, 'Common chord
            modifiers') -- not invented"
    (are [text pitches] (= pitches (:pitches (first-wrapped-token text)))
      "C4:5"    [60 67]
      "C4:m"    [60 63 67]
      "C4:aug"  [60 64 68]
      "C4:dim"  [60 63 66]
      "C4:7"    [60 64 67 70]
      "C4:maj7" [60 64 67 71]
      "C4:maj"  [60 64 67 71]
      "C4:dim7" [60 63 66 69]
      "C4:m7"   [60 63 67 70]
      "C4:6"    [60 64 67 69]
      "C4:m6"   [60 63 67 69]
      "C4:sus2" [60 62 67]
      "C4:sus4" [60 65 67])))

(deftest chord-symbol-extended-qualities
  (testing "9/11/13 stack thirds up to the extent, defaulting to a
            minor 7th (LilyPond: 'the seventh step added as part of an
            extended chord will be the minor or flatted seventh, not
            the major seventh') -- verbatim from the docs, not invented"
    (are [text pitches] (= pitches (:pitches (first-wrapped-token text)))
      "C4:9"     [60 64 67 70 74]
      "C4:m9"    [60 63 67 70 74]
      "C4:maj9"  [60 64 67 71 74]
      "C4:11"    [60 64 67 70 74 77]
      "C4:m11"   [60 63 67 70 74 77]
      "C4:maj11" [60 64 67 71 74 77]))

  (testing "The 11 is dropped by default from a 13 chord built on a
            MAJOR third (:13 and :maj13 alike -- LilyPond: 'since an
            unaltered 11 does not sound good when combined with an
            unaltered 13, the 11 is removed from a :13 major chord
            unless it is added explicitly'), but kept for :m13 (minor
            third)"
    (is (= [60 64 67 70 74 81] (:pitches (first-wrapped-token "C4:13")))
        "13, 11 omitted")
    (is (= [60 64 67 71 74 81] (:pitches (first-wrapped-token "C4:maj13")))
        "maj13, 11 omitted")
    (is (= [60 63 67 70 74 77 81] (:pitches (first-wrapped-token "C4:m13")))
        "m13, 11 KEPT")))

(deftest chordmode-is-not-a-command
  (is (thrown? Exception (v/read-domain "[chordmode ( C4:m7 )]")) "chord symbols stand alone: C4:m7"))

(deftest a-note-without-a-quality-stays-a-note
  (is (= [60] (:pitches (first-wrapped-token "C4"))))
  (is (= [60 64 67] (:pitches (first-wrapped-token "C4:M"))) ":M is the major triad"))

(deftest chord-symbol-unrecognized-quality-throws
  (testing "A quality word the grammar's own Quality regex can't match
            is a parse error, not a silent no-op or a walk-time failure
            -- the grammar and the table are meant to agree exactly"
    (is (thrown? Exception (v/read-domain "[C4:bogus]")))))

(deftest chord-symbol-inversion-moves-existing-tone-without-duplicating
  (testing "Plain /bass, when that pitch CLASS is already part of the
            chord, moves it to the bottom rather than duplicating it --
            LilyPond's own documented distinction ('the pitch is not
            added but merely moved to the bottom of the chord')"
    (let [t (first-wrapped-token "C4:5/G3")]
      (is (= [55 60] (:pitches t))
          "the fifth (67) is replaced by a lower G, not duplicated -- 2 notes total, not 3"))))

(deftest chord-symbol-inversion-plus-always-adds
  (testing "/+bass always adds a new note regardless of whether that
            pitch class already sounds in the chord -- LilyPond's own
            documented distinction ('treated as an added note and thus
            printed twice')"
    (let [t (first-wrapped-token "C4:maj7/+E3")]
      (is (= [52 60 64 67 71] (:pitches t))
          "E (64) stays, PLUS a new lower E (52) added as the bass -- 5 notes, a duplicate pitch class"))))

(deftest chord-symbols-in-a-line-are-leaves-of-their-own
  (let [ts (wrapped-tokens "C4:m G4:7")]
    (is (= 2 (count ts)))
    (is (every? d/pitched? ts))
    (is (= [60 63 67] (:pitches (first ts))))
    (is (= [67 71 74 77] (:pitches (second ts))))))

(deftest chord-symbol-dot-addition-overrides-not-accumulates
  (testing "LilyPond's own canonical worked example: c:3.5.5-.5+
            resolves to an augmented triad -- each .step[+/-] entry
            OVERRIDES step 5 outright, computed fresh from the step's
            own default (7) each time, not a cumulative -1 then +1 from
            whatever was there before (which would also land on 7, not
            8) -- confirmed against LilyPond's own docs, not assumed"
    (is (= [60 64 68] (:pitches (first-wrapped-token "C4:3.5.5-.5+")))))

  (testing "A bare .step addition uses that step's own canonical
            default interval"
    (is (= [60 64 67] (:pitches (first-wrapped-token "C4:3.5")))
        "3 + a bare added 5 = an ordinary major triad")))

(deftest chord-symbol-dot-addition-builds-altered-chords-not-in-the-fixed-table
  (testing "Half-diminished (m7 with a flatted 5th) is reachable only
            via the general addition mechanism, no fixed :quality word
            of its own -- m7.5- glues the alteration onto step 5"
    (is (= [60 63 66 70] (:pitches (first-wrapped-token "C4:m7.5-")))
        "half-diminished: C Eb Gb Bb"))

  (testing "A minor-major7 (m triad + RAISED 7th) needs '.7+' -- an
            alteration glued directly onto the base quality word with
            no dot (e.g. 'm7+') is NOT valid grammar here, confirmed
            live: only ChordAddition's own '.step[+/-]' shape reaches
            +/-, matching how LilyPond's own modifier grammar keeps
            alterations tied to an explicit step, never bare-glued onto
            a quality word"
    (is (= [60 63 67 71] (:pitches (first-wrapped-token "C4:m.7+")))
        "m (minor triad) + an explicit major-7th addition")))

(deftest chord-symbol-caret-removal-drops-named-steps
  (testing "^step drops that scale degree outright -- LilyPond's own
            'no3'/'no5' style voicings"
    (is (= [60 67 70 74] (:pitches (first-wrapped-token "C4:9^3")))
        "9 chord, no 3rd")
    (is (= [60 70 74] (:pitches (first-wrapped-token "C4:9^3.5")))
        "9 chord, no 3rd AND no 5th -- one ^, dot-separated, not one ^ per step")))

(deftest chord-symbol-dot-addition-restores-the-13-chords-own-dropped-11
  (testing "LilyPond's own :13.11 -- explicitly adding the 11 back onto
            a 13 chord that would otherwise omit it by default (see
            chord-symbol-extended-qualities above)"
    (is (= [60 64 67 70 74 77 81] (:pitches (first-wrapped-token "C4:13.11"))))))

(deftest chord-symbol-addition-and-removal-combine-in-one-entry
  (testing "Additions (all of them) apply before removals, per
            LilyPond's own ordering ('Following any steps to be added,
            a series of steps to be removed...')"
    (is (= [60 67 74 77 81] (:pitches (first-wrapped-token "C4:13.11^3.7")))
        "13.11 with the 3rd and 7th both then removed")
    (is (= [60 63 67 70 74 81] (:pitches (first-wrapped-token "C4:m13^11")))
        "m13 keeps its 11 by default (see chord-symbol-extended-qualities), removed here explicitly")))

;; ── Chord symbols in a seq ─────────────────────────────────
;; A note with a ':' quality is a chord, its quality
;; required. A tremolo is 8/16/32/64/128, never a quality, so the two
;; can't meet.

(deftest a-chord-symbol-is-a-chord-in-a-line
  (are [text pitches] (= pitches (:pitches (first-wrapped-token text)))
    "C4:7"       [60 64 67 70]
    "C4/1:m7"    [60 63 67 70]
    "C4:13"      [60 64 67 70 74 81]
    "C4:m7.5-"   [60 63 66 70]
    "C4:9^3"     [60 67 70 74]
    "C4:7/E3"    [52 60 67 70])
  (is (= 1 (:duration (first-wrapped-token "C4/1:7"))))
  (testing "it keeps the relative chain and the duration going, as a note does"
    (let [[a b c] (wrapped-tokens "c4:7 g:m d")]
      (is (= [60 64 67 70] (:pitches a)))
      (is (= [[55 58 62] 1/4] [(:pitches b) (:duration b)]) "g below c, a quarter")
      (is (= [50] (:pitches c)) "a note without a quality stays a note, d a fourth below g"))))

(deftest the-shorthand-qualities
  (are [q pitches] (= pitches (:pitches (first-wrapped-token (str "C4:" q))))
    "m"   [60 63 67]
    "M"   [60 64 67]
    "M7"  [60 64 67 71]
    "M9"  [60 64 67 71 74]
    "d"   [60 63 66]
    "d7"  [60 63 66 69]
    "A"   [60 64 68]
    "A7"  [60 64 68 70]
    "s"   [60 65 67]
    "s2"  [60 62 67]
    "s4"  [60 65 67])
  (testing "the long words too"
    (is (= [60 63 66 69] (:pitches (first-wrapped-token "C4:dim7"))))))

(deftest a-tremolo-is-a-power-of-two-from-8
  (doseq [n [8 16 32 64 128]]
    (let [t (first-wrapped-token (str "c4:" n))]
      (is (= [60] (:pitches t)) (str n " is a tremolo"))
      (is (some #(= ["tremolo" n] %) (:modifiers t)))))
  (is (thrown? Exception (v/read-domain "[c4:12]")) "12 is neither a tremolo nor a quality"))

;; ── Ornaments glued onto notes ───────────────────────────────

(deftest ornament-note-modifier
  ;; Regression coverage: extract-modifiers' :Ornament case looked for
  ;; a :Name child, but Ornament = <'\'> OrnamentName tags its child
  ;; :OrnamentName, not :Name -- so the name always came through nil
  ;; ("ornament" nil), and expand's ornament dispatch (looked up by
  ;; name) silently no-op'd for every ornament ever written in real
  ;; source text, regardless of what modifier was actually asked for.
  (testing "c4\\trill adds an ornament modifier with the real name, not nil"
    (let [t (first-wrapped-token "c4\\trill")]
      (is (some #(= ["ornament" "trill"] %) (:modifiers t)))))

  (testing "other ornament names also come through correctly"
    (doseq [name ["mordent" "turn" "prallup" "fermata"]]
      (let [t (first-wrapped-token (str "c4\\" name))]
        (is (some #(= ["ornament" name] %) (:modifiers t))
            (str name " should be captured, not nil"))))))

;; ── Dynamic marks glued onto notes/chords ───────────────────

;; note-dynamic-sets-volume-going-forward and the hairpin/chain equivalents
;; live further down, after root-ctx is defined -- see the "Instruction
;; timestamps" section.

;; ── Repeat (Iterator) ──────────────────────────────────────

(deftest repeat-volta-creates-iterator
  (testing "repeat 2 produces an Iterator"
    (let [ts   (wrapped-tokens "repeat 2 [c4 d4]")
          iter (first ts)]
      (is (= 1 (count ts)))
      (is (d/iterator? iter))
      (is (= :REPEAT (:type iter)))
      (is (= 2 (get-in iter [:params :count])))
      (is (= :volta (get-in iter [:params :repeat-type]))))))

(deftest repeat-has-no-type-word
  (testing "repeat 4 produces an Iterator, the one kind of repeat"
    (let [iter (first (wrapped-tokens "repeat 4 [c4]"))]
      (is (d/iterator? iter))
      (is (= :REPEAT (:type iter)))
      (is (= 4 (get-in iter [:params :count])))
      (is (= :volta (get-in iter [:params :repeat-type]))))))

(deftest repeat-source-has-children
  (testing "Iterator source contains the walked notes"
    (let [iter (first (wrapped-tokens "repeat 2 [c4 d4 e4]"))]
      (is (d/iterator? iter))
      (is (d/container? (:source iter)))
      (is (= 3 (count (:children (:source iter))))))))

(deftest repeat-with-alternative
  (testing "repeat with alternative stores alternative composite"
    (let [iter (first (wrapped-tokens "repeat 2 [c4 d4] volta [e4 f4]"))]
      (is (d/iterator? iter))
      (is (some? (get-in iter [:params :alternative])))
      (is (d/container? (get-in iter [:params :alternative]))))))

;; ── Measured tremolo (Iterator) ─────────────────────────────

(deftest measured-tremolo-creates-iterator
  (testing "repeat tremolo 4 produces an Iterator"
    (let [iter (first (wrapped-tokens "repeat tremolo 4 [c16 d16]"))]
      (is (d/iterator? iter))
      (is (= :TREMOLO (:type iter)))
      (is (= 4 (get-in iter [:params :count])))
      (is (d/container? (:source iter)))
      (is (= 2 (count (:children (:source iter))))))))

;; ── Instruction timestamps ──────────────────────────────────

(def root-ctx (c/context-root {"Tempo" 120 "volume" 0.8 "timbre" 42}))

(deftest assignment-value-with-glued-direction-produces-a-standalone-crescendo
  (testing "!vol:mf< sets volume AND marks a ramp-start in one instruction --
            the standalone-Assignment equivalent of c4\\mf<, usable for any
            key (not just volume, and not tied to a note)"
    (let [seq-c (first-token "[!vol:mf< c4 d4 e4 !vol:ff f4]")
          ctx   (:context seq-c)]
      (is (= 60 (c/ctx-value-chain [ctx root-ctx] "volume" 0.0))
          "mf = 60 right at the start")
      (is (= 70.0 (c/ctx-value-chain [ctx root-ctx] "volume" 0.375))
          "midway between the ramp's own start (t=0) and end (t=0.75, f4's
           onset): mf (60) and ff (80) interpolated exactly halfway")
      (is (= 80 (c/ctx-value-chain [ctx root-ctx] "volume" 0.75))
          "ff = 80 at f4's onset")))
  (testing "!vol:mf alone (no trailing direction) is unaffected -- still a
            plain :fixed point, no ramp-start"
    (let [seq-c (first-token "[!vol:mf c4 d4]")
          ctx   (:context seq-c)]
      (is (= 60 (c/ctx-value-chain [ctx root-ctx] "volume" 0.0)))
      (is (= 60 (c/ctx-value-chain [ctx root-ctx] "volume" 0.25))
          "still mf, no interpolation -- there's nothing to ramp toward"))))

(deftest instruction-timestamp-bang-const
  (testing "!pp at start, !ff after two quarter notes → volume changes at 0.5"
    (let [seq-c (first-token "[!pp c4 d4 !ff e4]")
          ctx   (:context seq-c)]
      (is (= 30 (c/ctx-value-chain [ctx root-ctx] "volume" 0.0))
          "pp = 30 at time 0")
      (is (= 30 (c/ctx-value-chain [ctx root-ctx] "volume" 0.25))
          "still pp between the two dynamics")
      (is (= 80 (c/ctx-value-chain [ctx root-ctx] "volume" 0.5))
          "ff = 80 at accumulated time 0.5"))))

(deftest instruction-timestamp-assignment
  (testing "Two !vol assignments at different positions prove timestamps"
    (let [seq-c (first-token "[c4 !vol:40 d4 !vol:80 e4]")
          ctx   (:context seq-c)]
      ;; !vol:40 at time 0.25 (after c4), !vol:80 at time 0.5 (after c4+d4)
      ;; :vol is an alias of :volume -- walk-assignment canonicalizes it,
      ;; so it must be queried back under the canonical key.
      (is (= 40 (c/ctx-value-chain [ctx root-ctx] "volume" 0.25))
          "vol = 40 at time 0.25")
      (is (= 40 (c/ctx-value-chain [ctx root-ctx] "volume" 0.375))
          "still 40 between the two assignments (FIXED)")
      (is (= 80 (c/ctx-value-chain [ctx root-ctx] "volume" 0.5))
          "vol = 80 at time 0.5"))))

(deftest instruction-timestamp-at-start
  (testing "Instruction at start of sequence lands at time 0.0"
    (let [seq-c (first-token "[!ff c4 d4]")
          ctx   (:context seq-c)]
      (is (= 80 (c/ctx-value-chain [ctx root-ctx] "volume" 0.0))
          "ff = 80 at time 0.0"))))

(deftest instruction-no-early-shadow
  (testing "Mid-sequence !ff does not shadow parent volume before its timestamp"
    (let [seq-c (first-token "[c4 d4 !ff e4]")
          ctx   (:context seq-c)]
      ;; !ff lands at time 0.5 -- before that, volume inherits from root-ctx (0.8)
      (is (= 0.8 (c/ctx-value-chain [ctx root-ctx] "volume" 0.0))
          "before !ff: inherits root default 0.8")
      (is (= 0.8 (c/ctx-value-chain [ctx root-ctx] "volume" 0.25))
          "still root default at 0.25")
      (is (= 80 (c/ctx-value-chain [ctx root-ctx] "volume" 0.5))
          "!ff takes effect at 0.5"))))

;; ── Meter ───────────────────────────────────────────────────

(deftest meter-bare-ratio-reaches-context
  (testing "!Meter:7/8 (bare ratio) actually lands in the context, not just
            the printed instruction -- this was silently a no-op before"
    (let [seq-c (first-token "[!Meter:7/8 c4 d4]")
          ctx   (:context seq-c)
          m     (c/ctx-value-chain [ctx root-ctx] "Meter" 0.0)]
      (is (= 7 (:num m)))
      (is (= 8 (:den m)))
      (is (nil? (:subdivisions m))))))

(deftest meter-additive-string-reaches-context
  (testing "!Meter:\"7/8(2+2+3)\" (quoted, additive) sets an explicit grouping"
    (let [seq-c (first-token "[!Meter:\"7/8(2+2+3)\" c4 d4]")
          ctx   (:context seq-c)
          m     (c/ctx-value-chain [ctx root-ctx] "Meter" 0.0)]
      (is (= 7 (:num m)))
      (is (= 8 (:den m)))
      (is (= [2 2 3] (:subdivisions m))))))

(deftest meter-alias-canonicalizes
  (testing "!M:3/4 (the :M alias) reads back under the canonical :Meter key"
    (let [seq-c (first-token "[!M:3/4 c4]")
          ctx   (:context seq-c)
          m     (c/ctx-value-chain [ctx root-ctx] "Meter" 0.0)]
      (is (= 3 (:num m)))
      (is (= 4 (:den m))))))

;; ── Tempo ───────────────────────────────────────────────────

(deftest tempo-bare-int-reaches-context
  (testing "!tempo:120 (bare BPM, no note-value) lands under :Tempo"
    (let [seq-c (first-token "[!tempo:120 c4]")
          ctx   (:context seq-c)]
      (is (= 120 (c/ctx-value-chain [ctx root-ctx] "Tempo" 0.0))))))

(deftest tempo-mark-quarter-equivalent
  (testing "!tempo:4=120 (quarter=120) is the same as the bare-BPM form"
    (let [seq-c (first-token "[!tempo:4=120 c4]")
          ctx   (:context seq-c)]
      (is (= 120 (c/ctx-value-chain [ctx root-ctx] "Tempo" 0.0))))))

(deftest tempo-mark-eighth-note-halves
  (testing "!tempo:8=120 (eighth=120) is quarter-equivalent 60 -- an eighth
            note is half a quarter, so eighth=120 is the same speed as
            quarter=60"
    (let [seq-c (first-token "[!tempo:8=120 c4]")
          ctx   (:context seq-c)]
      (is (= 60 (c/ctx-value-chain [ctx root-ctx] "Tempo" 0.0))))))

(deftest tempo-mark-ratio-note-value
  (testing "!tempo:3/8=120 (dotted-quarter=120) takes the ratio as-is:
            120 * 3/8 * 4 = 180"
    (let [seq-c (first-token "[!tempo:3/8=120 c4]")
          ctx   (:context seq-c)]
      (is (= 180 (c/ctx-value-chain [ctx root-ctx] "Tempo" 0.0))))))

(deftest tempo-mark-dotted-note-value
  (testing "!T:4.=80 is a dotted quarter at 80, 120 quarters; !T:2.=60 180"
    (is (= 120 (c/ctx-value-chain [(:context (first-token "[!T:4.=80 c4]")) root-ctx] "Tempo" 0.0)))
    (is (= 180 (c/ctx-value-chain [(:context (first-token "[!T:2.=60 c4]")) root-ctx] "Tempo" 0.0)))
    (is (= 105 (c/ctx-value-chain [(:context (first-token "[!T:4..=60 c4]")) root-ctx] "Tempo" 0.0)) "double dotted")))

(deftest meter-lowercase-alias
  (is (= (el/parse-meter-str "6/8") (c/ctx-value-chain [(:context (first-token "[!meter:6/8 c8]")) root-ctx] "Meter" 0.0))))

(deftest tempo-Tempo-and-T-aliases-canonicalize
  (testing "!Tempo:130 and !T:140 both read back under the same :Tempo key
            (previously broken -- resolve.clj queried lowercase :tempo,
            which only the bare !tempo: spelling happened to match)"
    (let [seq-Tempo (first-token "[!Tempo:130 c4]")
          seq-T     (first-token "[!T:140 c4]")]
      (is (= 130 (c/ctx-value-chain [(:context seq-Tempo) root-ctx] "Tempo" 0.0)))
      (is (= 140 (c/ctx-value-chain [(:context seq-T) root-ctx] "Tempo" 0.0))))))

;; ── Tempo markings (BangConst) ────────────────────────────────

(deftest tempo-marking-bang-const-single-word
  (testing "!allegro (and friends) resolve through instruction-context's
            merged tempo-markings straight to :Tempo -- no separate wiring
            needed for single-word names, since walk-bang-const already
            looks up any keyword generically"
    (doseq [[name bpm] {"largo" 50 "andante" 92 "moderato" 114
                        "allegro" 138 "vivace" 166 "presto" 184
                        "prestissimo" 200}]
      (let [seq-c (first-token (str "[!" name " c4]"))
            ctx   (:context seq-c)]
        (is (= bpm (c/ctx-value-chain [ctx root-ctx] "Tempo" 0.0))
            (str "!" name " -> " bpm))))))

(deftest tempo-marking-bang-const-compound-camelcase
  (testing "Compound tempo-markings are camelCase keys of music-data.clj's
            tempo-markings, since BangConst's Name token (musics.ebnf) can't
            contain a hyphen"
    (doseq [[name bpm] {"marciaModerato" 84 "andanteModerato" 102
                        "allegroModerato" 118 "allegroVivace" 174}]
      (let [seq-c (first-token (str "[!" name " c4]"))
            ctx   (:context seq-c)]
        (is (= bpm (c/ctx-value-chain [ctx root-ctx] "Tempo" 0.0))
            (str "!" name " -> " bpm))))))

;; ── Auto-id laziness ────────────────────────────────────────

(deftest named-container-never-spends-an-auto-id
  (testing "[verse: ...] never touches the :SEQ auto-id counter -- id
            assignment is lazy (ensure-id, at pop time), so an explicit
            name means the counter slot is never even requested"
    (let [{:keys [auto-ids]} (v/read-domain "[verse: c4 d4]")]
      (is (= {} auto-ids)))))

(deftest unnamed-sibling-still-gets-the-first-real-slot
  (testing "A later unnamed container gets :s1, not :s2 -- the earlier
            named sibling never consumed :s1 for itself"
    (let [{:keys [tree auto-ids]} (v/read-domain "[verse: c4 d4] [c4 d4]")]
      (is (= {:SEQ 1} auto-ids))
      (is (contains? tree :s1))
      (is (not (contains? tree :s2))))))

(deftest transient-container-never-spends-an-auto-id
  (testing "transpose is spliced away and never registered under any id
            -- it must not consume an auto-id slot on the way either
            (the wrapping [ ] does spend exactly one, for itself --
            transpose can no longer sit bare at Program's own top
            level, see musics.ebnf's own TopElement comment)"
    (let [{:keys [auto-ids]} (v/read-domain "[transpose c d [ c4 d4 e4 ]]")]
      (is (= {:SEQ 1} auto-ids)))))

(deftest repeat-source-still-gets-a-real-id
  (testing "walk-repeat/walk-tremolo peek a nested source container off
            the stack without ever calling pop-container (it must not
            register under a top-level id or link into the parent's own
            :children) -- but it still needs a real id of its own for
            print-structure/inspection to show"
    (let [{:keys [tree]} (v/read-domain "[v: repeat 2 [c4 d4]]")
          iter (first (:children (get tree :v)))]
      (is (some? (:id (:source iter)))))))

;; ── Transient commands replay their context onto the parent ─

;; \transpose/\reverse/a grace decoration all push a transient
;; container with its own :context, then splice its children into the
;; parent and discard the container itself -- before builder/
;; replay-context!, any instruction written against that container's own
;; context (standalone !f, or a note-suffix \f) vanished along with it.
;; Now it's replayed onto the parent at the beat the block started, so it
;; takes effect from there and sticks forward, same as any instruction --
;; even past the end of the transient block, exactly as if the wrapping
;; command had never been there.

(deftest reverse-standalone-instruction-survives-and-sticks
  (testing "!f inside reverse reaches :v's own context, and is still in
            effect for a later sibling outside the reverse block"
    (let [seq-c (first-token "[retrograde [ !f c4 d4 e4 ] d4]")
          ctx   (:context seq-c)]
      (is (= 70 (c/ctx-value-chain [ctx root-ctx] "volume" 0.0)))
      (is (= 70 (c/ctx-value-chain [ctx root-ctx] "volume" 100.0))))))

(deftest transpose-instruction-survives-and-sticks
  (testing "Same as reverse, for transpose"
    (let [seq-c (first-token "[transpose c d' [ !f c4 d4 ] d4]")
          ctx   (:context seq-c)]
      (is (= 70 (c/ctx-value-chain [ctx root-ctx] "volume" 100.0))))))

(deftest plain-nested-sequence-does-not-leak
  (testing "Sanity check: a GENUINE nested Sequence (not transient) keeps
            its own dynamic properly contained -- it must NOT reach a
            sibling outside its own brackets, unlike the transient cases
            above. Confirms the fix is specific to transient splicing,
            not a blanket change to how context scoping works"
    (let [seq-c (first-token "[[!f c4 d4] d4]")
          ctx   (:context seq-c)]
      (is (nil? (c/ctx-value-chain [ctx] "volume" 100.0))
          "outer sequence's own context (no root fallback) sees nothing --
           !f never touched it, it's scoped to the inner Sequence alone"))))

;; ── Variables (\name, bound by mu's :=) ───────────────────────

(defn- read-mu
  "Read text as a file is read (musics.mu.store/read!) into a fresh repo,
   mu's state restored afterwards; the repo it leaves."
  [text]
  (let [saved @e/state]
    (try
      (with-fresh-session
        (when-not (store/read! text) (throw (ex-info "didn't read" {:text text})))
        (into {} @(repo/registry)))
      (finally (reset! e/state saved)))))

(deftest a-bound-name-splices-flat-into-the-reference-site
  (let [tree (read-mu "'motif [c4 d4] := [v: \\motif e4]")]
    (is (= 3 (count (:children (get tree :v)))))
    (is (every? d/pitched? (:children (get tree :v))))))

(deftest a-name-must-be-bound-first
  (let [saved @e/state]
    (try
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"bound by the := it comes before"
                            (e/run-text [] "[v: \\motif] 'motif [c4 d4] :=")))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"nothing is bound to nope"
                            (e/run-text [] "[v: \\nope]")))
      (finally (reset! e/state saved)))))

(deftest rebinding-is-position-sensitive
  (let [tree (read-mu "'motif [c4] := [a: \\motif] 'motif [d4] := [b: \\motif]")]
    (is (= [60] (:pitches (first (:children (get tree :a))))))
    (is (= [62] (:pitches (first (:children (get tree :b))))))))

(deftest a-bound-lines-instruction-sticks-forward-via-replay
  (testing "!f inside the bound seq reaches the reference site's context
            and sticks forward, as transpose/a grace decoration do"
    (let [vctx (:context (get (read-mu "'motif [!f c4 d4] := [v: \\motif e4]") :v))]
      (is (= 70 (c/ctx-value-chain [vctx] "volume" 0.0)))
      (is (= 70 (c/ctx-value-chain [vctx] "volume" 100.0))))))

(deftest each-dot-adds-half-of-the-one-before
  (is (= [1/4 3/8 7/16 15/32 7/4]
         (map :duration (wrapped-tokens "c4 c4. c4.. c4... c1..")))))

(deftest a-named-articulation-works-like-its-shorthand
  (is (= [5 5 10 -20]
         (map :dynamic (wrapped-tokens "c4\\accent c4-> c4\\marcato c4\\ghost")))))

(deftest a-modifier-is-a-per-note-override
  (testing "canonical keys, values read as !name:value reads them"
    (is (= [{:volume 90 :instrument 40} {:volume 60} {:panning -1.0 :Tempo 60} {:durScale 1/2}]
           (map :overrides (wrapped-tokens "c4\\vol:90\\i:40 d4\\vol:mf e4\\pan:-1.0\\tempo:60 f4\\durScale:1/2")))))
  (testing "chords and chord symbols take them too; a plain note has none"
    (is (= [{:volume 80} nil] (map :overrides (wrapped-tokens "<c e g>4\\vol:80 c4"))))
    (is (= {:volume 70} (:overrides (first-wrapped-token "C4:maj\\vol:70")))))
  (testing "an override is not an ornament/tremolo modifier"
    (is (= [["ornament" "trill"]] (:modifiers (first-wrapped-token "c4\\trill\\vol:20"))))))

(deftest a-glued-dynamic-is-the-notes-own-volume
  (testing "c4\\f is a volume override, like c4\\vol:70, not an ornament-style modifier"
    (let [t (first-wrapped-token "c4\\f")]
      (is (= {:volume 70} (:overrides t)))
      (is (empty? (:modifiers t)))))
  (testing "on a chord too"
    (is (= {:volume 60} (:overrides (first-wrapped-token "<c e g>4\\mf")))))
  (testing "it holds for that note only: the context's volume doesn't move"
    (let [seq-c (first-token "[c4 d4\\f e4]")
          ctx   (:context seq-c)
          [c d e] (:children seq-c)]
      (is (= [nil {:volume 70} nil] (map :overrides [c d e])))
      (is (= 0.8 (c/ctx-value-chain [ctx root-ctx] "volume" 0.5)) "still the default at e4"))))

(deftest a-note-cannot-carry-a-hairpin
  (doseq [text ["[c4\\<]" "[c4\\>]" "[c4\\mf\\<]" "[c4\\mf<]" "[<c e g>4\\ff>]"]]
    (is (thrown? clojure.lang.ExceptionInfo (v/read-domain text)) text)))

(deftest a-crescendo-is-an-instruction
  (testing "!vol:mf< ... !vol:ff> ramps the context between the two levels"
    (let [seq-c (first-token "[c4 !vol:mf< d4 e4 !vol:ff> f4 g4]")
          ctx   (:context seq-c)]
      (is (= 60 (c/ctx-value-chain [ctx root-ctx] "volume" 0.25)) "mf = 60 at d4's onset")
      (is (= 70.0 (c/ctx-value-chain [ctx root-ctx] "volume" 0.5)) "midway: a real interpolated crescendo")
      (is (= 80 (c/ctx-value-chain [ctx root-ctx] "volume" 0.75)) "ff = 80 at f4's onset")))
  (testing "a bare !vol< starts from the ambient volume"
    (let [seq-c (first-token "[c4 !vol< d4 e4]")
          ctx   (:context seq-c)]
      (is (= 50 (c/ctx-value-chain [ctx root-ctx] "volume" 0.25))))))

(deftest a-glued-dynamic-stays-on-its-note-inside-transient-commands
  (testing "reverse"
    (let [seq-c (first-token "[retrograde [ c4\\f d4 e4 ] d4]")
          ctx   (:context seq-c)]
      (is (= [nil nil {:volume 70} nil] (map :overrides (:children seq-c))) "c4 keeps it, now third")
      (is (= 0.8 (c/ctx-value-chain [ctx root-ctx] "volume" 100.0)) "the context is untouched")))
  (testing "a grace note"
    (let [seq-c (first-token "[grace c8\\f d4 d4]")]
      (is (= {:volume 70} (:overrides (first (:children seq-c))))))))

;; ── Octave inheritance ──────────────────────────────────────

(deftest an-absolute-letter-without-an-octave-keeps-the-one-before
  (are [text pitches] (= pitches (mapv :pitches (wrapped-tokens text)))
    "C5/4 D E"           [[72] [74] [76]]
    "C5 B"               [[72] [83]]
    "C2/4 G B&"          [[36] [43] [46]]
    "<C5 E G>4 <F A C>"  [[72 76 79] [77 81 72]]
    "C2/1:7 | F:7"       [[36 40 43 46] nil [41 45 48 51]]
    "c' d F"             [[72] [74] [77]]
    "C D"                [[60] [62]]
    "C5/1:7 | F:7"       [[72 76 79 82] nil [77 81 84 87]]))

(deftest a-value-with-its-timed-ramp-is-one-instruction
  (let [at (fn [text t] (c/ctx-value-chain [(:context (first-token text)) root-ctx] "volume" t))]
    (testing "!vol:45<4:85: 45 at the start, a ramp over four whole notes, 85 held after"
      (is (= [45 65 85 85] (map #(at "[!vol:45<4:85 c4]" %) [0 2 4 9]))))
    (testing "its time stands right after the value: 45 at two, ramping from there"
      (is (= [0.8 45 50 55 65 65] (map #(at "[!vol:45@2<4:65 c4]" %) [0 2 3 4 6 9]))
          "before its time the context says nothing of it, the root's volume is read")
      (is (= 85 (at "[!vol:45@2<14/4:85 c4]" 11/2)) "the ramp ends at 2 + 14/4"))
    (testing "a dynamic mark starts it, a curve letter shapes it"
      (is (= [60 80] (map #(at "[!vol:mf<4:ff c4]" %) [0 4])))
      (is (= 60 (at "[!vol:mf<s:4:ff c4]" 0))))
    (testing "the same as a bare mark and the point it ramps to"
      (is (= (map #(at "[!vol:45@2< !vol:65@6 c4]" %) [2 3 4 6])
             (map #(at "[!vol:45@2<4:65 c4]" %) [2 3 4 6]))))
    (testing "a start that is not a number or a dynamic mark is refused"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"a ramp starts from a number or a dynamic mark"
                            (first-token "[!tempo:4=120<4:90 c4]"))))))

(deftest a-bare-mark-takes-its-time-before-it-and-only-so
  (let [at (fn [text t] (c/ctx-value-chain [(:context (first-token text)) root-ctx] "volume" t))]
    (is (= [50 70 90] (map #(at "[!vol:50@2< !vol:90@4 c4]" %) [2 3 4])))
    (is (thrown? Exception (first-token "[!vol:50<@2 !vol:90@4 c4]")) "mark then time is not a form")))

(deftest edge-cases-of-a-value-with-its-timed-ramp
  (let [at (fn [text k t] (c/ctx-value-chain [(:context (first-token text)) root-ctx] k t))]
    (testing "negative and float values, a falling ramp, a product for the time and the length"
      (is (= [-1.0 0.0 1.0] (map #(at "[!pan:-1.0<4:1.0 c4]" "panning" %) [0 2 4])))
      (is (= [0.5 -0.25 -1.0] (map #(at "[!pan:0.5<4:-1.0 c4]" "panning" %) [0 2 4]) ) "a float target below zero")
      (is (= [45 90] (map #(at "[!vol:45@2*2<2*2:90 c4]" "volume" %) [4 8])) "@2*2 is 4, <2*2 is 4"))
    (testing "two ramps in a row, and one that starts inside another"
      (is (= [45 90 45] (map #(at "[!vol:45<4:90 !vol:90@4<4:45 c4]" "volume" %) [0 4 8])))
      (is (= 20 (at "[!vol:45<4:90 !vol:20@2<2:30 c4]" "volume" 2)) "the second ramp's start replaces the first's point at 2"))
    (testing "refused: no length, a length divided by 0, a start that is a name but no dynamic mark"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"a ramp needs a length above 0" (first-token "[!vol:45<0:90 c4]")))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"nothing divides by 0" (first-token "[!vol:45<1/0:90 c4]")))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"nothing divides by 0" (first-token "[!vol:45@1/0 c4]")))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"not from violin" (first-token "[!instrument:violin<4:90 c4]"))))
    (testing "refused by the grammar: a space before the time or the mark, a time after the target, a note's own override"
      (doseq [t ["[!vol:45 @2<4:90 c4]" "[!vol:45@2 <4:90 c4]" "[!vol:45<4:90@2 c4]" "[!vol:45<4: c4]" "[!vol:45<:90 c4]" "[!key:D.major@2< c4]" "[!key:D.major<4:90 c4]" "[c4\\vol:45<4:90]"]]
        (is (thrown? Exception (first-token t)) t)))))
