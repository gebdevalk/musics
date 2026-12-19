(ns ^:repl musics.mu.tools-test
  "mu's first tools: they keep the form (a seq gives a seq), endless
   streams are refused where all of a stream is needed."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [musics.algo.numeric.rng :as rc]
            [musics.input.reader.builder :as builder]
            [musics.domain.context :as c]
            [musics.domain :as d]
            [musics.mu.eval :as e]
            [musics.mu.kernel]
            [musics.mu.library]
            [musics.mu.material :as mt]
            [musics.mu.print :as p]
            [musics.mu.tools]
            [musics.mu.value :as v]
            [musics.repo :as repo]
            [musics.test-support :refer [with-fresh-registries]]))

(defn- fresh
  "A fresh registry with a :ROOT and a mu state with the kernel, tool and
   music words, all in use; mu's state is restored afterwards."
  [t]
  (let [saved @e/state]
    (try
      (with-fresh-registries
        (reset! e/state (assoc (e/fresh-state) :ns (select-keys (:ns saved) ["kernel" "tool" "music"])))
        (repo/commit-node! :ROOT (get (:repo (builder/empty-session)) :ROOT))
        (t))
      (finally (reset! e/state saved)))))

(use-fixtures :each fresh)

(defn- top [input]
  (swap! e/state assoc :stack [])
  (let [r (e/eval-input input)]
    (if (:error r) (:error r) (str/join " " (map p/show (:ok r))))))

(deftest +loop-steps-up-or-down
  (is (= "5 4 3 2 1" (top "0 5 -1 '( i ) +loop")) "a negative step counts down, limit left out")
  (is (= "0 3 6 9" (top "10 0 3 '( i ) +loop")))
  (is (= "" (top "5 0 -1 '( i ) +loop")) "stepping away from the limit runs it no times")
  (is (= "2 1 0" (top "-1 2 -1 '( i ) +loop")))
  (is (re-find #"the step is a whole number but not 0" (top "5 0 0 '( i ) +loop"))))

(deftest loop-runs-a-quotation-for-each-index
  (is (= "0 1 2" (top "3 0 '( i ) loop")) "limit start: from start up to, not including, limit")
  (is (= "2 3 4" (top "5 2 '( i ) loop")))
  (is (= "10" (top "0 5 0 '( i + ) loop")) "the body works on the stack as it is")
  (is (= "" (top "0 0 '( i ) loop")) "a start not below the limit runs it no times")
  (is (= "0 1 2 10 11 12" (top "2 0 '( 3 0 '( i j 10 * + ) loop ) loop")) "j is the index of the loop around")
  (is (= "0 1 10 11 100 101 110 111" (top "2 0 '( 2 0 '( 2 0 '( i j 10 * + k 100 * + ) loop ) loop ) loop")) "k is two loops out")
  (is (re-find #"k: is the index of the loop two around" (top "2 0 '( 2 0 '( k ) loop ) loop")) "two loops have no third index")
  (is (= "7" (top "3 0 '( i ) loop drop drop drop 7")) "nothing of the loop is left running")
  (is (re-find #"i: is the index of a do loop" (top "i")))
  (is (re-find #"j: is the index of the loop around" (top "2 0 '( j ) loop")) "one loop has no outer index")
  (is (re-find #"the body is a quotation" (top "3 0 5 loop")))
  (is (re-find #"needs whole numbers" (top "2.5 0 '( i ) loop"))))

(deftest variable-is-forths-and-binding-is-the-value
  (is (= "5 3" (top "5 variable v v @ 3 v ! v @")) "a variable pushes its place: @ reads, ! stores")
  (is (= "9" (top "5 variable v : w v ; 9 w ! v @"))
      "a second name is a definition: the same place, so there is one value, not two kept equal")
  (is (= "5 6" (top "5 variable left 5 variable right 6 right ! left @ right @")) "two variables are two places")
  (is (re-find #"write the name after it" (top "2 3 variable")))
  (testing "a value for the session is bound with := and written again to change it"
    (is (= "5 7" (top "'five 5 := \\five 'five 7 := \\five")))
    (is (= "15 17" (top "'n 5 := : addn ( x -- y ) \\n + ; 10 addn 'n 7 := 10 addn")) "a word sees the new value"))
  (testing "value is no more, and to writes a local of a word only"
    (is (re-find #"unknown word: value -- it is now written 'name x :=" (top "5 value five")))
    (is (re-find #"to: writes a local of a word.*'name x :=" (top "7 to five")))))

(deftest arrange-pivots-and-sets-each-line
  (let [piece "[{[s1: c d] [a1: e f]} {[s2: g a] [a2: b c]}] "]
    (testing "settings in a [ ] or a quotation, the first into the first line"
      (let [y (top (str piece "[^{ !i:oboe } ^{ !i:cello }] arrange"))]
        (is (re-find #"^\{\[!i:oboe .*\] \[!i:cello .*\]\}$" y) y)
        (doseq [settings ["'( ^{ !i:oboe } ^{ !i:cello } )" "[!i:oboe !i:cello]"
                          "'( !i:oboe !i:cello )" "[!i:oboe ^{ !i:cello }]"]]
          (is (= y (top (str piece settings " arrange"))) settings))
        (is (= y (top (str piece "^^{ !i:oboe | !i:cello } arrange")))))
      (testing "a | between the lines' settings, several in a group"
        (is (= (top (str piece "[^{ !i:oboe !p } ^{ !i:cello }] arrange"))
               (top (str piece "^^{ !i:oboe !p | !i:cello } arrange"))))
        (is (= "^^{ !i:oboe !p | !i:cello }" (top "^^{ !i:oboe !p | !i:cello }")) "shown as written"))))
  (is (re-find #"arrange: 2 lines and 1 settings" (top "[{[c] [e]} {[d] [f]}] [^{ !i:oboe }] arrange")))
  (is (re-find #"arrange: takes the settings as" (top "[{[c] [e]} {[d] [f]}] [c d] arrange"))))

(deftest a-tool-in-a-fresh-session
  (with-fresh-registries
    (is (= "repeat 3 [C4/4 D4]" (top "[c d] 3 times")) "no :ROOT stored yet")))

(deftest qualified-symbol-words
  (swap! e/state assoc :use ["kernel" "tool"])
  (is (= "[C4/4 A#3]" (top "[c d] music/[I]")))
  (is (re-find #"unknown word: \[I\]" (top "[c d] [I]")) "music isn't in use here"))

(deftest tool-is-in-use-by-default
  (is (= ["kernel" "tool" "music" "play" "soundfont" "mine"] (:use (e/fresh-state)))))

(deftest bar-lines-through-the-tools
  (is (= "[C4/4 D4 E4]" (top "( [c d | e] '( ) each )")) "elements are notes: the bar is not one")
  (is (= "repeat 2 [3:1[C4/4 D4] |]" (top "[c d |] 1/3 * 2 times")) "a word that changes each note keeps the seq whole"))

(deftest times-and-repeat
  (is (= "repeat 3 [A3/4 B3]" (top "[a b] 3 times")) "3 times is the text's repeat 3 [a b]")
  (is (= "repeat 2 [C4/4]" (top "c 2 times")) "a note is repeated as a seq")
  (is (re-find #"times: needs 1 or more times" (top "[a b] 0 times")))
  (is (re-find #"unknown word: repeat -- it is now written times" (top "[a b] 3 repeat")) "one word for it")
  (is (= "repeat 3 [A3/4 B3] volta [C4]" (top "[a b] 3 times [c] volta"))
      "volta takes the endings above the repeat")
  (is (= "repeat 3 [A3/4 B3 C4 D4] volta [[C4/2 B3 A3] [A3/4]]"
         (top "[a b c d] 3 times [c2 b a] [a4] volta"))
      "several endings, grouped as LilyPond groups them")
  (testing "it reads back as itself"
    (doseq [t ["[a b] 3 times [c] volta" "[a b c d] 3 times [c2 b a] [a4] volta" "[c d] 2 times [e] [f] volta"]]
      (let [shown (top t)] (is (= shown (top shown)) t))))
  (is (= "repeat 3 [!K:D.major B3/4 C#4] volta [[D4] [F#4]]" (top "[a b] 3 times [c] [e] volta 2 +"))
      "+ reaches into its body and endings")
  (is (= "[E4/4 repeat 2 [B3 A3] C4]" (top "[c repeat 2 [a b] e] retrograde"))
      "an element of a seq, its body backwards")
  (is (re-find #"volta: needs a repeat below" (top "[c] volta")))
  (is (re-find #"volta: has nothing above the repeat" (top "[c] 2 times volta")))
  (is (re-find #"volta: the repeat has its endings already" (top "[c] 2 times [d] volta [e] volta")))
  (is (re-find #"needs 1 or more times" (top "[a b] 0 times"))))

(deftest vary-writes-the-passes-out
  (is (= "[[B3/4 A3] [C4] [B3 A3] [C4]]" (top "[a b] 2 times [c] volta '( retrograde ) vary"))
      "every pass the quotation of the body as written, each followed by its ending")
  (is (= "[[!K:D.major B3/4 C#4] [!K:D.major B3 C#4] [!K:D.major B3 C#4]]" (top "[a b] 3 times '( 2 + ) vary")) "no endings")
  (is (= "[[3:1[A3/4 B3]] [C4] [3:1[A3 B3]] [C4]]" (top "[a b] 2 times [c] volta '( 1/3 * ) vary"))
      "* too: each pass scaled, the endings not")
  (let [shown (top "[a b] 2 times [c] volta '( 1/3 * ) vary")]
    (is (= shown (top shown)) "reads back the same"))
  (let [shown (top "[a4 b c d] 2 times [c2 b a] [a1] volta '( shuffle ) vary")]
    (is (re-find #"\[C4/2 B3 A3\] .* \[A3/1\]\]$" shown) "the first ending, then the last")
    (is (= shown (top shown)) "reads back the same"))
  (is (= "[[C4/4 D4] [C5 D5] [C4/2 D4]]" (top "[c d] 3 times '( ) '( 12 + ) '( 2 * ) vary"))
      "one quotation a pass, in order")
  (is (re-find #"2 quotations for 3 passes" (top "[c d] 3 times '( ) '( 12 + ) vary")))
  (is (re-find #"takes quotations" (top "[c d] 2 times [e] vary")))
  (is (re-find #"must leave one value a pass" (top "[a b] 2 times '( dup ) vary"))))

(deftest repeat-stores-as-parse-stores-it
  (swap! e/state assoc :stack [])
  (let [id (first (:ok (e/eval-input "[a b] 2 times R!")))]
    (is (re-matches #"s\d+" (name id)) "in a seq of its own, as parse wraps a bare repeat")
    (is (= "[repeat 2 [A3/4 B3]]" (top (str id " R@"))))))

(deftest form-tools-keep-the-form
  (is (= "[C4/4 D4]" (top "[c d e f] 2 take")))
  (is (= "[D4/4 E4 F4]" (top "[c d e f] tail")))
  (is (= "[F4/4]" (top "[c d e f] 1 take-last")))
  (is (= "[F4/4 E4 D4 C4]" (top "[c d e f] retrograde")) "retrograde")
  (is (= "[D4/4 E4 C4]" (top "[c d e] 1 rotate")))
  (is (= "[C4/4 D4 C4 D4]" (top "[c d] 2 times 4 take")) "a repeat's elements are what it plays")
  (is (= "'[1 2] 2 times" (top "'[1 2] 2 times")) "data prints as its repeat")
  (is (= "'[1 2 1 2]" (top "'[1 2] 2 times 4 take")) "and is written out")
  (is (= "[C4/4 D4 E4]" (top "[c d] [e] concat")) "succession")
  (is (= "[C4/4 E4 D4 F4]" (top "[c d] [e f] interleave")))
  (is (= "[[C4/4 D4] [E4]]" (top "[c d e] 2 partition")))
  (testing "flatten opens data inside data; mute refuses data, which has no notes"
    (is (= "'[1 2 3]" (top "'[1 '[2 3]] flatten")))
    (is (= "'[1 2 3 4]" (top "'[1 '[2 3] 4] flatten")))
    (is (re-find #"mute: needs music" (top "'[1 2 3] '( 2 > ) mute"))))
  (testing "data stays data: its groups are data too"
    (is (= "'['[1 2] '[3 4]]" (top "'[1 2 3 4] 2 partition")))
    (is (= "'['[1 2 3] '[4 5]]" (top "'[1 2 3 4 5] 2 parts")))
    (is (= "'['[1 2] '[3 4]]" (top "'[1 2 3 4] 2 parts")))
    (is (= "3" (top "'[1 2 3 4] 2 partition 0 @ sum")) "and a group is data to read")
    (is (= "'[]" (top "'[] 1 partition"))))
  (is (= "[C4/4] [D4/4 E4]" (top "[c d e] 1 split-at")))
  (is (= "[C4/4 D4] [E4/4]" (top "[c d e] 2 parts spread")) "parts's parts, spread on the stack")
  (is (= "[!mf C4/4 D4]" (top "[!mf c d e] 2 take")) "leading instructions are kept")
  (is (= 4 (count (re-seq #"[A-G]" (top "[c d e f] shuffle")))) "shuffled, the same four"))

(deftest streams-and-endless
  (is (= "'[0 1 2]" (top "0 3 range")))
  (is (= "'[60 62 64]" (top "60 '[0 2 4] scale")))
  (is (= "'[1 3 5 7]" (top "1 '( 2 + ) iterate 4 take")))
  (is (= "repeat ~ [C4/4 D4]" (top "[c d] cycle")) "cycle on music is the loop, ~")
  (is (= "[C4/4 D4 C4 D4 C4]" (top "[c d] cycle 5 take")) "take from a loop as from a stream")
  (is (= "'[1 2 1 2 1]" (top "'[1 2] cycle 5 take")) "on data, an endless stream")
  (is (= "'[1 2] ~" (top "'[1 2] cycle")) "a loop prints as one")
  (testing "another endless stream prints its start"
    (is (str/ends-with? (top "1 '( 1 + ) iterate") "…]")))
  (testing "where all of a stream is needed, an endless one is refused"
    (is (re-find #"endless -- take some first" (top "'[1 2] cycle retrograde")))
    (is (re-find #"endless" (top "'[1 2] cycle length")))))

(deftest assemble
  (is (= "[C4/4 D4 E4]" (top "( c4 d e )")))
  (is (= "{[C4/4 D4] [E4]}" (top "| [c d] e4 par")) "par makes what lies above the mark side by side")
  (is (= "[G3/4] [C4/4 D4]" (top "[g] ( c d )")) "only what the group holds")
  (is (= "[C4/4 [D4 E4]]" (top "( c ( d e ) )")) "nested groups")
  (is (= "{[C4/4] [D4]}" (top "c d par")) "no mark: the whole stack, as for every word that takes as many as you like")
  (is (= "{[G3/4] [C4] [D4]}" (top "[g] c d par")) "all of it, [g] too")
  (is (= "[G3/4] {[C4/4] [D4]}" (top "[g] | c d par")) "or from the mark")
  (is (= "<G3 C4>4" (top "g c chord")) "chord: the same rule")
  (is (re-find #"^zip: needs 2 or more values" (top "[c d] zip")))
  (is (re-find #"par: has nothing to gather" (top "c | par")))
  (is (re-find #"nothing on the stack to gather" (top "()")))
  (is (re-find #"unknown word: seq -- " (top "| c d seq")) "seq is gone: a group gathers"))

(deftest par-keeps-parts-with-the-same-auto-ids-apart
  (testing "parts read apart each use :s1, :s2 …; side by side they stay different"
    (is (= "{[[C4/4 D4] [E4]] [[F4] [G4 A4]]}" (top "| ( [c d] [e] ) ( [f] [g a] ) par")))
    (is (= "2" (top "| ( [c d] [e] ) ( [f] [g a] ) par length"))))
  (testing "stored, the whole piece and all its parts come back"
    (top "| ( [c d] [e] ) ( [f] [g a] ) par :parTest R!")
    (is (re-matches #"\{parTest: :s\d+ :s\d+\}" (top ":parTest R@")) "two parts, each under an id of its own")
    (is (= "3/4" (top ":parTest R@ duration")))))

(deftest storing-spends-the-auto-ids
  (testing "a context made after a store never gets the id of a stored one"
    (let [ctx "| :duration '[1] :Tempo '[1] 120 * >ctx"]
      (is (= "^{ !Tempo:120 }" (top (str ctx " [c] par :pt R! drop " ctx)))
          "it has an id of its own, so it prints"))))

(deftest a-mark-prints-as-a-bar
  (is (= "1 | 2" (top "1 | 2")))
  (is (= "<A3 C4 E4>4" (top "a c e chord")) "a chord from the whole stack")
  (is (= "[G3/4] <C4 E4>4" (top "[g] | c e chord")) "or from what lies above the mark")
  (is (re-find #"^chord: takes notes .* got \[G3/4\]" (top "[g] c e chord")) "the whole stack must be notes")
  (is (re-find #"^chord: needs notes to put together" (top "chord")))
  (is (= "[C4/4 D4/8 E4/4]" (top "'[/4 /8 /4] '[60 62 64] zip")))
  (is (= "[!pp C4/4 D4]" (top "[c d] ^{ !pp } with"))))

(deftest with-puts-the-settings-in-front
  (is (= "[!ff D4/4 E4 C4]" (top "[c d e] ^{ !ff } with 1 rotate")) "the seq stays a seq of notes")
  (is (= "[!tempo:60 !ff !tempo:90 C4/4 D4 E4]" (top "[!tempo:90 c d e] ^{ !tempo:60 !ff } with")))
  (swap! e/state assoc :stack [])
  (let [x   (first (:ok (e/eval-input "[!tempo:90 c d e] ^{ !tempo:60 !ff } with")))
        ctx (:context (v/node x))]
    (is (= 90 (c/ctx-value-chain [ctx] "Tempo" 0)) "the seq's own setting, after, still wins")
    (is (= 80.0 (double (c/ctx-value-chain [ctx] "volume" 0))) "and the inserted !ff fills what it leaves open"))
  (is (= "[!ff <C4 E4 G4>4]" (top "<c e g>4 ^{ !ff } with")) "a note becomes a seq")
  (is (= "[mel: !ff C4/4 D4]" (top "[mel: c d] ^{ !ff } with")) "a named seq keeps its name")
  (is (= "[!ff {[C4/4 D4] [E4 F4]}]" (top "{[c d] [e f]} ^{ !ff } with")) "a { } is wrapped")
  (is (= "[!ff repeat 2 [C4/4 D4]]" (top "[c d] 2 times ^{ !ff } with")) "a repeat is wrapped"))

(deftest meaning-tools
  (is (= "[!K:D.major D4/4 E4]" (top "[c d] c d transpose")) "by the interval from C to D")
  (is (= "[C4/2 D4]" (top "[c d] 2 *"))))

(deftest a-word-that-returns-its-input-changed-primes-it-in-its-effect
  (let [effect #(:effect (e/lookup @e/state %))]
    (doseq [[w head] [["sort" "( x [q] -- x' )"] ["sputter" "( x -- x' )"] ["rotating" "( x n -- x' )"]
                      ["shuffling" "( x -- x' )"]
                      ["times" "( x n -- x' )"] ["cycle" "( x -- x' )"] ["rotate" "( x n -- x' )"]
                      ["take" "( x n -- x' )"] ["+" "( x n -- x' )"]
                      ;; a new thing from the inputs gets a name of its own
                      ["interleave" "( x1 x2 -- x3 )"] ["partition" "( x n -- l )"]
                      ["zip" "( durations pitches -- m )"]]]
      (is (str/starts-with? (effect w) head) w))
    (doseq [w ["length" "last" "concat" "pitches" "dup"]]
      (is (not (str/includes? (first (str/split (effect w) #"\)\s\s" 2)) "'")) (str w " does not return its input changed")))))

(deftest every-sign-has-a-twin
  (doseq [[sign word input] [["[R]" "retrograde" "[c d e g]"] ["[I]" "inversion" "[c d e g]"]
                             ["[RI]" "retrograde-inversion" "[c d e g]"] ["~" "cycle" "[c d]"]
                             ["%" "rotating" "[c d e] 1"] ["[M]" "mirror" "[c d e g]"]]]
    (is (= (top (str input " " sign)) (top (str input " " word))) word))
  (testing "seq, together and beside are the signs only"
    (doseq [[w in] [["seq" "[c] [d] 2 seq"] ["together" "[c] [d] 2 together"] ["beside" "{[c] [d]} [e] beside"]]]
      (is (re-find (re-pattern (str "unknown word: " w " -- it is now written")) (top in)) w))
    (is (= "{[C4/4] [D4] [E4]}" (top "{[c] [d]} [e] concat")) "concat joins a parallel and a seq"))
  (is (= (top "[c d] :st R! R@") (top "[c d] :st store fetch")) "store, fetch"))

(deftest the-retrograde-plays-backwards
  (is (= "[E4/8 D4 C4~ C4/4]" (top "[c4~ c8 d e] [R]")) "a tie turns round: on the note now before its partner")
  (is (= "[F4/4\\volume:50 E4\\volume:70 D4\\volume:70 C4]" (top "[c !f d !vol< e f !pp] [R]"))
      "what the instructions change is written into the notes, so it sounds backwards")
  (is (= "[!mf D4/4 C4]" (top "[!mf c d] [R]")) "a setting from the start stays one")
  (is (re-find #"jumps can't be played backwards" (top "[c d $ e DC] [R]")))
  (is (= "[F4/4 [E4 D4] C4]" (top "[c [d e] f] [R]")) "a nested seq too")
  (is (= "[A4/4 {[E4 D4] [G4 F4]} C4]" (top "[c {[d e] [f g]} a] [R]")) "a parallel's parts each")
  (is (= "repeat 2 [D4/4 C4]" (top "[c d] 2 times [R]")) "a repeat stays a repeat")
  (is (= "repeat ~ [D4/4 C4]" (top "[c d] ~ [R]")) "a loop too")
  (is (re-find #"volta endings can't be played backwards" (top "[c repeat 2 [d e] volta [f]] [R]"))))

(deftest a-natural-the-key-would-alter-prints-with-n
  (is (= "[!key:D.major Cn4/4 D4]" (top "[!key:D.major cn d]")) "so it reads back natural")
  (is (= "'[61 60 58 56]" (top "[!key:D.major c d e f] [I] pitches")) "the inversion keeps the natural it gives"))

(deftest shuffle-as-it-plays
  (is (= "shuffle [C4/4 D4 E4]" (top "[c d e] ?")) "? on music: shuffle [ ], ordered as it plays")
  (is (= "repeat ~ [shuffle [C4/4 D4 E4]]" (top "[c d e] ? ~")) "so a loop shuffles every pass")
  (is (= "shuffle [C4/4 D4 E4]" (top "shuffle [c d e]")) "and it reads back")
  (is (= 3 (count (re-seq #"\d" (top "'[1 2 3] ?")))) "data is shuffled now"))

(deftest choose-as-it-plays
  (is (= "choose [[C4/4 A#3 G#3 F3] [G4 E4 D4 C4]]" (top "[c d e g] '( [I] ) '( [R] ) choosing"))
      "choosing: the quotations make the alternatives, one played each time")
  (is (= "choose [[C4/4 D4] [E4 F4]]" (top "[[c d] [e f]] choosing")) "without them, x's elements")
  (is (= (top "[[c d] [e f]] choosing") (top "[[c d] [e f]] choosing")))
  (is (= "choose [[C4/4 D4] [E4 F4]]" (top "choose [[c d] [e f]]")) "the text's choose reads back")
  (is (re-find #"unknown word: CHS|can't read" (top "CHS [[c d] [e f]]")) "CHS is gone")
  (is (re-find #"nothing to choose from" (top "'[] choosing")))
  (is (= "choose 3,1 [[C4/4 D4] [E4 F4]]" (top "[[c d] [e f]] '[3 1] choosing")) "weights as data on top, one each")
  (is (re-find #"1 weights for 2 alternatives" (top "[[c d] [e f]] '[3] choosing")))
  (is (= "choose 1.5,1 [[C4/4] [D4]]" (top "choose 1.5,1 [[c] [d]]")) "the text's weights read back")
  (is (= "repeat ~ [alternate [[C4/4 A#3 G#3 F3] [G4 E4 D4 C4]]]" (top "[c d e g] '([I]) '([R]) alternating ~"))
      "alternating: the alternatives in turn, one each pass")
  (is (= (top "[[c d] [e f]] alternating") (top "[[c d] [e f]] alternating")))
  (is (= "alternate [[C4/4 D4] [E4 F4]]" (top "alternate [[c d] [e f]]")) "the text's alternate reads back")
  (is (re-find #"unknown word: ALT|can't read" (top "ALT [[c d] [e f]]")) "ALT is gone"))

(deftest the-texts-words
  (is (= "[!K:F.major F4/4 G4]" (top "[c d] 5 transpose")) "transpose by semitones, as transpose 5 [ … ]")
  (is (= "[!K:D.major D4/4 E4]" (top "[c d] c d transpose")) "or by the interval between two notes")
  (is (= "rotate 1 [C4/4 D4 E4]" (top "[c d e] 1 rotating")) "rotating: the text's rotate n [ … ]")
  (is (= "rotate 1 [C4/4 D4 E4]" (top "rotate 1 [c d e]")) "which reads back")
  (is (= (top "[c d e] ?") (top "[c d e] shuffling")) "shuffling is ?")
  (is (= "[F4/4 E4 D4 C4]" (top "[retrograde [ c d e f ]]")) "the text's row forms inside a literal")
  (testing "TRP, SFL and ROT are no more: not words, not the text's commands"
    (is (re-find #"unknown word: TRP -- it is now written transpose" (top "[c d] 5 TRP")))
    (is (re-find #"unknown word: ROT -- it is now written rotate" (top "[c d e] 1 ROT")))
    (is (re-find #"unknown word: SFL -- it is now written shuffle" (top "[c d] SFL")))
    (is (re-find #"can't read" (top "[TRP 5 ( c d )]")))
    (is (re-find #"can't read" (top "[SFL [c d]]")))
    (is (= "[F4/4 G4]" (top "[transpose 5 [ c d ]]")) "the long names do it")))

(deftest errors-say-what-is-wrong-and-where
  (testing "a count is 0 or more"
    (is (re-find #"^take: needs a count \(a whole number, 0 or more\) on top, got -1" (top "[c d e] -1 take")))
    (is (re-find #"^head: needs a seq, a list or a stream, got -1" (top "[c d e] -1 head")) "head takes no count: n take is the first n"))
  (testing "[n] and {n} take music, and say how numbers gather"
    (is (re-find #"^\[2\]: takes music \(notes, seqs, parallels\), got 1 -- numbers gather into a list with \( 1 2 \)" (top "1 2 [2]")))
    (is (re-find #"^\{2\}: takes music .* got 1 " (top "1 2 {2}")))
    (is (= "'[1 2]" (top "( 1 2 )")) "and they do"))
  (testing "with says every form it takes"
    (is (re-find #"^with: needs an instruction \(!tempo:89\), a context \^\{ … \} or a key \(D.major\) on top"
                 (top "[c d e] 70 with"))))
  (testing "an error is named by the word once"
    (is (re-find #"^insert: needs a seq, a list or a stream, got 1" (top "[c d e] 1 2 3 insert")) "a bare message gets the word")
    (is (re-find #"^insert: needs a whole number from 0" (top "[c d e] :a 1 insert")) "not insert: insert:")
    (is (re-find #"^nth: needs a whole number from 0" (top "[c d e] -1 @")) "a message naming another word is left as it is")))

(deftest head-and-tail
  (is (= "C4/4" (top "[c d e f] head")) "without a count, the first element")
  (is (re-find #"^head: needs a seq, a list or a stream, got 1" (top "[c d e f] 1 head")) "no count: 1 take is the first one as a seq")
  (is (re-find #"unknown word: first -- it is now written head" (top "[c d] first")) "first is head")
  (is (= "[D4/4 E4 F4]" (top "[c d e f] tail")) "and the rest")
  (is (= "[C4/4 D4]" (top "[c d e f] 2 take")) "the first n is take")
  (is (= "1" (top "'[1 2 3] head")) "numbers: the data is on top, no count")
  (is (= "'[2 3]" (top "'[1 2 3] tail"))))

(deftest row-forms
  (is (= "[G4/4 E4 D4 C4]" (top "[c4 d e g] [R]")) "the retrograde")
  (is (= "[r1]" (top "[ R ]")) "[ R ] is a rest")
  (is (= "[F#4/4 E4 D4 B3]" (top "[c4 d e g] [M]")) "[M]: around the mean pitch (63)")
  (is (= "[F#4/4 E4 D4 B3]" (top "[c4 d e g] mirror")))
  (is (= "[C4/4 A#3 G#3 F3]" (top "[c4 d e g] inversion")) "inversion is [I]")
  (is (= "[C4/4 A#3 G#3 F3]" (top "[c4 d e g] [I]")) "[I]: around the first note, which stays")
  (is (= "[!K:F.major F4/4 E&4 D&4 B&3]" (top "[c4 d e g] [I] 5 +")) "I5")
  (is (= "[F3/4 G#3 A#3 C4]" (top "[c4 d e g] [RI]")) "inverted around the first note, then backwards")
  (is (= "[C4/4 <G#3 F3> r A#3]" (top "[c4 <e g> r d] [I]")) "chords mirror, rests stay"))

(deftest bracketed-symbols-act-on-the-whole
  (is (= "[[C4/4 D4] [E4 F4]]" (top "[c d e f] 2 parts")) "parts splits into n parts")
  (is (= "[[C4/4 D4] [E4]]" (top "[c d e] 2 parts")) "the longer part first")
  (is (re-find #"can't split 2 elements into 3 parts" (top "[c d] 3 parts")))
  (is (= "[C4/4 D4 E4 F4]" (top "[c d] [e f] concat")) "concat joins two seqs")
  (is (= "rotate 1 [C4/4 D4 E4 F4]" (top "[c d e f] 1 %")) "% rotates as it plays, like ? shuffles")
  (is (= "[D4/4 E4 F4 C4]" (top "[c d e f] 1 rotate")) "rotate does it now")
  (is (= "'[2 3 1]" (top "'[1 2 3] 1 %")) "data has no playing: rotated now")
  (is (= #{"C4" "D4" "E4" "F4"} (set (re-seq #"[A-G]\d" (top "[c d e f] ?")))) "? reorders, keeping every note"))

(deftest loop-and-together
  (is (= "repeat ~ [C4/4 D4]" (top "[c d] ~")) "~ is an endless repeat")
  (let [shown (top "[c d] ~")] (is (= shown (top shown)) "it reads back as itself"))
  (is (re-find #"no endings" (top "[c d] ~ [e] volta")))
  (is (re-find #"can't be written out" (top "[c d] ~ '( 2 + ) vary")))
  (is (= "{[C4/4 D4] [E4 F4]}" (top "[c d] [e f] {2}")) "{2} puts the top two side by side")
  (is (= "{[C4/4] [E4] [G4]}" (top "[c] [e] [g] {3}")) "{3} the top three")
  (is (= "[C4/4]" (top "[c] [e] [g] {2} drop")) "only the top n")
  (is (re-find #"\{4\}: needs 4" (top "[c] [e] {4}")))
  (is (re-find #"\{1\}: takes 2 or more" (top "[c] {1}")))
  (is (= "[[C4/4 D4] [E4 F4]]" (top "[c d] [e f] [2]")) "[2] the top two, one after another")
  (is (= "[[C4/4] [D4] [E4]]" (top "[c] [d] [e] [3]")))
  (is (re-find #"\[1\]: takes 2 or more" (top "[c] [1]")))
  (is (= "{[C4/4] [D4] [E4] [F4]}" (top "{[c] [d]} {[e] [f]} concat")) "concat joins the parts of two parallels")
  (is (= "{[C4/4 D4] [E4] [F4]}" (top "[c d] {[e] [f]} concat")) "a seq is one part")
  (is (= "{!ff [C4/4] [D4] [E4] [F4]}" (top "{!ff [c] [d]} {[e] [f]} concat")) "the first keeps its settings"))

(deftest repeats-written-out-and-barred
  (is (= "[[C4/4 D4] [E4] [C4 D4] [F4]]" (top "[c4 d] 2 times [e] [f] volta unfold")) "unfold writes the passes out")
  (is (= "[C4/4 D4 E4 D4 E4 F4]" (top "[c4 $ d e DS f] unfold")) "jumps followed")
  (is (= "[C4/4 D4 | C4 D4 | E4]" (top "[c4 d | ./. | e] unfold")) "./. written out")
  (is (re-find #"endless repeat can't be written out" (top "[c d] ~ unfold")))
  (is (= "[C4/4 D4 E4 F4 | G4 A4 B4 C5]" (top "[c4 d e f g a b c] barred")) "barred bars by the meter, 4/4 by default")
  (is (= "[!Meter:3/4 C4/4 D4 E4 | F4 G4 A4]" (top "[!Meter:3/4 c4 d e f g a] barred")) "its own meter")
  (is (= "[C4/2. D4/4~ | D4]" (top "[c2. d2] barred")) "a note across the bar line cut and tied")
  (is (= "[x2.\\38 x4~ | x]" (top "[x2.\\38 x2] barred")) "a drum too: struck once")
  (is (= "[C4/2. D4/4~ | D4/2.]" (top "[c2. d1] barred")) "the rest of it carries on")
  (is (= "[r2. r4 | r2]" (top "[r2. r2.] barred")) "a rest is cut, not tied")
  (is (= "[C4/8 D4 E4 F4 G4 A4 B4 C5 | D5 E5 F5 G5]" (top "[c8 d e f | g a b c d e f g] barred")) "its own bar lines replaced"))

(deftest sounds-goes-through-drums-and-instruments
  (is (= "[x8\\35 x\\36 x\\37]" (top "x8 35 38 range sounds")) "a drum's key")
  (is (= "[x8\\35 x\\36 x\\37]" (top "x8 35 38 .. sounds")) ".. is range")
  (is (= "[C4/4\\instrument:0 C4\\instrument:40]" (top "c4 '[0 40] sounds")) "a note's instrument")
  (is (= "[<C4 E4 G4>2\\instrument:3 <C4 E4 G4>\\instrument:4]" (top "<c e g>2 3 5 range sounds")) "a chord's")
  (is (= "repeat ~ [x4\\36 x\\38]" (top "x4 '[36 38] sounds ~")) "a seq like any other")
  (is (re-find #"sounds: needs a note, chord or drum" (top "r4 '[1 2] sounds")))
  (is (re-find #"sounds: needs whole numbers 0-127" (top "c4 '[128] sounds")))
  (is (re-find #"endless" (top "c4 '[1] cycle sounds"))))

(deftest a-key-is-a-value
  (is (= "D.major" (top "D.major")) "a key literal prints back as written")
  (is (= "B&.minor" (top "b&.minor")) "# sharp, & flat; the tonic's case doesn't matter")
  (is (= "D4/4" (top "D")) "without a scale, D is the note")
  (is (re-find #"D.blah names no key" (top "D.blah")))
  (is (= "[D4/4 E4 F#4 G4 A4 B4 C#5]" (top "D.major scale")) "scale: one octave from the tonic")
  (is (= "'[60 64 67]" (top "60 '[0 4 7] scale")) "scale on numbers as before")
  (is (= "[D4/4 F#4 A4 D5]" (top "'[0 2 4 7] D.major degrees")) "degrees: scale steps from the tonic")
  (is (= "[A3/4 B3 C#4 D4]" (top "-3 1 .. D.major degrees")) "below the tonic")
  (is (= "D4/4" (top "D.major tonic")))
  (is (= "E.major" (top "D.major 2 +")) "+ moves a key")
  (is (= "G.major" (top "B&.major 3 -")))
  (is (= "A.minor" (top "[!key:A.minor a b c] key")) "a seq's own key")
  (is (= "C.major" (top "[c d e] key")) "else the defaults'")
  (is (= "C.major" (top "c4 key")) "the key a note was written in")
  (is (= "[!K:G.major C4/4 D4 E4 F#4 G4]" (top "[c d e f g] G.major with")) "with plays a seq in a key"))

(deftest every-key-a-tonic-can-name
  (doseq [k ["C#.major" "C&.major" "G#.minor" "D#.minor" "A#.minor"]]
    (is (= k (top k)) k))
  (is (= "[C#4/4 D#4 E#4 F#4 G#4 A#4 B#4]" (top "C#.major scale")) "E# and B#")
  (is (= "G#.minor" (top "A.minor 11 +")) "a key moved takes the spelling with fewer accidentals")
  (is (= "D&.major" (top "C.major 1 +")))
  (is (= "A&.dorian" (top "B&.dorian 2 -")) "a tie keeps the circle's spelling"))

(deftest readers-and-access
  (is (= "70" (top "c4\\f volume")))
  (is (= "nil" (top "c4 volume")) "nil without its own")
  (is (= ":accent" (top "c4-> articulation")))
  (is (= ":ghost" (top "x8\\38\\ghost articulation")) "a drum's, by its dynamic")
  (is (= "40" (top "c4\\i:40 instrument")))
  (is (= "nil" (top "x8\\38 instrument")) "a drum has no instrument")
  (is (= "38" (top "x8\\38 drum")) "its key")
  (is (= "60" (top "c4 pitch")))
  (is (= "'[60 64 67]" (top "<c e g>4 pitch")) "a chord's pitches, lowest first")
  (is (= "nil" (top "r4 pitch")))
  (is (= "3/16" (top "c8. duration")))
  (is (= "90" (top "c4\\vol:90 volume")))
  (is (= "true true true true" (top "c4 note? <c e>4 chord? r4 rest? x drum?")))
  (is (re-find #"pitch: reads one note; for every note of a seq, use pitches" (top "[c d] pitch")))
  (is (re-find #"note\?: reads one note; for every note of a seq, use '\( note\? \) map" (top "[c d] note?")))
  (is (re-find #"pitch: reads a note" (top "5 pitch")))
  (is (= "C4/4 E4/4 D4/4 3" (top "[c d e] head [c d e] last [c d e] 1 nth [c d e] length")))
  (is (re-find #"nth: 5 is past the end" (top "[c d e] 5 nth")))
  (is (= "C4/4" (top "[c d] cycle head")) "head of an endless stream")
  (is (re-find #"endless" (top "[c d] cycle length"))))

(deftest pitches-print-as-written-or-by-key
  (is (= "[B&3/4 C4 E&4 F#4]" (top "[b& c e& f#]")) "as written")
  (is (= "[!key:F.major B&3/4 C4]" (top "[!key:F.major b c]")) "as the key implies")
  (is (= "[B&4/4 C5 D&5 E&5 F5 G&5 A&5]" (top "B&.minor scale")))
  (is (= "[C&4/4 B#3]" (top "[C&4 B#3]")) "the octave is the letter's")
  (is (= "<B&3 D4 F4>4" (top "<b& d f>4")) "a chord's pitches as written")
  (is (= "<G&4 B&4 D&5>2" (top "<e& g b&>2 3 +")) "moved, it keeps to flats")
  (is (= "[!K:D&.major D&4/4 E&4 F4]" (top "[c d e] 1 +")) "moved with its key")
  (is (= "[!K:F.major C4/4 C#4]" (top "[!K:F.major c c#]")) "written as written")
  (is (= "[!K:F.major C4/4 Bn3 A&3]" (top "[!K:F.major c c# e] [I]")) "a flat key spells what lies outside it with flats"))

(deftest selection-by-a-quotation
  (is (= "[C4/4 E4]" (top "[c e g c'] '( pitch 65 < ) filter")))
  (is (= "[G4/4 C6]" (top "[c e g c'] '( pitch 65 < ) remove")) "the later notes move earlier")
  (is (= "[C4/4 E4]" (top "[c e | g c'] '( pitch 65 < ) filter")) "a bar line is no element: a selection has none")
  (is (= "[C4/4 E4]" (top "[c e g c'] '( pitch 66 < ) take-while")))
  (is (= "[G4/4 C6]" (top "[c e g c'] '( pitch 66 < ) drop-while")))
  (is (= "'[3 4]" (top "'[1 2 3 4] '( 2 > ) filter")) "numbers too")
  (is (re-find #"one value" (top "[c e] '( dup ) filter")))
  (is (re-find #"quotation" (top "[c e] 3 filter"))))

(deftest mute-keeps-the-rhythm
  (is (= "[C4/4 E4 r r]" (top "[c e g c'] '( pitch 65 > ) mute")))
  (is (= "[C4/8 r4 r8]" (top "[c8 e4 r8] '( pitch 62 > ) mute")) "a rest stays a rest, untested")
  (is (= "[[C4/4 r] r]" (top "[[c e] g] '( pitch 62 > ) mute")) "at any depth"))

(deftest distinct-dedupe-and-chance
  (is (= "[C4/4 E4]" (top "[c c e c e] distinct")))
  (is (= "[C4/4 E4 C4]" (top "[c c e e c] dedupe")))
  (is (= "'[1 2 3]" (top "'[1 2 2 3 1] distinct")))
  (is (= "D4/4" (top "[c d e] '[0 1 0] select")))
  (is (re-find #"as many weights" (top "[c d e] '[1 0] select")))
  (is (= 2 (count (str/split (subs (top "[c d e] 2 choose-n") 1) #" "))))
  (is (= "'[1 1 1]" (top "'[1 1 1] choose-from"))))

(deftest map-each-element
  (is (= "[C5/4 E5 G5]" (top "[c e g] '( 12 + ) map")) "notes give the seq back")
  (is (= "'[60 64 67]" (top "[c e g] '( pitch ) map")) "anything else a stream")
  (is (= "'[10 20]" (top "'[1 2] '( 10 * ) map"))))

(deftest zip-keeps-the-groups-of-its-durations
  (is (= "[( A3/8 B3/4 ) ( C4/8 D4 E4 ) ( F4/4 G4/8 )]"
         (top "'[(/8 /4)(/8 /8 /8)(/4 /8)] '[a b c d e f g] zip"))
      "one note per duration across the groups, the pitches stepping on from one group to the next")
  (is (= "[( A3/8 B3/4 ) ( A3/8 B3 A3 ) ( B3/4 A3/8 )]"
         (top "'[(/8 /4)(/8 /8 /8)(/4 /8)] '[a b] zip"))
      "a short list of pitches cycles through them"))

(deftest a-line-taken-apart-and-zipped-again
  (is (= "'[1/8 1/4 1/8 1/8]" (top "[c8 <e g>4 r8 d] durations")))
  (is (= "'[60 '[64 67] nil 62]" (top "[c8 <e g>4 r8 d] pitches")))
  (is (= "'[nil 90 nil]" (top "[c d\\vol:90 e] volumes")))
  (is (= "'[nil :accent]" (top "[c d->] articulations")))
  (is (= "'[30 nil 90]" (top "[c\\vol:30 r d\\vol:90] volumes")) "a rest's volume is nil, as its pitch")
  (is (= "'[60 nil 62]" (top "[c r d] pitches")) "a rest's pitch is nil, for zip")
  (is (= "'[40 nil]" (top "[c\\i:40 x\\38] instruments")) "a drum has no instrument")
  (is (= "'[nil 38]" (top "[c\\i:40 x\\38] drums")) "its key is a drum's")
  (is (= "[C4/8 <E4 G4>4 r8 D4]" (top "[c8 <e g>4 r8 d] dup durations swap pitches zip")) "x durations x pitches zip is x")
  (is (= "'[60]" (top "c pitches")) "one note: a stream of one"))

(deftest readers-keep-the-repeat
  (is (= "'[60 62 64] ~" (top "[c d e] ~ pitches")) "a loop of the values")
  (is (= "'[60 62] 3 times" (top "[c d] 3 times pitches")) "a repeat of the values")
  (is (= "'[60 62 60 62 60]" (top "[c d] ~ pitches 5 take")) "taken from as a stream")
  (is (= "'[57 60 62 60 62 59]" (top "[a repeat 2 [c d] b] pitches")) "a repeat inside a seq written out")
  (is (re-find #"loop inside a seq" (top "[a repeat ~ [c d]] pitches")))
  (is (= "repeat ~ [C4/8 D4/4 G4/8 A4 C4/4 D4/8 G4 A4/4 C4/8 D4 G4/4 A4/8]"
         (top "[c8 d4 e8] ~ durations [c d g a] ~ pitches zip"))
      "two loops zip into a loop of the notes they take to line up again")
  (is (= "repeat ~ [C4/4 D4 C4 D4 C4 D4]" (top "[c d e] ~ durations [c d] pitches zip"))
      "looping durations give a loop, a finite part cycling in it")
  (is (= "repeat ~ [C4/8 D4/4 C4/8 D4 C4/4 D4/8]" (top "| :duration [c8 d4 | e8] ~ [c d] ~ pitches zip"))
      "a loop of a seq gives its notes, not its bar lines")
  (is (= "repeat ~ [C4/8 D4 G4/4]" (top "| :duration [[c8 d] e4] ~ [c d g] ~ pitches zip")) "nor its nested seqs")
  (is (re-find #"take some first" (top "1 '( 1 + ) iterate dup zip")) "endless, not loops"))

(deftest zip-builds-leaves-from-their-parts
  (testing "the durations set the length, the other parts cycle"
    (is (= "[C4/4 D4/8 C4/4 D4]" (top "'[/4 /8 /4 /4] '[60 62] zip"))))
  (testing "at a rest every part steps on, its value unused"
    (is (= "[C4/4 r E4 F4]" (top "| :duration [c4 r e g] '[60 62 64 65] zip")) "a rest among the durations, a named seq giving them")
    (is (= "[C4/4\\volume:90 r E4\\volume:30]" (top "| '[/4 /4 /4] '[60 nil 64] :volume '[90 60 30] zip")) "a nil pitch"))
  (testing "above a | mark: a :name names a part, a reader's or algo word's stream knows its own"
    (is (= "[C4/4->\\volume:90 D4-. E4->\\volume:30]"
           (top "| '[/4 /4 /4] '[60 62 64] :volume '[90 nil 30] :articulation '[:accent :staccato] zip"))
        "a nil writes nothing")
    (is (= "[C4/8-> D4/4->]" (top "| [c d e] pitches '[/8 /4] '[:accent] zip"))
        "pitches know their part; the untagged take the free ones in order")
    (is (= "[C4/8\\volume:30 D4/4\\volume:90]" (top "| [c8 d4] durations [c\\vol:30 d\\vol:90] volumes [c d] pitches zip")))
    (is (= "[C4/4 D4]" (top "| '[60 62] :durations '[/4 /4] zip")) "a plural name too")
    (is (= "| [C4/4]" (top "| | '[/4] '[60] zip")) "only back to the nearest mark"))
  (testing "every part of a note"
    (is (= "[C4/4\\trill D4:16]" (top "| '[/4 /4] '[60 62] :ornament '[:trill nil] :tremolo '[nil 16] zip")))
    (is (= "[C4/4~ D4]" (top "| '[/4 /4] '[60 62] :tied '[1 nil] zip")))
    (is (= "[C4/4\\ghost D4]" (top "| '[/4 /4] '[60 62] :dynamic '[-20 nil] zip")))
    (is (= "[x8\\36\\volume:90 x\\38\\volume:90]" (top "| '[/8 /8] :drum '[:kick :sna] :volume '[90] zip")) "drums")
    (is (= "[C4/4\\instrument:73 D4\\panning:-1.0]"
           (top "| '[/4 /4] '[60 62] :instrument '[:flute nil] :pan '[nil -1.0] zip")) "overrides by key"))
  (testing "refused"
    (is (re-find #"two streams for one part" (top "| '[/4] :pitch '[60] :pitch '[62] zip")))
    (is (re-find #"no part of a note" (top "| '[/4] '[60] :bogus '[1] zip")))
    (is (re-find #"is not an articulation" (top "| '[/4] '[60] '[60] zip")) "a third untagged stream is the articulations")
    (is (re-find #"weight an articulation gives" (top "| '[/4] '[60] :dynamic '[3] zip")))
    (is (re-find #"not an ornament" (top "| '[/4] '[60] :ornament '[:nope] zip")))
    (is (re-find #"a drum has no ornament" (top "| '[/4] :drum '[:kick] :ornament '[:trill] zip")))
    (is (re-find #"take some first" (top "| [c d] ~ durations 1 '( 1 + ) iterate zip")) "an endless part under looping durations")))

(deftest data-repeats-print-as-repeats
  (is (= "'[60 62] ~" (top "'[60 62] ~")))
  (is (= "'[60 62] 3 times" (top "'[60 62] 3 times")))
  (is (= "6" (top "'[60 62] 3 times length")) "still all of its values")
  (is (= "'[62 60 62]" (top "'[60 62] 2 times tail")) "and still data: a tool rebuilds it as data")
  (is (= "'[60 nil] ~" (top "[c r] ~ pitches")) "a rest's pitch, nil")
  (is (= "'[60 nil] ~" (top "'[60 nil] ~")) "reads back as it prints")
  (is (= "'['[60 64] 62] 2 times" (top "'['[60 64] 62] 2 times")) "a chord's pitches, a list inside data")
  (is (= "true" (top "'[1 2] 2 times '[1 2 1 2] =")) "equal to its values written out")
  (is (re-find #"endless stream never ends" (top "'[1 2] ~ 1 '( 1 + ) iterate =")) "an endless stream no loop is refused"))

(deftest a-chunk-out-changed-and-back
  (is (= "[D4/4 E4]" (top "[c d e f g] 1 3 slice")) "start up to, not including, end")
  (is (= "[C4/4 A4 B4 C5 F4 G4]" (top "[c d e f g] 1 3 [a b c] splice")) "the chunk's length may change")
  (is (= "[C4/4 F4 E4 D4 G4]" (top "[c d e f g] 1 4 '( retrograde ) within")))
  (is (= "[C4/4 D5 E5 F4 G4]" (top "[c d e f g] 1 3 '( 12 + ) within")))
  (is (= "[C4/4 D4 r r G4]" (top "[c d e f g] 2 4 '( '( pitch 0 > ) mute ) within")) "a quotation inside")
  (is (= "[D4/4 C4 E4]" (top "[c d e] 0 2 '( retrograde ) within")) "from the start")
  (is (re-find #"0 <= start < end" (top "[c d e] 1 1 '( retrograde ) within")) "a chunk holds something")
  (is (= "[C4/4 A4 D4 E4]" (top "[c d e] 1 1 [a] splice")) "start = end inserts")
  (is (= "'[1 30 20 4]" (top "'[1 2 3 4] 1 3 '( '( 10 * ) map retrograde ) within")) "numbers too")
  (is (re-find #"0 <= start < end <= 3" (top "[c d e] 2 5 slice")))
  (is (re-find #"one value" (top "[c d e] 0 2 '( dup ) within"))))

(deftest an-element-put-inserted-or-deleted
  (is (= "[C4/4 G4 E4]" (top "[c d e] 1 g !")) "put replaces the element at n")
  (is (= "[C4/4 G4 E4]" (top "[c d e] 1 g put")) "by its name")
  (is (= "D4/4" (top "[c d e] 1 @")) "@ is nth")
  (is (= "[C4/4 [E4 F4]]" (top "[c d] 1 [e f] !")) "the value stays one element, nested")
  (is (= "'[1 9 3]" (top "'[1 2 3] 1 9 !")) "data too")
  (is (= "[C4/4 G4 D4 E4]" (top "[c d e] 1 g insert")) "insert puts it before n")
  (is (= "[C4/4 D4 E4 G4]" (top "[c d e] 3 g insert")) "n = the count appends")
  (is (= "[C4/4 E4]" (top "[c d e] 1 _")) "_ deletes the element at n")
  (is (= "[C4/4 E4]" (top "[c d e] 1 delete")))
  (is (= "[C4/4 F4 G4]" (top "[c d e f g] 1 3 cut")) "cut takes a range out")
  (is (= (top "[c d e f g] 1 3 cut") (top "[c d e f g] 1 3 [] splice")) "= splicing in nothing")
  (is (re-find #"0 <= n < 3" (top "[c d e] 3 _")) "nothing at the count to delete")
  (is (re-find #"0 <= n <= 3" (top "[c d e] 4 g insert")))
  (is (= "[]" (top "[c d e] 0 _ 0 _ 0 _")) "all gone leaves the empty seq"))

(deftest the-empty-line
  (is (= "[]" (top "[]")))
  (is (= "[]" (top "[ ]")) "spaces inside")
  (is (= "0" (top "[] length")))
  (is (= "[C4/4 D4]" (top "[] [c d] concat")) "the start of a joining")
  (is (= "[C4/4 D4]" (top "[c d] [] concat")))
  (is (= "[[C4/2 D4] [E4]]" (top "[c2 d2 e2] measures")) "and its measures")
  (is (re-find #"empty seq loops" (top "[] ~")) "an endless loop of nothing is refused"))

(deftest measures-split-a-line-by-its-meter
  (is (= "[[C4/2 D4] [E4]]" (top "[c2 d2 e2] measures")))
  (is (= "[!Meter:3/4 [C4/2 D4/4~] [D4 E4/2]]" (top "[!Meter:3/4 c2 d2 e2] measures")) "a note across a bar line cut and tied")
  (is (= "[[C4/4 D4 E4 F4] [G4 A4 B4 C5]]" (top "[c4 d e f | g a b C5] measures")) "its own bar lines replaced")
  (is (= "[!pp [C4/2 D4] !ff [E4 F4]]" (top "[!pp c2 d2 !ff e2 f2] measures")) "a setting before a measure goes in front of it")
  (is (= "[[C4/2 D4/4 !ff E4] !ff [F4/1] [G4/2]]" (top "[c2 d4 !ff e4 f1 g2] measures")) "one inside a measure carries on after it")
  (is (= "[[x4\\36 x x x] [x x]]" (top "[x4\\36 x x x x x] measures")) "drums too"))

(deftest a-setting-at-a-bar-line-opens-the-next-bar
  (is (= "[!pp C4/2 D4 | !ff E4 F4]" (top "[!pp c2 d2 !ff e2 f2] barred"))))

(deftest zip-writes-onto-a-line
  (testing "an unnamed seq is written on, each part cycling and stepping once per note"
    (is (= "[C4/4\\volume:90 r E4\\volume:70 F4\\volume:90]" (top "| [c r e f] :volume '[90 50 70] zip")) "a rest's value unused")
    (is (re-find #"a volume is 0..100" (top "| [c d] :volume '[90 120] zip")))
    (is (re-find #"a volume is 0..100" (top "| '[/4] '[60] :volume '[-1] zip")))
    (is (= "[C4/4-> D4-. E4->]" (top "| [c d e] :articulation '[:accent :staccato] zip")))
    (is (= "[C4/4 D4-> E4-.]" (top "[c d-> e-.] dup articulations zip")) "what articulations reads, written back")
    (is (= "[C4/8\\volume:30 r D4\\volume:90 r E4\\volume:50]" (top "[c8\\vol:30 r d\\vol:90 r e\\vol:50] dup volumes zip")) "rests too")
    (is (= "[C4/4\\instrument:40 D4\\instrument:122 E4\\instrument:73]" (top "| [c d e] :instrument '[40 :Sea 73] zip"))
        "programs, names and short names, a keyword beside numbers")
    (is (= "[C4/4\\instrument:122 D4\\instrument:11]" (top "| [c d] :instrument '[:sea :vib] zip")) "short names in lowercase: vib the vibraphone")
    (is (= "[x8\\42 x\\49]" (top "| [x8\\db1 x8\\sna] :drum '[:hhc 49] zip")) "a drum takes a drum's key or short name")
    (is (= "'[:accent :ghost]" (top "| [x8\\db1 x8\\sna] :articulation '[:accent :ghost] zip articulations")) "drums take accents")
    (is (= "repeat ~ [C4/4\\volume:90 D4\\volume:40]" (top "| [c d] ~ :volume '[90 40] ~ zip")) "the seq keeps its form")
    (is (= "[!ff C4/4\\volume:90 | D4\\volume:40]" (top "| [!ff c | d] :volume '[90 40] zip")) "its instructions and bar lines too"))
  (testing "a part given replaces the seq's own"
    (is (= "[C4/8 D4 E4]" (top "| [c d e] :duration '[/8] zip")))
    (is (= "[G4/4 A4 G4]" (top "| [c d e] :pitch '[67 69] zip")))
    (is (= "[C4/4\\volume:20 D4\\volume:20]" (top "| [c\\vol:90 d] :volume '[20] zip")))
    (is (= "[C4/4 r E4]" (top "| [c d e] :duration [c r e] zip")) "a rest's duration makes a rest"))
  (testing "refused"
    (is (re-find #"a drum has no instrument" (top "| [x8\\db1] :instrument '[40] zip")) "the two worlds stay apart")
    (is (re-find #"as-drums" (top "| [c d] :drum '[:kick] zip")) "a note is no drum")
    (is (re-find #"not an articulation" (top "| [c d] :articulation '[:nonsense] zip")))
    (is (re-find #"name each stream's part" (top "[c d] '[90 40] zip")) "an untagged stream onto a seq")
    (is (re-find #"two seqs to write on" (top "[c d] [e f] zip"))))
  (is (= "'[:accent nil]" (top "[c8-> d] '[:kick :sna] as-drums articulations")) "as-drums keeps a note's accent")
  (is (= "[x8\\36 x\\42\\volume:90 r x\\38]" (top "[c8 d\\vol:90 r e] '[:kick :hhc nil :sna] as-drums"))
      "as-drums: notes made drums, keeping length and volume")
  (is (= "'[nil :accent]" (top "'[nil :accent]")) "keywords in data read back as they print"))

(deftest zip-without-what-a-note-needs-gives-a-bundle
  (is (= "'[:pitch '[60 62 64] :volume '[90 70]]" (top "| :pitch '[60 62 64] :volume '[90 70] zip")) "each part as long as it is")
  (is (= "'[:duration '[1/4] :volume '[60]]" (top "| '[/4] :volume '[60] zip")) "durations alone too: rests would drop the volumes")
  (is (= "'[:pitch '[60 62] ~ :volume '[90 80 70]]" (top "| :pitch '[60 62] ~ :volume '[90 80 70] zip")) "a loop stays a loop")
  (is (= "'[:pitch '[60 62] ~]" (top "| :pitch '[60 62] ~ zip")) "loops alone too")
  (is (= "'[:pitch '[1 2 3] :volume '[90 80 70]]" (top "| :pitch 1 '( 1 + ) iterate :volume '[90 80 70] zip"))
      "an endless stream that isn't a loop taken to the longest finite part's length")
  (is (re-find #"an endless part and nothing finite" (top "| :pitch 1 '( 1 + ) iterate zip")))
  (testing "a loop inside data reads back as it prints, and plays as one"
    (is (= "'[:pitch '[60 62] ~ :volume '[90 80 70]]" (top "'[:pitch '[60 62] ~ :volume '[90 80 70]]")))
    (is (= "[C4/4\\volume:90 D4\\volume:80 C4\\volume:70 D4\\volume:90 C4\\volume:80]"
           (top "'[:pitch '[60 62] ~ :volume '[90 80 70]] '[/4 /4 /4 /4 /4] swap zip")))
    (is (= "repeat ~ [C4/8 D4]" (top "'[/8] ~ '[:pitch '[60 62] ~] zip")) "looping durations, a looping column")
    (is (= "'[:pitch '[60 62] ~]" (top "'[:pitch '[60 62] ~] R! R@")) "stored and fetched"))
  (testing "zip takes it again as its parts"
    (is (= "[C4/8\\volume:90 D4/4\\volume:70]" (top "'[/8 /4] | :pitch '[60 62 64] :volume '[90 70] zip zip")))
    (is (= (top "| '[/4 /4 /4 /4 /4 /4] :pitch '[60 62 64] :volume '[90 70] zip")
           (top "| :pitch '[60 62 64] :volume '[90 70] zip '[/4 /4 /4 /4 /4 /4] swap zip"))
        "a bundle zipped later is its parts zipped now: each cycles on its own, a color against a talea")
    (is (= "[C4/4->\\volume:90 D4\\volume:70 E4->\\volume:90]" (top "[c d e] | :volume '[90 70] :articulation '[:accent nil] zip zip")) "onto a seq"))
  (testing "it can't sound"
    (doseq [in ["| :pitch '[60] zip [c d] {2}" "| | :pitch '[60] zip [c d] par" "| :pitch '[60] zip [c d] [2]"]]
      (is (re-find #"can't sound -- it has no durations" (top in)) in))
    (is (re-find #"no pitches or drums" (top "| '[/4] :volume '[60] zip \"x.mid\" render")))))

(def ^:private blues
  "The jazz blues in F, written relative, a repeat with its endings."
  "[blues: !M:4/4 repeat 2 [ F3/1:7 | b&:7 | f:7 | c2:m7 f:7 | b&1:7 | b:d7 | f:7 | d:7 | g:m7 | c:7 ] volta [ [ f,2:7 d:7 | g:m7 c:7 ] [ f,1:7 | f:7 ] ] ]")

(deftest walking-bass-walks-under-the-chords-as-they-play
  (rc/seed! 42)
  (let [bass  (top (str blues " 1 walking-bass"))
        notes (re-seq #"([A-G][&#]?)(\d)(/\d)?" bass)
        bars  (str/split (subs bass (count "[!i:acousticBass ") (dec (count bass))) #" \| ")]
    (is (str/starts-with? bass "[!i:acousticBass F2/4 "))
    (is (str/ends-with? bass "| F2/1]") "the last chord held")
    (is (= 24 (count bars)) "both passes and their endings: 2 x 10 bars, the turnaround, the closing two")
    (is (= 93 (count notes)))
    (is (= ["F" "B&" "F" "C" "B&" "B" "F" "D" "G" "C" "F" "G" "F" "B&" "F" "C" "B&" "B" "F" "D" "G" "C" "F" "F"]
           (map #(second (re-find #"^([A-G][&#]?)" %)) bars))
        "each bar starts on its chord's root"))
  (testing "a new line each time it runs"
    (is (not= (top (str blues " walking-bass")) (top (str blues " walking-bass")))))
  (testing "beside the chords"
    (is (str/starts-with? (top (str blues " dup walking-bass {2}")) "{[blues: !M:4/4 repeat 2 ["))))

(def ^:private pitch-of
  (into {} (for [[l pc] {"C" 0 "D" 2 "E" 4 "F" 5 "G" 7 "A" 9 "B" 11} [a d] {"" 0 "&" -1 "#" 1}] [(str l a) (+ pc d)])))

(defn- bass-notes
  "[pitch-class octave] of each note of a printed bass seq."
  [text]
  (for [[_ n o] (re-seq #"([A-G][&#]?)(\d)" text)] [(mod (pitch-of n) 12) (Integer/parseInt o)]))

(deftest walking-bass-without-a-number-is-an-ostinato
  (rc/seed! 42)
  (let [bass  (top "[F3/1:7 | B&3:7 | C4:7 | F3:7] walking-bass")
        notes (bass-notes bass)
        midi  (fn [[pc o]] (+ pc (* 12 (inc o))))]
    (is (= 16 (count notes)) "four bars of quarters: nothing held")
    (is (not (str/includes? bass "/1")))
    (is (<= 1 (abs (- (midi (first notes)) (midi (last notes)))) 7)
        "the last note leads back into the first, so it loops")))

(deftest walking-bass-with-a-number-walks-that-many-times
  (rc/seed! 42)
  (let [bass  (top "[F3/1:7 | B&3:7 | C4:7 | F3:7] 3 walking-bass")
        bars  (str/split (subs bass (count "[!i:acousticBass ") (dec (count bass))) #" \| ")]
    (is (= 12 (count bars)) "as long as the chords three times")
    (is (str/ends-with? bass "| F2/1]") "the last chord held")
    (is (not= (take 4 bars) (take 4 (drop 4 bars))) "each time walked anew"))
  (is (str/includes? (top "[F3/1:7] 0 walking-bass") "from 1")))

(deftest walking-bass-needs-a-line-of-chords
  (is (str/includes? (top "{[F3/1:7] [C4/1:7]} walking-bass") "not a parallel"))
  (is (str/includes? (top "[F3/1:7 | b&:7] ~ walking-bass") "endless"))
  (is (str/includes? (top "[r1 r] walking-bass") "no chords")))

(deftest find-lists-what-a-name-can-mean
  (is (= " 40  violin                 vln\n 41  viola                  vla\n"
         (with-out-str (top "\"viol\" find-instrument"))))
  (is (= " 49  Crash Cymbal 1       cyc1  crash\n 57  Crash Cymbal 2       cyc2\n"
         (with-out-str (top ":cr find-drum"))))
  (is (= "  0  standard\n 56  sfx\n" (with-out-str (top "\"s\" find-kit"))))
  (is (= 128 (count (str/split-lines (with-out-str (top "\"\" find-instrument"))))) "nothing: all of them")
  (is (= "no instrument is called or starts with \"zz\"\n" (with-out-str (top "\"zz\" find-instrument"))))
  (is (str/includes? (top "3 find-drum") "needs the start of a name")))

(defn- velocities
  "[onset velocity] of each note music x (mu text) plays."
  [x]
  (mapv (juxt :onset :velocity) (filter #(= :note (:kind %)) (mt/events (peek (e/run-text [] x))))))

(deftest a-control-becomes-a-context
  (testing "the steps follow each other by the durations"
    (is (= "^{ !volume:50 !volume:70@1 !volume:90@2 }" (top "| :duration '[1/1 ./. 2/1] :volume '[50 70 90] >ctx")))
    (is (= "^{ !volume:50 !volume:70@1 !volume:90@2 }" (top "| :duration '[1/1] ~ :volume '[50 70 90] >ctx")) "a looping duration: a step a bar")
    (is (= "^{ !Tempo:120 !Tempo:90@1/2 !panning:-1.0 !panning:1.0@1/2 }" (top "| :duration '[1/2] :Tempo '[120 90] :pan '[-1.0 1.0] >ctx")) "several keys")
    (is (= "^{ !Tempo:120 }" (top "| :duration 1/2 :Tempo 120 >ctx")) "a single value is a column of one")
    (is (= "^{ !articulation:1.0 }" (top "| :duration 1 :articulation 1.0 >ctx")) "the articulation of a note, its share of its length, is a key here")
    (is (= (top "| :duration '[1/2] :Tempo '[120] :pan '[-1.0] >ctx") (top "| :duration 1/2 :Tempo 120 :pan -1.0 >ctx")))
    (is (= "^{ !K:D.major !K:G.major@1 }" (top "| :duration '[1/1] :key '[\"D.major\" \"G.major\"] >ctx")) "a key"))
  (testing "the longest finite column sets the length, the shorter ones cycle"
    (is (= "^{ !volume:50 !volume:70@1/4 !volume:50@1/2 }" (top "| :duration '[1/4 1/4 1/4] :volume '[50 70] >ctx")))
    (is (= "^{ !volume:50 !volume:50@1/4 !volume:50@1/2 }" (top "| :duration '[1/4 1/4 1/4] :volume '[50] ~ >ctx")) "a loop taken to it"))
  (testing "a curve glides to the next value"
    (is (= "^{ !volume:50< !volume:90@1 }" (top "| :duration '[1/1 2/1] :volume '[50 90] :curve '[:lin] >ctx")))
    (is (= "^{ !volume:90>s !volume:50@1 }" (top "| :duration '[1/1] :volume '[90 50] :curve '[:smooth :step] >ctx")) "down, smooth"))
  (testing "laid under music by with"
    (is (= [38 38 114 114] (map second (take 4 (velocities "[c4 d e f] | :duration '[1/2] :volume '[30 90] >ctx with")))))
    (is (apply < (map second (take 4 (velocities "[c4 d e f g] | :duration '[1/1 1/1] :volume '[30 90] :curve '[:lin :step] >ctx with"))))
        "a ramp: each note louder"))
  (testing "refused"
    (is (re-find #"every column loops" (top "| :duration '[1/1] ~ :volume '[50] ~ >ctx")))
    (is (re-find #"a part of a note" (top "| :duration '[1/1] :pitch '[60] >ctx")))
    (is (re-find #"needs :duration" (top "| :volume '[50] >ctx")))
    (is (re-find #"needs a context key" (top "| :duration '[1/1] >ctx")))
    (is (re-find #"a curve is step lin" (top "| :duration '[1/1] :volume '[50] :curve '[:wobble] >ctx")))))

(deftest idem-in-data-is-the-value-before
  (is (= "'[1 1 2]" (top "'[1/1 ./. 2/1]")))
  (is (= "'[50 50 50 70]" (top "'[50 ./. ./. 70]")) "again and again")
  (is (re-find #"idem repeats the value before it" (top "'[./. 1]")))
  (is (= "[C4/4 D4 | ./. | E4]" (top "[c d | ./. | e]")) "in a seq still the bar before"))

(deftest a-point-at-a-time
  (let [vel #(map second (take 4 (velocities %)))]
    (is (= [38 38 114 114] (vel "[c4 d e f] ^{ !vol:30 !vol:90@1/2 } with")) "@ counts whole notes from the start")
    (is (= [38 38 38 38] (vel "[c4 d e f] ^{ !vol:30 !vol:90@4 } with")) "@4: four whole notes")
    (is (apply < (vel "[c4 d e f g] ^{ !vol:30< !vol:90@1 } with")) "a ramp mark glides to it")
    (is (= [38 38 76 76] (vel "[c4 d e f] ^{ !pp !mf@1/2 } with")) "a dynamic mark too"))
  (is (= "^{ !vol:50< !vol:mf@3/8 !vol:90@2 !K:D.major@4 }" (top "^{ !vol:50< !vol:mf@3/8 !vol:90@2 !K:D.major@4 }")) "reads back as written"))

(deftest paths-go-down-through-nested-lines
  (let [x "[[c d e] [f g a]]"]
    (is (= "E4/4" (top (str x " '[0 2] @"))) "part 0, element 2")
    (is (= "G4/4" (top (str x " '[1 1] nth"))))
    (is (= "[[C4/4 D4 E4] [F4 x A4]]" (top (str x " '[1 1] x !"))) "put down a path")
    (is (= "[[C4/4 D4 E4] [F4 x G4 A4]]" (top (str x " '[1 1] x insert"))))
    (is (= "[[C4/4 E4] [F4 G4 A4]]" (top (str x " '[0 1] _"))))
    (is (= "[C4/4 D4 E4]" (top (str x " '[0] @"))) "a path of one is the part itself")
    (is (re-find #"past the end" (top (str x " '[2 0] @"))))
    (is (re-find #"path" (top (str x " '[] @"))) "an empty path names nothing")))

(deftest settings-stay-where-they-are-written
  (is (= "[C4/4 G4 !mf E4 F4]" (top "[c d !mf e f] 1 g !")) "put keeps the !mf")
  (is (= "[C4/4 !mf E4 F4]" (top "[c d !mf e f] 1 _")))
  (is (= "[C4/4 D4 !mf G4 E4 F4]" (top "[c d !mf e f] 2 g insert")) "inserted after the instruction before it, as typed")
  (is (= "[C4/4 !mf F4]" (top "[c d !mf e f] 1 3 cut")))
  (is (= "[!mf C4/4 D4 !pp E4 F4]" (top "[!mf c d] [!pp e f] concat")) "concat writes the second's settings where it begins")
  (is (= "[!mf C4/4 D4 !pp E4 F4]" (top "[!mf c d] [!pp e f] [2] flatten")) "flatten is what concat does")
  (is (= "[C4/4 [D4 E4] F4]" (top "c [d e] [2] [f] [2] flatten")) "one level only")
  (is (= "'[1 2 3]" (top "'[1 '[2] 3] flatten")) "data opens the data inside it, music the seqs"))

(defn- value
  "The value the last input leaves on the stack."
  [input]
  (swap! e/state assoc :stack [])
  (peek (:ok (e/eval-input input))))

;; a data list '[ ] is a vector, as any list of values is; its type rides on the
;; vector's metadata. Nested lists are vectors too, so every word reads them alike.
(deftest data-is-a-vector
  (is (vector? (value "'[1 2 3]")))
  (is (= {:data-type :int} (meta (value "'[1 2 3]"))))
  (is (= [1 [2 3]] (value "'[1 '[2 3]]")) "nested too")
  (is (every? vector? (value "'[1 2 3 4] 2 partition")) "the groups are data")
  (is (= {:data-type :pitch} (meta (value "'[pitch c d]"))) "a typed list keeps its type")
  (is (= "'[pitch C#4 D#4]" (top "'[pitch c d] 1 +")) "through a word that rebuilds it")
  (is (= "'[pitch C4 D4]" (top "'[pitch c d] 2 take")))
  (is (= "'[60 62] '[1 2]" (top "'[60 62] '[1 2]")) "no id is spent on one that isn't stored")
  (testing "stored and fetched, it is a vector again"
    (is (= [60 62] (value "'[60 62] R! R@")))
    (is (= [1 [2 3]] (value "'[1 '[2 3]] R! R@"))))
  (testing "a deep list opens one level at a time"
    (is (= "'[1 2 '[3]]" (top "'[1 '[2 '[3]]] flatten")))
    (is (= "'[1 2 3]" (top "'[1 '[2 '[3]]] flatten flatten")))))

;; an error says what was wanted and where, not how the machinery failed
(deftest errors-say-what-was-wanted
  (is (re-find #"^sum: needs a seq, a list or a stream, got 3 -- numbers gather into a list with" (top "1 2 3 sum")))
  (testing "a stored name is not its content"
    (top "[a: c d] R!")
    (is (re-find #"^retrograde: needs a seq, a list or a stream, got :a -- :a is a stored name: :a R@ reads it"
                 (top ":a retrograde"))))
  (testing "a word written in Clojure with word! is named too"
    (is (re-find #"^reduce: needs a seq, a list or a stream, got 0" (top "0 '[1 2 3] '( + ) reduce"))))
  (testing "nothing to repeat is said so, not as a failed rebuild"
    (is (re-find #"^times: an empty seq has nothing to repeat" (top "[] 2 times"))))
  (testing "data stays data: a note is refused where a list of numbers is"
    (is (re-find #"^!: a data list holds numbers, names and lists, not music: C4" (top "'[1 2 3] 1 c !")))
    (is (= "'[1 9 3]" (top "'[1 2 3] 1 9 !"))))
  (testing "a parse error shows the seq and where, and the symbols that could follow"
    (let [m (top "c/4")]
      (is (re-find #"^can't read this \(line 1, column 2\):\nc/4\n \^" m))
      (is (not (re-find #"#\"" m)) "no grammar regexes"))))

;; a key the registry gives a range holds a number in it; volume is a whole number 0-100
;; a bar line is real and of no duration, but it is no element: not counted, not fetched,
;; and a word that selects, inserts, splits or reorders gives back a seq without it
(deftest bar-lines-are-no-elements
  (is (= "4" (top "[c d | e f] length")))
  (is (= "E4/4" (top "[c d | e f] 2 @")) "an index counts notes")
  (is (= "C4/4 D4/4 E4/4 F4/4" (top "[c d | e f] spread")))
  (testing "split"
    (is (= "[[C4/4 D4] [E4 F4]]" (top "[c d | e f] 2 parts")))
    (is (= "[[C4/4 D4] [E4 F4]]" (top "[c d | e f] 2 partition")))
    (is (= "[[C4/4] [D4] [E4]]" (top "[c d | e] 3 parts"))))
  (testing "select, insert, reorder: the seq comes back without them"
    (is (= "[D4/4 E4 F4]" (top "[c d | e f] tail")))
    (is (= "[C4/4 D4 E4]" (top "[c d | e f] 3 take")))
    (is (= "[D4/4 E4]" (top "[c d | e f] 1 3 slice")))
    (is (= "[C4/4 D4 G4 E4 F4]" (top "[c d | e f] 2 g insert")))
    (is (= "[C4/4 D4 F4]" (top "[c d | e f] 2 _")))
    (is (= "[C4/4 D4]" (top "[c d | e f] '( pitch 63 < ) filter")) "a test sees notes only")
    (is (= 4 (count (re-seq #"[A-G]" (top "[c d | e f] shuffle")))))
    (is (not (re-find #"\|" (top "[c d | e f] 1 rotate"))))
    (is (= "[F4/4 E4 D4 C4]" (top "[c d | e f] retrograde")) "turned round, the bar would sit between other notes"))
  (testing "a word that only changes each note keeps the seq whole, bars too"
    (is (= "[!K:D.major D4/4 E4 | F#4 G4]" (top "[c d | e f] 2 +")))
    (is (= "[C4/2 D4 | E4 F4]" (top "[c d | e f] 2 *")))
    (is (re-find #"jumps can't be played backwards" (top "[c d $ e DC] [R]")) "a jump can't be turned round, and is not silently dropped")
    (is (= "repeat 2 [C4/4 D4 | E4 F4]" (top "[c d | e f] 2 times")))))

;; any two values are ordered by a key, a quotation on top that reads a number from each
(deftest a-key-orders-anything
  (is (= "true" (top "c d '( pitch ) <")))
  (is (= "true" (top "[c d] [e f g] '( duration ) <")) "a seq by how long it is")
  (is (= "true" (top "[c d e] [e f] '( length ) >")) "or by how many notes")
  (is (= "true" (top "c d '( pitch ) <=")))
  (is (= "false" (top "c d '( pitch ) >=")))
  (is (= "true" (top "c C5 '( pitch 12 mod ) =")) "= and <> take a key too: the same pitch class")
  (is (= "true" (top "c d '( pitch ) <>")))
  (is (= "true" (top "3 5 <")) "without a key, numbers as before")
  (testing "what is refused says what to do"
    (is (re-find #"^<: needs two numbers, got C4/4 and D4/4 -- to order by something, give a key: c d '\( pitch \) <" (top "c d <")))
    (is (re-find #"^<: the key must read a number from each, got '\[60\] and '\[62\]" (top "c d '( pitches ) <"))))
  (testing "sort orders music by the same key"
    (is (= "[C4/4 D4 E4]" (top "[e c d] '( pitch ) sort")))
    (is (= "[[E4/4] [C4 D4] [F4 G4 A4]]" (top "[[c d] [e] [f g a]] '( length ) sort")) "seqs by how many notes")
    (is (= "[!mf C4/4 D4 E4]" (top "[e !mf c d] '( pitch ) sort")) "a setting stays in front of its note")
    (is (= "'[3 2 1]" (top "'[3 1 2] '( negate ) sort")) "numbers by a key too")
    (is (= "'[1 2 3]" (top "'[3 1 2] sort")) "and without a key as before")
    (is (re-find #"^sort: needs numbers, got .* -- to sort music, give a key: x '\( pitch \) sort" (top "[e c d] sort")))))

(deftest nothing-is-not-changed
  (is (= "[]" (top "[] 2 +")) "transposing an empty seq writes no key")
  (is (= "[]" (top "[] 7 transpose")))
  (is (= "[!K:D.major D4/4 E4]" (top "[c d] 2 +")) "a seq with notes still does")
  (is (re-find #"^with: needs music under the context, got \^\{ !mf \}" (top "[c d] ^{ !mf } ^{ !f } with"))
      "a context is no subject: it goes on top of music"))

(deftest a-known-key-holds-its-range
  (is (re-find #"volume is 0..100, got 700" (top "[c d] !volume:700 with")))
  (is (re-find #"volume is 0..100, got 700" (top "[!volume:700 c d]")))
  (is (re-find #"volume is 0..100, got -1" (top "[c4\\vol:-1]")) "a note's own too")
  (is (= "50" (top "[c d] :volume setting")) "the default is a whole number")
  (is (= "70" (top "[c d] !volume:70.0 with :volume setting")) "a decimal is the whole number it is")
  (is (= "73" (top "[c d] !volume:72.5 with :volume setting")))
  (is (re-find #"bogus is no setting" (top "[c d] !bogus:70 with")) "a name that is no setting")
  (is (= "[!swingUnit:16 C4/4 D4]" (top "[c d] !swingUnit:16 with")) "a log-scale key's range is a slider's, not a rule"))

(deftest the-element-words-keep-the-settings-of-a-line
  (is (= "[D4/4 !mf E4]" (top "[c d !mf e f] 1 3 slice")) "a setting stays before its note")
  (is (= "[!mf D4/4 E4]" (top "[!mf c d e] tail")) "its note gone, it waits for the next that stays")
  (is (= "[C4/4 D4]" (top "[c d !mf e f] 2 take")) "none follows: dropped")
  (is (= "[C4/4 x !mf E4 F4]" (top "[c d !mf e f] 1 2 [x] splice")))
  (is (= "[!mf !pp E4/4 F4]" (top "[!mf c d !pp e f] '( pitch 63 < ) remove")) "both wait for e")
  (is (= "[!mf !pp E4/4 F4 C4 D4]" (top "[!mf c d !pp e f] 2 rotate")) "the seq's own stay at its start")
  (is (= "[E4/4 !pp F4 C4 !mf D4]" (top "[c !mf d e !pp f] 2 rotate")) "the others travel with their notes")
  (is (= ["[!mf !pp E4/4 F4]" "[!mf C4/4 D4]"] (mapv #(p/show %) (reverse (:ok (do (swap! e/state assoc :stack []) (e/eval-input "[!mf c d !pp e f] 2 split-at"))))))
      "split-at, both halves")
  (is (= "[!mf C4/4 D4 !pp E4 F4]" (top "[!mf c d !pp e f] '( ) map")) "a map keeps each place's settings"))

(deftest arithmetic-on-a-stream-of-numbers
  (is (= "6" (top "'[1 2 3] sum")))
  (is (= "0" (top "'[] sum")) "nothing adds to 0")
  (is (= "3/8" (top "[c8 d e] durations sum")) "a seq's durations: its length")
  (is (= "191/3" (top "[c e g] pitches mean")) "exact, float converts")
  (is (= "'[1 2 3]" (top "'[3 1 2] sort")) "smallest first, data stays data")
  (is (= "'[4 3]" (top "[c e g] pitches intervals")) "each minus the one before")
  (is (= "'[-3 -5]" (top "[c a e] pitches intervals")))
  (is (= "'[]" (top "'[1] intervals")))
  (is (= "'[1 1]" (top "'[3 1 2] sort intervals")))
  (testing "max and min: two numbers, or the numbers of a stream"
    (is (= "5" (top "3 5 max")))
    (is (= "3" (top "3 5 min")))
    (is (= "5" (top "'[3 5 1] max")))
    (is (= "1" (top "'[3 5 1] min")))
    (is (= "7 5" (top "7 '[3 5 1] max")) "only the stream is read, the 7 stays below")
    (is (= "1/2 2" (top "1/2 '[2 3] min")) "a stream on top is read as a stream"))
  (testing "only numbers, and enough of them"
    (is (re-find #"needs numbers, got C4/4.*pitches" (top "[c d] sum")))
    (is (re-find #"needs numbers" (top "[c d] sort")))
    (is (re-find #"at least one number" (top "'[] max")))
    (is (re-find #"at least one number" (top "'[] mean")))
    (is (re-find #"endless" (top "'[1 2 3] ~ sum")))))

(deftest searching-a-stream-by-a-test-or-a-value
  (is (= "G4/4" (top "[c e g c'] '( pitch 65 > ) find")) "the first element the test accepts")
  (is (= "nil" (top "[c e g c'] '( pitch 99 > ) find")) "none: nil")
  (is (= "5" (top "'[3 5 1] '( 4 > ) find")) "numbers too")
  (is (= "2" (top "[c e g c'] '( pitch 65 > ) index-of")) "its place, counted from 0 as nth counts")
  (is (= "1" (top "[C4 E4 G4 C5] E4 index-of")) "a value: the first equal, as mu prints it")
  (is (= "3" (top "[C4 E4 G4 C5] C5 index-of")))
  (is (= "nil" (top "[C4 E4 G4] D4 index-of")))
  (is (= "1" (top "'[3 5 1] 5 index-of")))
  (is (= "2" (top "[C4 D4 | E4 F4] E4 index-of")) "a bar line is no element: places count notes")
  (is (= "G4/4" (top "[C4 E4 G4 C5] dup '( pitch 65 > ) index-of nth")) "the place reads back with nth"))

(deftest splice-and-within-bring-the-settings-of-what-they-put-in
  (is (= "[C4/4 !pp A4 B4 F4]" (top "[c d e f] 1 3 [!pp A4 B4] splice")) "a seq brings its own settings")
  (is (= "[C4/4 !mf A4 B4 F4]" (top "[c !mf d e f] 1 3 [A4 B4] splice")) "the one before the first replaced stays in front")
  (is (= "[C4/4 A4 B4 !mf F4]" (top "[c d !mf e f] 1 3 [A4 B4] splice")) "one between the replaced waits for the next that stays")
  (is (= "[C4/4 A4 !mf E4 F4]" (top "[c d !mf e f] 1 2 [A4] splice")) "one element replaced: the next one's stays")
  (is (= "[C4/4 !pp A4 D4 E4]" (top "[c d e] 1 1 [!pp A4] splice")) "start = end inserts")
  (is (= "[C4/4 D4 E4 !pp A4]" (top "[c d e] 3 3 [!pp A4] splice")) "at the end appends")
  (is (= "[C4/4 A4 B4 C5 F4 G4]" (top "[c d e f g] 1 3 [a b c] splice")) "no settings: as before")
  (is (= "[C4/4 F4 E4 D4 G4]" (top "[c d e f g] 1 4 '( [R] ) within")))
  (is (= "[C4/4 !pp A4 B4 C5 G4]" (top "[c d e f g] 1 4 '( drop [!pp A4 B4 C5] ) within")) "a chunk changed into a seq with a setting keeps it")
  (is (= "'[1 9 9 4]" (top "'[1 2 3 4] 1 3 '[9 9] splice")) "data as before"))

(deftest every-place-a-test-or-a-value-matches
  (is (= "'[2 3 4]" (top "[C4 E4 G4 C5 E5] '( pitch 65 > ) indexes")) "every element the test accepts")
  (is (= "'[0 2]" (top "[C4 E4 C4 E4] C4 indexes")) "a value: each equal, as mu prints it")
  (is (= "'[2 3]" (top "[C4 D4 | E4 F4] '( pitch 63 > ) indexes")) "a bar line is no element: places count notes")
  (is (= "'[1 3]" (top "'[3 5 1 5] 5 indexes")) "data too")
  (is (= "'[]" (top "[C4 E4] D4 indexes")) "none: an empty list")
  (is (= "2" (top "[C4 E4 C4 E4] C4 indexes length")) "a list the number words read")
  (is (= (top "[C4 E4 G4 C5] '( pitch 65 > ) index-of") (top "[C4 E4 G4 C5] '( pitch 65 > ) indexes 0 @")) "the first is index-of")
  (is (re-find #"endless" (top "1 '( 1 + ) iterate '( 5 > ) indexes")) "an endless stream is refused"))

(deftest pull-calls-a-function-n-times
  (testing "a quotation that leaves one value"
    (is (= "'[2 2 2]" (top "'( 1 1 + ) 3 pull"))))
  (testing "a function of nothing keeps its state"
    (top "\"musics.algo.numeric.walk\" require")
    (let [walk (top "60.0 2.0 walk/walk 6 pull")]
      (is (re-matches #"'\[(-?[\d.]+ ?){6}\]" walk) walk)))
  (testing "a generator with a :value function"
    (top "\"musics.algo.numeric.chaos.lorenz\" require")
    (is (= 5 (count (re-seq #"'\[" (top "lorenz/lorenz 4 pull")))) "a list of four points, each a list"))
  (testing "refusals say what is wanted"
    (is (re-find #"needs a quotation" (top "5 3 pull")))
    (is (re-find #"needs a count" (top "'( 1 ) -1 pull")))))

(deftest a-group-of-quotations-is-a-list-of-functions
  (is (= "'['( 1 ) '( 2 )]" (top "( '( 1 ) '( 2 ) )")))
  (testing "which a function that takes functions can use"
    (top "\"musics.algo.melodic.melody\" require")
    (let [r (top "'[60 62 64 65 67 69 71 72] 12 ( '( swap last = not ) '( swap last - abs 3 < ) ) melody/constrained")
          ns (map #(Long/parseLong %) (re-seq #"\d+" r))]
      (is (= 12 (count ns)) r)
      (is (every? (fn [[a b]] (and (not= a b) (< (abs (- a b)) 3))) (partition 2 1 ns)) "no repeat, steps within a whole tone")))
  (testing "a group of something else is still refused"
    (is (re-find #"gathers music into a seq, plain values into a '\[ \] or quotations" (top "( \"a\" )")))))

(deftest zip-fills-a-skeleton-with-a-pitch
  (let [sk   (fn [dur tied] (d/skeleton nil nil dur nil tied))
        rest (fn [dur tied] (d/rest* nil nil dur tied))]
    (swap! e/state assoc :stack [:duration [(sk 1/16 true) (rest 1/16 true) (rest 1/16 false) (sk 1/16 false)]
                                 :pitch [60 64]])
    (let [r      (e/eval-input "zip")
          leaves (mt/leaves (first (:ok r)))]
      (is (nil? (:error r)))
      (is (= [:PITCHED :REST :REST :PITCHED] (map :type leaves)))
      (is (= [[60] nil nil [64]] (map :pitches leaves)) "a pitch for each position, a rest's unused: the note at position 3 gets the second")
      (is (= [true true nil nil] (map #(when (:tied %) true) leaves)) "the tie rides on the skeleton, notes and rests alike"))))

(deftest a-skeleton-is-a-mu-value
  (is (= "p16~" (top "p16~")) "read from text and printed back, its tie kept")
  (is (= "[p16~ C4/4 r8~]" (top "[p16~ c4 r8~]")))
  (is (= "[C4/16~ D4 r]" (top "[p16~ p16 r16] :pitch '[60 62 64] zip")) "zip onto a seq of skeletons: a pitch makes a note, a rest stays")
  (is (re-find #"^\[x16\\\w+ " (top "[p16~ p16] :drum '[:kick :snare] zip")) "a skeleton given a drum key is a drum"))

(deftest durations-keep-ties
  (is (= "'[p4~ 1/4 1/4 r8~ 1/8]" (top "[c4~ c4 d4 r8~ e8] durs")) "a tied note a skeleton, a tied rest a tied Rest")
  (is (= "[C4/4~ C4 D4 r8~ E4]" (top "[c4~ c4 d4 r8~ e8] dup durs swap pits zip")) "taken apart and zipped, tied music is itself again")
  (is (= "'[1/4 1/4]" (top "[c4 d4] durs")) "untied notes stay plain numbers"))

(deftest leaf-is-zip-for-one-note
  (is (= "[E4/16]" (top "1/16 64 leaf")) "a duration and a pitch")
  (is (= (top "'[1/16] '[64] :volume '[80] :pan '[-1] zip")
         (top "| 1/16 64 :volume 80 :pan -1 leaf")) "the parts after them are :part value pairs, as zip's")
  (is (= "[r16]" (top "'bridge 'b reqalgo '[0] 1/16 b/pul>evnt 0 @ 64 leaf")) "a rest for the duration is a rest, the other values unused")
  (swap! e/state assoc :stack [])
  (is (re-find #"wants its value" (:error (e/eval-input "| 1/16 64 :volume leaf"))))
  (swap! e/state assoc :stack [])
  (is (re-find #"needs a duration and a pitch" (:error (e/eval-input "1/16 leaf")))))

(deftest an-instrument-part-may-be-a-list-of-programs
  (is (= "[C4/4\\instrument:57,60]" (top "| 1/4 60 :instrument '[57 60] leaf")) "two timbres at once, as \\i:57,60")
  (is (= "[C4/4\\instrument:57]" (top "| 1/4 60 :instrument 57 leaf")) "one stays one"))

(deftest shuffling-a-stored-seq-gives-a-new-anonymous-one
  (e/eval-input "[q: c d e f] R!")
  (is (= "shuffle [C4/4 D4 E4 F4]" (top ":q R@ ?")) "no name of its own: q: is stored already")
  (is (= ":g shuffle [C4/4 ( D4 E4 ) F4]" (top "[g: c ( d e ) f] R! :g R@ ?")) "a group stays one element"))

(deftest perms-gives-every-order-as-groups
  (is (= "[( B3/4 C4 ) ( C4 B3 )]" (top "[b c] perms")) "two notes, two groups, the written order first")
  (is (= "[( B3/4 C4 D4 ) ( B3 D4 C4 ) ( C4 B3 D4 ) ( C4 D4 B3 ) ( D4 B3 C4 ) ( D4 C4 B3 )]" (top "[b c d] perms")))
  (is (= "6" (top "[c d e] perms length")) "n! groups")
  (is (= "24" (top "[c d e f] perms length")))
  (is (= "[( C4/4 D4/8 E4 ) ( C4/4 E4/8 D4 ) ( D4 C4/4 E4/8 ) ( D4 E4 C4/4 ) ( E4/8 C4/4 D4/8 ) ( E4 D4 C4/4 )]"
         (top "[c4 d8 e] perms")) "each note keeps its own length")
  (is (= "'['[1 2] '[2 1]]" (top "'[1 2] perms")) "a list gives a list of lists")
  (is (re-find #"7 elements make 5040 orders -- 6 elements at most" (:error (e/eval-input "[c d e f g a b] perms"))))
  (is (re-find #"needs an element" (:error (e/eval-input "'[] perms")))))

(deftest contexts-join-the-top-n
  (is (= "^{ !mf !tempo:90 }" (top "^{ !mf } ^{ !tempo:90 } ^{2}")) "two contexts, their instructions in order")
  (is (= "^{ !mf !tempo:90 !volume:70 }" (top "^{ !mf } ^{ !tempo:90 } ^{ !volume:70 } ^{3}")))
  (is (= "^{ !mf !tempo:90 }" (top "[a: c d] ^{ !mf } ^{ !tempo:90 } ^{2} swap drop")) "only the top n")
  (is (re-find #"takes contexts" (:error (e/eval-input "[c d] ^{ !mf } ^{2}"))))
  (is (re-find #"takes 2 or more" (:error (e/eval-input "^{ !mf } ^{1}"))))
  (is (re-find #"nothing|needs|takes" (:error (e/eval-input "^{ !mf } ^{3}")))))

(deftest tremolo-and-grace-words-are-the-texts-postfix
  (is (= (top "repeat tremolo 8 [c16 d]") (top "[c16 d] 8 tremolo")) "tremolo: the text's repeat tremolo n [ x ]")
  (is (re-find #"repeat tremolo 8 " (top "[c16 d] 8 tremolo")))
  (is (re-find #"whole number above 0" (top "[c16 d] 0 tremolo")))
  (doseq [kind ["grace" "acciaccatura" "appoggiatura" "slashedGrace"]]
    (is (= (top (str "[" kind " c16 d4]")) (top (str "c16 d4 " kind))) kind))
  (is (= (top "[afterGrace d4 c16]") (top "d4 c16 afterGrace")) "afterGrace: the main note first")
  (is (re-find #"needs two notes" (top "[c d] c4 grace"))))

(deftest the-inversions-work-on-numbers
  (is (= "'[60 58 56]" (top "'[60 62 64] [I]")) "around the first number")
  (is (= "'[64 62 60]" (top "'[60 62 64] [M]")) "around the rounded mean")
  (is (= "'[56 58 60]" (top "'[60 62 64] [RI]")))
  (is (= "'[60 nil 56]" (top "[c r e] pitches [I]")) "a rest's nil stays")
  (is (= "'['[60 56 53] 58]" (top "[<c e g> d] pitches [I]")) "a chord number by number")
  (is (= "'[1 0 1 0 1]" (top "'[1 2] ~ [I] 5 take")) "a stream, lazily")
  (is (= "'[]" (top "'[] [M]")))
  (is (re-find #"needs all of a stream" (top "'[1 2] ~ [M]")) "an endless one has no mean")
  (is (re-find #"^\[I\]: needs numbers or music" (top "'[:a :b] [I]")) "not left as they are"))

(deftest the-loop-is-a-tilde
  (is (= "repeat ~ [C4/4 D4]" (top "[c d] ~")))
  (is (= "C4/4~" (top "c4~")) "glued it is a tie")
  (is (= "'[1 2] ~" (top "'[1 2] ~")))
  (is (= "'['[1 2] ~]" (top "'['[1 2] ~]")) "a looping list inside data")
  (doseq [s ["[c4 ~]" "[c4 ~ c]" "{[c] ~}" "'[1 ~]"]]
    (is (re-find #"a tie is written against its note" (top s)) s)))

(deftest concat-takes-a-parallels-settings-along
  (is (= "{[C4/4] [!ff E4] [!ff F4]}" (top "{[c]} {!ff [e] [f]} concat")))
  (is (= "{[C4/4] [!pp !ff E4 | F4]}" (top "{[c]} {!pp [!ff e | f]} concat")) "the part's own setting wins, its bar stays")
  (is (= "{[C4/4] [!ff repeat 2 [E4]]}" (top "{[c]} {!ff repeat 2 [e]} concat")))
  (letfn [(sounds [t] (let [x (peek (:ok (e/eval-input t)))]
                        (sort (for [e (mt/events x) :when (= :note (:kind e))] [(first (:pitches e)) (:velocity e)]))))]
    (is (= (sounds "{!ff [e] [f]}") (remove #(= 60 (first %)) (sounds "{[c]} {!ff [e] [f]} concat")))
        "as loud as in the parallel they came from")))

(deftest unfold-orders-each-pass
  (is (= "[[[C4/4 D4 E4]] [[D4 E4 C4]] [[E4 C4 D4]]]" (top "[c d e] 1 % 3 times unfold")) "rotated one further each pass")
  (is (= "[[[C4/4]] [[D4]] [[E4]]]" (top "[c d e f] alternating 3 times unfold")) "one each pass, in turn")
  (letfn [(pitches [t] (map (comp first :pitches)
                            (filter #(= :note (:kind %)) (mt/events (peek (:ok (e/eval-input t)))))))]
    (doseq [t ["[c d e] 1 % 3 times" "[c d e] 1 % 2 times [f] [g] volta" "{[c d e] [f g]} 2 times"]]
      (is (= (pitches t) (pitches (str t " unfold"))) t))
    (is (= (sort (pitches "[c d e] ? 3 times")) (sort (pitches "[c d e] ? 3 times unfold")))
        "a shuffle keeps every note")))

(deftest a-loop-cannot-be-reordered
  (is (re-find #"%: a loop has no order of its own to change -- write % before ~" (top "[c d e] ~ 1 %")))
  (is (re-find #"\?: a loop has no order of its own to change -- write \? before ~" (top "[c d e] ~ ?")))
  (is (= "repeat ~ [rotate 1 [C4/4 D4 E4]]" (top "[c d e] 1 % ~")) "before the loop it works"))
