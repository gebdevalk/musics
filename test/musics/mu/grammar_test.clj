(ns ^:parsing musics.mu.grammar-test
  "mu's grammar: leaves win, musical literals are musics text, mu's own
   items (words, names, locals, quotations, definitions), and telling an
   unfinished input from a wrong one."
  (:require [clojure.test :refer [deftest is testing]]
            [musics.mu.grammar :as g]))

(defn- items [text]
  (let [r (g/parse text)]
    (is (not (g/failure? r)) (str "parses: " (pr-str text)))
    (vec (rest r))))

(defn- tags [text] (mapv first (items text)))

(deftest leaves-win
  (testing "a bare pitch, rest or drum letter is a leaf"
    (is (= [:Note] (tags "a")))
    (is (= [:Note :Note :Note] (tags "c4 d e")))
    (is (= [:Note] (tags "C5/8")))
    (is (= [:Note] (tags "cn")) "C natural, not a word")
    (is (= [:Chord] (tags "<a c e>4")))
    (is (= [:Rest] (tags "r4")))
    (is (= [:MultiRest] (tags "R")))
    (is (= [:MultiRest] (tags "R*4")))
    (is (= [:MultiRest] (tags "R1*4")))
    (is (= [[:Word "R!"] [:Word "R@"]] (items "R! R@")) "R! and R@ are words, not rests")
    (is (= [[:Retrograde]] (items "[R]")) "exactly [R] is the retrograde")
    (is (= [:Sequence :Sequence :Sequence] (tags "[ R ] [R1] [R*2]")) "a seq with a rest otherwise")
    (is (= [:MultiRest :Word] (mapv first (items "R R!"))) "a rest, then the store word")
    (is (= [:Drum] (tags "x8\\36")))
    (is (= [:Drum] (tags "x")) "x is a drum"))
  (testing "what is no leaf is a word"
    (doseq [w ["dup" "drop" "pick" "par" "rot" "be" "pulses->durations" "note?" "play+" "cresc" "dim" "cls"]]
      (is (= [[:Word [:WordName w]]] (items w)) w))
    (is (= [[:Word [:WordName "tool/cycle"]]] (items "tool/cycle")) "ns/word")
    (is (= [[:Word [:WordName "?empty"]] [:Word [:WordName "mine/?x"]]] (items "?empty mine/?x"))
        "a word may start with ?")
    (is (= [[:Word [:WordName "+volumes"]] [:Word [:WordName "music/+drums"]]] (items "+volumes music/+drums"))
        "or with + and a letter")
    (is (= [[:SignedInt "+5"]] (items "+5")) "+ and a digit stays a number")
    (is (= [[:Word "music/[I]"]] (items "music/[I]")) "ns/symbol word")
    (doseq [w ["->" "->+" "+>" "+|>" "-|>" "-|>+" "%" "?" "~" "[M]" "[I]" "[RI]" "*" "+" "-" "/" "," "." ".s" ".." "<>" "<-" "->" "<<-" "<" ">" ">>" ">>+" ">+" "<<" "1+" "1-" "2dup" "2drop" "-rot" "<=" ">=" "=" "R!" "R@" "!" "@"]]
      (is (= [[:Word w]] (items w)) w))))

(deftest an-empty-line-and-the-measures-word
  (is (= [:Sequence] (tags "[]")) "an empty seq is the Sequence with nothing in it")
  (is (= [:Sequence] (tags "[ ]")))
  (is (g/failure? (g/parse "[c [] d]")) "musics text still needs an element: the empty seq is mu's"))

(deftest key-literals
  (is (= [[:KeyValue "D.major"] [:KeyValue "B&.minor"] [:KeyValue "f#.harmonic-minor"]] (items "D.major B&.minor f#.harmonic-minor")))
  (is (= [:Note] (tags "D")) "without a scale it is the note")
  (is (g/failure? (g/parse "Bb.major")) "b is no flat: write B&"))

(deftest a-group-inside-data-is-a-list
  (is (= [:Data :DataGroup :DataGroup :DataGroup]
         (mapv #(if (vector? %) (first %) %) (first (items "'[(/8 /4)(/8 /8 /8)(/4 /8)]"))))
      "no space needed between groups")
  (is (= [:Data] (first (items "'[]"))))
  (is (some? (first (items "'[(a b) (c (d e))]"))) "groups nest"))

(deftest groups-in-a-seq-may-touch
  (is (= [:Sequence :Grouping :Grouping :Grouping]
         (mapv #(if (vector? %) (first %) %) (first (items "[(c8 d4)(e8 f g)(a)]"))))
      "no space needed between groups")
  (is (= [:Grouping :Grouping]
         (into [] (comp (filter vector?) (map first)) (rest (first (items "[(c8 d4) (e8 f g)]")))))
      "a space is still fine")
  (is (g/failure? (g/parse "[c4(d e)]")) "only after a group: a note's ( is its slur"))

(deftest literals-are-musics-text
  (is (= [:Sequence] (tags "[c4 d e]")))
  (is (= [:Parallel] (tags "{[c d] [e f]}")))
  (is (= [:Context] (tags "^{ !ff !tempo:120 }")))
  (is (= [:Data] (tags "'[60 64 67]")))
  (is (= :transpose (ffirst (rest (first (items "[transpose c d [ c d e ] f]")))))
      "the text command inside a literal")
  (is (= :Dynamic (-> (items "[c4\\f d]") first second last first))
      "a glued dynamic inside a literal"))

(deftest a-set-of-pitch-classes
  (is (= [[:PcSet [:PcClasses [:PcNums "047"]]]] (items "$[047]")))
  (is (= [[:PcSet [:PcPrime [:PcNums "037"]]]] (items "$(037)")))
  (is (= [[:PcSet [:PcVector [:PcNums "001110"]]]] (items "$<001110>")))
  (is (= [[:PcSet [:PcVector [:PcNums "12 12 12 12 12 6"]]]] (items "$<12 12 12 12 12 6>")) "apart, above 11")
  (is (= [[:PcSet [:PcClasses [:PcNums "047TE"]]]] (items "$[047TE]")) "T is 10, E is 11")
  (is (= [[:PcSet [:PcClasses]]] (items "$[]")) "none")
  (is (= [[:PcSet [:PcClasses [:PcNums "047"]]]] (items "$[ 047 ]")) "spaces inside")
  (testing "nothing else changes"
    (is (= [[:Local "a"]] (items "$a")) "$ and a name is a local")
    (is (= [[:Lines "47"]] (items "[47]")) "[n] is still the word that makes a seq of the top n")
    (is (= [:Sequence] (tags "[c e g]")))
    (is (= [[:Quotation [:PcSet [:PcClasses [:PcNums "047"]]] [:Word [:WordName "count"]]]] (items "'( $[047] count )")) "inside a quotation too"))
  (is (g/failure? (g/parse "[$[047] c]")) "mu's, not musics text's: a seq holds no set"))

(deftest mu-items
  (is (= [[:SignedInt "7"] [:SignedRatio "1/4"] [:SignedFloat "0.5"] [:SignedInt "-12"] [:StringLit "t"]]
         (items "7 1/4 0.5 -12 \"t\"")))
  (is (= [[:IdName "motif"] [:Word "R!"]] (items ":motif R!")) "a repo name, then the store word")
  (is (= [[:Local "a"]] (items "$a")))
  (is (= [[:Quotation [:Word [:WordName "dup"]] [:SignedInt "12"] [:Word "+"]]]
         (items "'( dup 12 + )")))
  (is (= [[:QuotedName [:WordName "play+"]] [:QuotedName "+"] [:QuotedName "music/[I]"] [:QuotedName [:WordName "reverse"]]]
         (items "'play+ '+ 'music/[I] 'reverse"))
      "any word name can be quoted")
  (is (= [[:QuotedName [:VarName "shift"]] [:VarRef [:VarName "shift"]]] (items "'shift \\shift"))
      "a name held, and the value bound to it")
  (is (= [[:LooseInstruction [:BangConst [:Name "mf"]]]] (items "!mf"))
      "parsed, so it can be refused with a clear message"))

(deftest definitions
  (is (= [[:Definition [:WordName "octaved"] [:StackEffect [:EffectIn "$x"] [:EffectOut "p"]]
           [:Mark "|"] [:Local "x"] [:Local "x"] [:SignedInt "12"] [:Word "+"] [:Word [:WordName "par"]]]]
         (items ": octaved ( $x -- p ) | $x $x 12 + par ;")))
  (is (= [:Definition [:WordName "canon"] [:StackEffect [:EffectIn "$a" "$s"] [:EffectOut "p"]]
          [:Mark "|"] [:Local "a"] [:Local "a"] [:Local "s"] [:Word "+"] [:Word [:WordName "par"]]]
         (first (items ": canon ( $a $s -- p ) | $a $a $s + par ;")))
      "a stack effect marks the locals with $, leaf letters included")
  (is (= [:StackEffect [:EffectIn "ns..."] [:EffectOut "l" "more..."]]
         (nth (first (items ": f ( ns... -- l more... ) ;")) 2))
      "... after a name is any number of them, in ascii or as …"))

(deftest unfinished-or-wrong
  (doseq [t ["[c d" "'( dup" ": x dup" "{[c d]" "^{ !ff" "\"open"]]
    (is (g/incomplete? t) (str "unfinished: " (pr-str t))))
  (doseq [t ["[c d ]]" "c4 ) d" "dup ;"]]
    (is (and (g/failure? (g/parse t)) (not (g/incomplete? t))) (str "wrong: " (pr-str t))))
  (is (not (g/incomplete? "[c d e]")) "complete"))

(deftest a-word-may-be-written-with-a-dotted-namespace
  (is (= [[:Word [:WordName "r.p/euclid"]]] (items "r.p/euclid")))
  (is (= [[:Word [:WordName "a.b.c/f"]]] (items "a.b.c/f")))
  (testing "a dot that is not followed by a name and a slash is what it was"
    (is (= :KeyValue (ffirst (items "D.major"))))
    (is (= [:SignedFloat "0.5"] (first (items "0.5"))))
    (is (= :Note (ffirst (items "c4."))) "a dotted note")
    (is (= :Note (ffirst (items "C4/8"))) "an absolute note with a duration")))

(deftest a-voice-may-be-named-with-dots-for-the-group-it-is-in
  (is (= [[:IdName "drums.kick"]] (items ":drums.kick")))
  (is (= [[:IdName "drums.kick" "steps"]] (items ":drums.kick/steps")))
  (is (= [[:IdName "a.b.c" "x"]] (items ":a.b.c/x")))
  (is (= [[:IdName "bass"]] (items ":bass")) "a plain name is as it was")
  (is (= [[:IdName "bass" "steps"]] (items ":bass/steps"))))

(deftest every-guarded-first-character-still-parses
  ;; Element, Part, Leaf and NoteSuffix start with a first-character lookahead
  ;; (musics.ebnf); one form for each character a guard lets through.
  (doseq [text ["[ c4 d e16~ r4 r x8 R1*2 R ]"                      ; leaves
                "[ <c e g>4 <c e g> c:m7 F3/1:7 60.5 ]"              ; chord, chord symbol, midi note
                "[ c4\\staccato c4-. c4\\trill c4\\f c4\\vol:70 c4:32 c4( d4) c4\\swell c4\\gliss ]" ; suffixes
                "[ (c4 d) (e f) ]"                                    ; grouping
                "[ a: c4 { [ b: c4 ] } ^{ !mf } '[1 2] S[ 1 2 ] X{ k x.x. } ]" ; composites
                "[ !mf !tempo:90 !key:D.major partial 8 c4 ]"        ; instructions
                "[ transpose 2 [ c d ] retrograde [ c d ] 3:2[ c8 d e ] shuffle [ c d ] rotate 1 [ c d ] choose [ c d ] alternate [ c d ] repeat 2 [ c d ] grace c8 d4 ]"
                "[ c4 d $ DS DC Fine Coda ./. ]"                      ; jumps
                "'m [ c4 d ] := [ x: \\m :x ]"                       ; varref, reference
                "[ c4 | d4 || e4 | | f4 ]"]]                          ; bar lines as separators
    (is (not (g/failure? (g/parse text))) text)))
