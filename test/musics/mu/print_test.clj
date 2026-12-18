(ns ^:parsing musics.mu.print-test
  "Printing is isomorphic to reading: print a value, read the text back,
   and it prints the same -- and the musical content is equal."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [musics.domain :as d]
            [musics.input.reader.builder :as builder]
            [musics.mu.grammar :as g]
            [musics.mu.print :as p]
            [musics.mu.value :as v]))

(defn- read1 [text]
  (let [nodes (filterv v/literal? (rest (g/parse text)))]
    (first (:values (v/read-literals nodes text (:repo (builder/empty-session)) {})))))

(defn- leaves [x]
  (if (v/material? x)
    (filter #(#{:PITCHED :REST :DRUM} (:type %)) (d/children (:repo x) (v/node x)))
    [x]))

(defn- content [x]
  (mapv (juxt :type :pitches :duration :articulation :dynamic :overrides :program) (leaves x)))

(deftest leaves-print-absolutely
  (is (= "C4/4" (p/show (read1 "c4"))))
  (is (= "D5/8" (p/show (read1 "D5/8"))))
  (is (= "<A3 C4 E4>4" (p/show (read1 "<a c e>4"))) "no slash after a chord pitch's octave")
  (is (= "r8" (p/show (read1 "r8")))))

(deftest primitives-print-as-clojure
  (is (= "7" (p/show 7)))
  (is (= "1/4" (p/show 1/4)))
  (is (= "0.5" (p/show 0.5)))
  (is (= ":s12" (p/show :s12)))
  (is (= "\"text\"" (p/show "text"))))

(deftest containers-keep-their-instructions-and-ids
  (is (= "[!mf C4/4 D4 E4]" (p/show (read1 "[!mf c4 d e]"))))
  (is (= "[motif: G3/4 A3]" (p/show (read1 "[motif: g a]"))) "a written id is kept (g: the G nearest C4)")
  (is (= "[C4/4 D4]" (p/show (read1 "[c d]"))) "an auto id isn't printed")
  (is (= "{[C4/4 D4] [E4 F4]}" (p/show (read1 "{[c d] [e f]}"))))
  (is (= "^{ loud: !ff !tempo:120 }" (p/show (read1 "^{ loud: !ff !tempo:120 }"))))
  (is (= "'[60 64 67]" (p/show (read1 "'[60 64 67]"))))
  (is (= "'[pitch C4 D4]" (p/show (read1 "'[pitch c d]"))))
  (is (= "'[/4 /8]" (p/show (read1 "'[/4 /8]")))))

(deftest an-inherited-drum-key-is-left-out
  (is (= "[x8\\36 x x\\38 x]" (p/show (read1 "[x8\\36 x\\36 x\\38 x\\38]")))))

(deftest round-trips
  (doseq [text ["c4" "<a c e>4" "r8" "x8\\36" "[c4 d e]" "[!mf c4 !vol< d e !ff f]" "[motif: c4\\vol:90 d-> e8. f16]"
                "{[c d] [e f]}" "[c4 | d || e]" "[repeat 2 [c d] e]" "[transpose c d [ c e ]]"
                "^{ !ff !tempo:4=90 !key:D.major }" "'[pitch c e g]" "'[/4 /8.]" "[!tempo:90 C5/8 d e]"
                "repeat 2 [c d]" "[repeat 2 [motif: c | d] volta [[e] [f]] g]" "[c $ d Coda e DS f Coda g]" "[c Fine d DC]" "[c d | ./. | e]"
                "[x8\\36 x x\\38 x]" "[x4\\38~ x8 x\\36]" "[x2.\\38 x4~ | x]"
                "@^{ onsets:5 bass.onsets:3 key:\"D.major\" iv:0,2,4 }" "@^{ }"]]
    (testing text
      (let [a  (read1 text)
            s  (p/show a)
            b  (read1 s)]
        (is (= s (p/show b)) (str "prints the same after reading back: " s))
        (is (= (content a) (content b)) (str "same content: " s))))))

(deftest a-long-parallel-is-shown-one-part-to-a-line
  (let [par "{[a: c4 d e f g a b c d e f] [b: c4 d e f g a b c d e f] [c: c4 d e f g a b c d e f]}"
        x   (read1 par)
        one (p/show x)
        lines (str/split-lines (p/show-display x))]
    (is (not (str/includes? one "\n")) "show stays on one line: it is text that is read again")
    (is (= ["{" "}"] [(first lines) (last lines)]))
    (is (= 5 (count lines)) "a line for each part, inside the braces")
    (is (every? #(str/starts-with? % "  [") (subvec (vec lines) 1 4)))
    (is (= "{[C4/4] [D4]}" (p/show-display (read1 "{[c4] [d4]}"))) "a short one stays on one line")
    (is (= (content x) (content (read1 (p/show-display x)))) "and it reads back")))
