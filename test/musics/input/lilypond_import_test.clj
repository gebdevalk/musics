(ns ^:parsing musics.input.lilypond-import-test
  "Regression coverage for a real bug: peel-suffix/convert-note-chunk used
   to glue each trailing note-suffix onto whatever token had been emitted
   *last*, and to convert Dynamic/Hairpin/SlurMark into a separate `!name`
   Instruction token placed *after* the note. Both together meant a) a tie
   written before another suffix in the LilyPond source (or a suffix
   written after a dynamic) could come out in an order our own grammar
   doesn't accept back, and b) even when it did parse, the converted
   dynamic/hairpin took effect starting at the *next* note instead of the
   note it was glued to in the source -- since a standalone Instruction's
   context point lands wherever the walker's structural clock reads when
   it's walked, not at the onset of whatever note it was textually next
   to. See CLAUDE.md's \"Comments and variables\"-adjacent design notes and
   peel-suffix's own docstring for the full story."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [instaparse.core :as insta]
            [musics.input.lilypond-import :as li]
            [musics.mu.grammar :as g] [musics.mu.value :as v]
            [musics.domain.context :as c]
            [musics.events :as ev]
            [musics.mu.store :as store]
            [musics.repo :as repo]
            [musics.test-support :refer [with-fresh-session]]))

;; ── Helpers ─────────────────────────────────────────────────

(defn- parses? [mus-text]
  (not (insta/failure? (g/parse mus-text))))

(defn- root-sequence
  "Parse+walk mus-text (already run through ly-text->mus-text, so :ROOT's
   only child is the one outer wrapping Sequence every converted piece
   sits inside, whose own first child is the bare !acc:explicit
   instruction ly-text->mus-text writes directly into it -- an ordinary
   Instruction's own :assignment record, same as any other) and return
   the actual top-level piece -- the wrapper's SECOND child, right after
   that assignment."
  [mus-text]
  (let [{:keys [tree root-id]} (v/read-domain mus-text)
        root       (get tree root-id)
        [wrap-id]  (:children root)
        wrapper    (get tree wrap-id)
        [_ seq-id] (:children wrapper)]
    (get tree seq-id)))

(def ^:private root-ctx (c/context-root {"Tempo" 120 "volume" 0.8 "timbre" 42}))

;; ── convert-note-chunk: suffixes reassemble correctly ────────

(deftest tie-and-dynamic-order-are-interchangeable
  (testing "d2.\\p~ (dynamic then tie) and d2.~\\p (tie then dynamic) mean the
            same thing in LilyPond -- both must convert to the identical,
            grammar-valid glued Note text, not a separate !p Instruction"
    ;; relative?=false is only about the SOURCE's own spelling convention
    ;; now -- guideline #7 ("favour relative over absolute but stay true
    ;; to the source", musics-DSL's own CLAUDE.md) means convert-note-
    ;; chunk always EMITS relative (lowercase) pitch text regardless,
    ;; respelling an absolute-source pitch to land on the identical MIDI
    ;; value (verified live: C3/ and c, both resolve to MIDI 48) -- see
    ;; respell-relative's own docstring. "d,"/"c,"/"e," below are exactly
    ;; the relative respelling of a bare (no ticks) absolute d/c/e --
    ;; there's nothing d/c/e-specific about needing one comma, it falls
    ;; out of respell-relative the same way for any bare absolute letter
    ;; whose octave-3 (LilyPond's own "one octave below middle C" bare
    ;; absolute default) sits an octave below \\relative's own default
    ;; starting reference.
    (is (= ["!p" "d,2.~"] (li/convert-note-chunk "d2.\\p~" false)))
    (is (= ["!p" "d,2.~"] (li/convert-note-chunk "d2.~\\p" false)))))

(deftest suffixes-reassemble-in-grammar-order-regardless-of-source-order
  (testing "Tie always ends up last and Articulation always right after
            Duration, even when LilyPond's source wrote them in a
            different order"
    (is (= ["d,4-.~"] (li/convert-note-chunk "d4~-." false))
        "tie-then-articulation in source -> articulation-then-tie in output")
    (is (= ["c,4->~"] (li/convert-note-chunk "c4->~" false))
        "articulation-then-tie in source stays that way")
    (is (= ["c,4\\trill~"] (li/convert-note-chunk "c4~\\trill" false))
        "tie-then-ornament in source -> ornament-then-tie in output")
    (is (= ["c,4\\trill~"] (li/convert-note-chunk "c4\\trill~" false))
        "ornament-then-tie in source stays that way")))

(deftest dynamics-and-hairpins-become-instructions-before-the-note
  (testing "a LilyPond dynamic holds until the next one, so it is a !mark
            before the note, not musics' note-only \\f"
    (is (= ["!f" "c,4-."] (li/convert-note-chunk "c4\\f-." false)))
    (is (= ["!f" "c,4\\trill"] (li/convert-note-chunk "c4\\f\\trill" false))))
  (testing "a hairpin is a volume ramp, joined to the note's dynamic"
    (is (= ["!vol<" "c,4"] (li/convert-note-chunk "c4\\<" false)))
    (is (= ["!vol>" "c,4"] (li/convert-note-chunk "c4\\>" false)))
    (is (= ["!vol:mf<" "c,4"] (li/convert-note-chunk "c4\\mf\\<" false)))
    (is (= ["c,4"] (li/convert-note-chunk "c4\\!" false)) "the hairpin's end needs nothing")))

(deftest slur-marks-glue-directly-onto-the-note
  (testing "( / ) glue onto the note as our grammar's own SlurMark suffix
            (identical text to LilyPond's), not a separate !( / !) token"
    (is (= ["c,4("] (li/convert-note-chunk "c4(" false)))
    (is (= ["e,4)"] (li/convert-note-chunk "e4)" false)))))

(deftest extended-dynamic-emits-before-the-note-not-after
  (testing "sf/sfz/etc. aren't in our grammar's DynamicMark word list, so
            they still need a standalone !sf Instruction token -- but it
            must be emitted *before* the note text, not after, so its
            context point lands on this note's own onset rather than the
            following note's (see the namespace docstring)"
    (is (= ["!sf" "c,4"] (li/convert-note-chunk "c4\\sf" false)))
    (is (= ["!sf" "c,4~"] (li/convert-note-chunk "c4\\sf~" false)))))

(deftest second-articulation-is-dropped-not-misplaced
  (testing "Our grammar's Articulation slot is singular; LilyPond allows
            stacking (c4-.->). Keep the first, silently drop the rest --
            same as any other unrecognized suffix -- rather than emitting
            invalid text"
    (is (= ["c,4-."] (li/convert-note-chunk "c4-.->" false)))))

;; ── All of the above round-trip through our own grammar ──────

(deftest converted-note-chunks-always-reparse
  (testing "Every note-chunk conversion above produces text our own grammar
            accepts back -- the original failure mode was silent: broken
            text that failed to reparse with no test ever catching it"
    (doseq [ly ["d2.\\p~" "d2.~\\p" "d4~-." "c4->~" "c4~\\trill" "c4\\trill~"
                "c4\\f-." "c4\\f\\trill" "c4\\<" "c4(" "e4)" "c4-.->"
                "c4\\sf" "c4\\sf~" "cis,8.~"]]
      (let [chunk (li/convert-note-chunk ly false)
            mus   (str "[ " (str/join " " chunk) " ]")]
        (is (parses? mus) (str ly " -> " (pr-str chunk) " -> " mus))))))

;; ── Full ly-text->mus-text pipeline: onset timing ─────────────

(deftest ly-import-dynamic-lands-on-its-own-note-not-the-next-one
  (testing "d2.\\p~ and d2.~\\p (dynamic/tie in either order) must both
            convert to a piece where the dynamic is already in effect at
            THIS note's own onset (t=0.0), not only from the tied note
            that follows (t=0.75) -- this is the actual timing bug, not
            just a reparse failure: a converted dynamic used to depend on
            the walker's structural clock at the point it was walked,
            which had already advanced past this note by the time a
            trailing !p token was processed"
    (doseq [ly ["{ d2.\\p~ d2. }" "{ d2.~\\p d2. }"]]
      (let [mus   (li/ly-text->mus-text ly)
            seq-c (root-sequence mus)
            ctx   (:context seq-c)]
        (is (= 40 (c/ctx-value-chain [ctx root-ctx] "volume" 0.0))
            (str ly " -> " (pr-str mus) ": p (40) must already be in effect at t=0.0"))
        (is (= 40 (c/ctx-value-chain [ctx root-ctx] "volume" 0.75))
            (str ly " -> " (pr-str mus) ": still p at the tied note"))))))

(deftest ly-import-plain-glued-dynamic-also-lands-on-its-own-note
  (testing "The same onset-timing fix applies with no tie involved at all --
            c4\\f in isolation must set the volume from c4's own onset"
    (let [mus   (li/ly-text->mus-text "{ c4\\f d4 }")
          seq-c (root-sequence mus)
          ctx   (:context seq-c)]
      (is (= 70 (c/ctx-value-chain [ctx root-ctx] "volume" 0.0))
          "f (70) in effect from c4's own onset, not d4's"))))

(deftest every-volta-ending-is-kept
  (let [out (li/ly-text->mus-text "{ \\repeat volta 3 { a'4 } \\alternative { { c''4 } { e''4 } } }")]
    (is (parses? out) out)
    (is (str/includes? (str/replace out #"\s+" " ") "volta [ [ c' ] [ e ] ]")
        "both endings, one bracket each, as musics groups them")))

(deftest a-tuplet-is-a-group
  (doseq [ly ["{ \\tuplet 3/2 { c'8 d e } f4 }" "{ \\times 2/3 { c'8 d e } f4 }"]]
    (let [out (li/ly-text->mus-text ly)]
      (is (str/includes? (str/replace out #"\s+" " ") "3:2[ ") ly)
      (is (= [1/12 1/12 1/12 1/4] (keep :duration (:children (root-sequence out))))
          (str ly ": three in the time of two, the note after it unscaled")))))

(deftest retrograde-and-inversion-are-row-forms
  (let [flat #(str/replace % #"\s+" " ")
        pitches #(vec (keep (comp first :pitches) (:children (root-sequence %))))]
    (let [out (li/ly-text->mus-text "{ c'2 \\retrograde { d'8 e'4 } f'1 }")]
      (is (str/includes? (flat out) "retrograde [ d8 e4 ]") out)
      (is (= [60 64 62 65] (pitches out)) "backwards, the note after it as written"))
    (let [out (li/ly-text->mus-text "{ \\inversion d' e' { c'4 d' e' } }")]
      (is (str/includes? (flat out) "inversion 6 [") out)
      (is (= [66 64 62] (pitches out)) "around d', then d' to e': 126 - p"))
    (is (= [63 62 60] (pitches (li/ly-text->mus-text "{ \\inversion c' g' \\relative c' { e4 f g } }")))
        "a \\relative body, as LilyPond 2.24 plays it")
    (let [{:keys [tree root-id]} (v/read-domain (li/ly-text->mus-text "\\relative c' { \\inversion c' g' { e4 f g } }"))
          wrapper (get tree (first (:children (get tree root-id))))]
      (is (= [63 62 60] (vec (keep (comp first :pitches) (:children wrapper)))) "in \\relative too"))
    (is (str/includes? (flat (li/ly-text->mus-text "{ \\retrograde \\relative c' { c4 d e } }")) "retrograde [ c d e ]")
        "a \\relative block as the body")))

;; ── what a whole Mass showed (checked against LilyPond's own MIDI) ──

(defn- sounds
  "[[onset pitch] ...] of the notes struck in the conversion of ly."
  [ly]
  (with-fresh-session
    (store/read! (str/replace-first (li/ly-text->mus-text ly) "[\n  !acc:explicit" "[all: !acc:explicit"))
    (let [es (filter #(#{:note :rest} (:kind %)) (ev/events (repo/registry) :all))]
      (vec (for [[prev e] (map vector (cons nil es) es)
                 :when (and (= :note (:kind e)) (not (:tied prev)))]
             [(:onset e) (long (first (:pitches e)))])))))

(deftest a-variable-without-relative-is-absolute
  (is (= [[0 62] [1/4 62] [1/2 67] [3/4 69]]
         (sounds "v = { d'4 d'4 g'4 a'4 } \\score { \\new Staff { \\v } }"))))

(deftest long-values-and-multiplied-rests-keep-their-length
  (is (= [[0 62] [3 64] [5 65] [9 67] [10 69]]
         (sounds "v = { d'\\breve. e'\\breve f'\\longa g'1 a'1 } \\score { \\new Staff { \\v } }")))
  (is (= [[9/2 60]]
         (sounds "v = { R1*3/2 R1 R1*2 c'4 } \\score { \\new Staff { \\v } }"))
      "the length after R1*2 is its own")
  (is (= [[6 60]] (sounds "v = { R1*3 R c'1 } \\score { \\new Staff { \\v } }"))
      "a rest after R1*3 is as long"))

(deftest a-tie-written-apart-from-its-note-holds
  (is (= [[0 62] [2 64]]
         (sounds "v = { d'1 ~ | d'1 | e'1 } \\score { \\new Staff { \\v } }"))))

(deftest the-header-is-a-comment-our-text-reads
  (is (parses? (li/ly-text->mus-text "\\header { title = \"Mass\" } v = { c'1 } \\score { \\new Staff { \\v } }"))))

(deftest a-fermata-holds-a-rest-too
  (is (= "r1*3 r1*3" (re-find #"r1\*3.*r1\*3" (li/ly-text->mus-text "{ R1*3\\fermata c'1 }")))
      "the rest is written again, as long as a note under a fermata plays")
  (is (= 1 (count (re-seq #"r2" (li/ly-text->mus-text "{ r2 c'1 }")))) "a plain rest once"))

(deftest a-variable-s-name-is-its-seq-s-id
  (let [mus (li/ly-text->mus-text "v = { c'1 } \\score { \\new Staff { \\v } }")]
    (is (str/includes? mus "'v\n[ v:\n") "the id beside its bracket")
    (with-fresh-session
      (store/read! mus)
      (is (some? (repo/lookup :v)) "stored under the variable's name"))))
