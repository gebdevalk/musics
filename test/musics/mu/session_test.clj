(ns ^:repl musics.mu.session-test
  "mu's words and bindings in a session file (musics.mu.session): written
   as mu text, restored in place of mu's own, the stack left out."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [musics.input.reader.builder :as builder]
            [musics.mu.eval :as e]
            [musics.mu.kernel]
            [musics.mu.library]
            [musics.mu.print :as p]
            [musics.mu.session :as session]
            [musics.mu.tools]
            [musics.repo :as repo]
            [musics.test-support :refer [with-fresh-registries]]))

(use-fixtures :each
  (fn [t]
    (let [saved @e/state]
      (try
        (with-fresh-registries
          (reset! e/state (assoc (e/fresh-state) :ns (into {} (for [[ns words] (:ns saved)]
                                                                [ns (into {} (remove (comp #(or (:body %) (:cell %)) val) words))]))))
          (repo/commit-node! :ROOT (get (:repo (builder/empty-session)) :ROOT))
          (t))
        (finally (reset! e/state saved))))))

(defn- top [& inputs]
  (swap! e/state assoc :stack [])
  (let [r (last (mapv e/eval-input inputs))]
    (if (:error r) (:error r) (str/join " " (map p/show (:ok r))))))

(defn- with-file [f]
  (let [tmp (java.io.File/createTempFile "mu-session" ".edn")]
    (try (f (.getPath tmp)) (finally (io/delete-file tmp true)))))

(deftest the-state-is-written-as-mu-text
  (top "'motif [c8 e g] :=" "'n 3 :=" "'dp 'duration-pulse :="
       ": lift ( $x -- y ) $x 5 + ;" "\"tool\" in : twice ( $x -- y ) $x dup concat ; \"mine\" in")
  (let [[text skipped] (session/text)]
    (is (empty? skipped))
    (is (= (str/join "\n" ["\"mine\" in" ": lift ( $x -- y ) $x 5 + ;"
                           "\"tool\" in" ": twice ( $x -- y ) $x dup concat ;"
                           "\"mine\" in"
                           "'dp 'duration-pulse :=" "'motif [C4/8 E4 G4] :=" "'n 3 :="])
           text))))

(deftest variables-are-written-with-what-they-hold
  (top "5 variable five" "7 five !" "[c d] variable motif1" "3 variable counter" ": alias counter ;")
  (let [[text skipped] (session/text)]
    (is (empty? skipped))
    (is (str/includes? text "7 variable five") "a variable as it holds now")
    (is (str/includes? text "3 variable counter"))
    (is (str/includes? text "[C4/4 D4] variable motif1")))
  (top "9 alias !")
  (let [[text _] (session/text)]
    (session/restore! "")
    (is (re-find #"unknown word" (top "five")) "restoring replaces them")
    (session/restore! text)
    (is (= "7" (top "five @")))
    (is (= "9" (top "counter @")) "a store through the alias was a store of the variable")
    (is (= "10" (top "10 alias ! counter @")) "the alias is the same place again after restoring")))

(deftest a-definitions-literals-are-written-as-they-read
  (top "[c4 d] : one ( -- y ) e ;")
  (is (str/includes? (first (session/text)) ": one ( -- y ) E4/4 ;")
      "e is a quarter only because of [c4 d] before it in its input"))

(deftest a-value-that-cant-be-written-is-skipped
  (top ": maker ( $a -- q ) '( $a + ) ;" "'q 5 maker :=" "'n 3 :=")
  (let [[text skipped] (session/text)]
    (is (= ["q"] skipped) "a quotation holding a word's local")
    (is (str/includes? text "'n 3 :="))))

(deftest a-session-file-restores-them-in-place-of-mus-own
  (with-file
    (fn [f]
      (top "[verse: c4 d e f] R!" "'motif [c8 e g] :=" ": lift ( $x -- y ) $x 5 + ;")
      (with-out-str (top (str "\"" f "\" save-session")))
      (top ": junk 1 ;" "'motif [a] :=" "'extra 1 :=")
      (top "[c] 7")
      (with-out-str (e/eval-input (str "\"" f "\" restore-session")))
      (testing "replaced, not merged"
        (is (re-find #"unknown word" (top "junk")))
        (is (re-find #"nothing is bound" (top "\\extra"))))
      (testing "what was saved"
        (is (= "[C4/8 E4 G4]" (top "\\motif")))
        (is (= "[!K:F.major F4/4]" (top "[c] lift")))
        (is (= "[verse: C4/4 D4 E4 F4]" (top ":verse R@")) "and the repo")))))

(deftest a-file-without-mus-state-leaves-it
  (with-file
    (fn [f]
      (top "[verse: c4 d] R!" "'n 3 :=")
      (with-out-str ((requiring-resolve 'musics.persist/write) f))
      (with-out-str ((requiring-resolve 'musics.persist/restore-session) f))
      (is (= "3" (top "\\n")) "write's file holds no words or bindings"))))

(deftest a-pitch-class-set-is-written-and-read-back
  (top "'chord $[047] :=" "'form $(037) :=" "'vec $<001110> :=" ": triad ( -- s ) $[047] ;")
  (let [[text skipped] (session/text)]
    (is (empty? skipped))
    (is (str/includes? text "'chord $[047] :="))
    (is (str/includes? text "'form $(037) :="))
    (is (str/includes? text "'vec $<001110> :="))
    (is (str/includes? text ": triad ( -- s ) $[047] ;") "a word keeps the literal as written"))
  (is (= "$[047]" (top "triad")) "and it runs"))

(deftest the-tctx-is-saved-in-the-repo-and-read-back
  (with-file
    (fn [f]
      (let [tctx (requiring-resolve 'musics.registries/tctx)
            at   (fn [k] (@(requiring-resolve 'musics.domain.context/ctx-value-chain) [@tctx] k 0))]
        (reset! (:envelopes-atom @tctx) {})
        (top ": twice ( $x -- y ) $x 2 * ;" "8 :steps T!" "1/32 :lag T!" "'[64 67] :melody T!"
             "'( :steps twice ) :double T!" "5 :bass/steps T!" "'( :steps 3 + ) :bass/more T!"
             "@{ :wave 1 4@2 :ramp 1<4:9 } :lead T!")
        (is (= :CONTEXT (:type (repo/current :tctx))) "it is a node of the repo")
        (is (identical? @tctx (:context (repo/current :tctx))))
        (with-out-str (top (str "\"" f "\" save-session")))
        (reset! (:envelopes-atom @tctx) {})
        (top "3 :steps T!")
        (with-out-str (top (str "\"" f "\" restore-session")))
        (testing "the values"
          (is (= 8 (at :steps)))
          (is (= 1/32 (at :lag)))
          (is (= [64 67] (vec (at :melody)))))
        (testing "a computed entry, from its quotation, with the words restored after the repo"
          (is (= 16 (at :double))))
        (testing "a voice's scope, a value and a computed key"
          (is (= 5 (at :bass/steps)))
          (is (= 8 (@(requiring-resolve 'musics.domain.context/ctx-value-chain)
                    [((requiring-resolve 'musics.domain.context/tctx-scope) @tctx :bass) @tctx] :more 0))))
        (testing "a setting that changes over time, its points"
          (is (= "1 4@2" (top ":lead/wave T@")))
          (is (= [1 1 4] (map #((@(requiring-resolve 'musics.domain.context/getter) [@tctx] %) :lead/wave) [0 1 3])))
          (is (= "1< 9@4" (top ":lead/ramp T@")) "a ramp too")
          (is (= [1 5 9 9] (map #((@(requiring-resolve 'musics.domain.context/getter) [@tctx] %) :lead/ramp) [0 2 4 6])) "and it glides"))
        (testing "the one object the voices hold"
          (is (identical? @tctx (:context (repo/current :tctx)))))
        (reset! (:envelopes-atom @tctx) {})))))

(deftest a-dotted-alias-is-saved-and-restored
  (top "'rhythmic.pattern 'r.p reqalgo")
  (let [[text _] (session/text)]
    (is (str/includes? text "'r.p require") "written as the alias is spelled")
    (swap! e/state #(-> % (update :ns dissoc "r.p") (update :required dissoc "r.p")))
    (is (re-find #"unknown word" (top "3 8 r.p/euclid")) "the alias gone")
    (session/restore! text)
    (is (= "'[1 0 0 1 0 0 1 0]" (top "3 8 r.p/euclid")) "and back, as it was written")))
