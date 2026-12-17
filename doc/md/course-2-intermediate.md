# Course, level 2: Intermediate

*Shape music with words, build a groove, play it live.*

You can now write melodies, chords and parts, and keep them. This level
teaches what a musician does with material once it is written:
transposing, inverting, repeating, shifting in time, putting settings
under it, building a rhythm section, taking it apart and changing it
while it plays. It follows [level 1](course-1-beginner.md); if
`[c a]`, `{ }` or `R!` are unfamiliar, go back first.

The conventions are the same: a line in a box is typed at the `mu`
prompt, `→` marks what `.` would print for it (mu itself answers `ok` and
keeps the result on the pile: `.` prints and drops the top, `.s` shows the
whole pile). Examples marked with a bare box (no answer shown) make sound
or need your ears.

## Lesson 1. Words that change music

In level 1 you wrote music, and one word, `+`, moved it. A **word** works
on what is on top of the pile. The music goes first, then what the word
needs, then the word: this is called postfix and is how a calculator
with a stack works. It reads like a recipe: *take this, add that, do
this*.

### Transposing

`+` moves every note up by that many semitones, `-` down. `transpose`
moves by the interval between two notes you name:

```mu
[c e g] 7 +
→ [!K:G.major G4/4 B4 D5]
[c e g] 12 -
→ [C3/4 E3 G3]
[c e g] c d transpose
→ [!K:D.major D4/4 F#4 A4]
```

Notice that mu writes the new key in front: a transposition keeps the
spelling of the notes right for where they went. A whole octave leaves
the key alone.

### The row forms

Four words reshape a melody in the way of the classical serial
techniques:

| Word | Does |
|---|---|
| `[R]` | retrograde: backwards |
| `[I]` | inversion: mirrored round the first note |
| `[RI]` | retrograde inversion |
| `[M]` | mirror round the middle of the melody's range |

```mu
[c e g b] [R]
→ [B4/4 G4 E4 C4]
[c e g] [I]
→ [C4/4 G#3 F3]
[c e g] [I] 5 +
→ [!K:F.major F4/4 D&4 B&3]
[c d e g] [RI]
→ [F3/4 G#3 A#3 C4]
[c e g] [M]
→ [G#4/4 E4 C#4]
```

The inversion is *chromatic*: it mirrors by semitones, not by scale
steps. `[I] 5 +` is the "I5" of twelve-tone writing: invert, then
transpose up five.

The brackets matter: `[R]` takes the music as a whole and reverses it. A
bare `R` is not the word, and `[ R ]`, written with spaces, is a
seq holding a rest.

### Joining and stacking

| Word | Does |
|---|---|
| `concat` | two seqs joined end to end |
| `[2]` | two seqs kept apart, one after the other |
| `{2}` | two seqs at the same time |

```mu
[c d] [e f] concat
→ [C4/4 D4 E4 F4]
[c d] [e f] [2]
→ [[C4/4 D4] [E4 F4]]
[c d] [e f] {2}
→ {[C4/4 D4] [E4 F4]}
```

`[3]` and `{3}` take the top three, and so on. `concat` and `[2]` sound the
same. The difference is how the words that follow see it: one list of
notes, or a list of phrases that can be taken one by one.

### Repeating

```mu
[c d e f] 2 times
→ repeat 2 [C4/4 D4 E4 F4]
[c d e f] 2 times [R]
→ repeat 2 [F4/4 E4 D4 C4]
```

`~` repeats for ever (until `stop`). Notice what happened in the
second line: the word `[R]` reached *into* the repeat and reversed the
phrase that is being repeated.

### Exercises 1

1. Write a four-note motif, then play it as: the original, its inversion,
   its retrograde and its retrograde inversion, one after the other.
2. Make a canon at the fifth: a motif and the same motif seven semitones
   up, at once.
3. Make a seq of `[c e g]` followed by the same notes an octave down.

<details><summary>Answers</summary>

A name saves typing the motif four times. `'m [c e d g] :=` binds it, and
`\m` is its value wherever you write it. (Why not just type the motif
four times on one line? Everything on one line is read together, so the
relative pitches would run on from one copy into the next. A name is
read once.)

```mu
'm [c e d g] :=
\m \m [I] \m [R] \m [RI] [4]
→ [[C4/4 E4 D4 G4] [C4 G#3 A#3 F3] [G4 D4 E4 C4] [F3 A#3 G#3 C4]]
[c e d g] dup 7 + {2}
→ {[C4/4 E4 D4 G4] [!K:G.major G4 B4 A4 D5]}
[c e g] dup 12 - concat
→ [C4/4 E4 G4 C3 E3 G3]
```

`[4]` takes the top four values. `dup` copies the top of the pile, so
`dup 7 +` leaves the original and a copy a fifth up.

</details>

## Lesson 2. Time

### Faster and slower

`*` multiplies every duration, `/` divides:

```mu
[c d e] 2 *
→ [C4/2 D4 E4]
[c d e] 1/2 *
→ [C4/8 D4 E4]
[c d e] 3 /
→ [3:1[C4/4 D4 E4]]
```

Dividing by three has made a tuplet: three notes in the time of one
quarter. The tuplet is written `3:1[ ]`.

### Parts that enter late

`delay` puts a rest in front: a length in whole notes (`1/4` is a quarter).
`delays` does it to the parts of a `{ }`, each part later than the one before
by that amount. That is a canon:

```mu
[c d] 1/4 delay
→ [r4 C4 D4]
{[c4 d e f] [c4 d e f]} 1 delays
→ {[C4/4 D4 E4 F4] [r1 C4/4 D4 E4 F4]}
{[c d] [c d] [c d]} 1/4 delays
→ {[C4/4 D4] [r C4 D4] [r2 C4/4 D4]}
```

The second line is a canon at the unison after one bar of 4/4; the
third, three voices at the quarter note.

> **Remember** from level 1 that every part of a `{ }` is relative to the one
> before it. Here the copies of one motif are identical, so it
> does not matter.

### Bars

`barred` puts bar lines in by the meter, cutting a note that crosses one
and tying it:

```mu
[!Meter:3/4 c2 d2 e2] barred
→ [!Meter:3/4 C4/2 D4/4~ | D4 E4/2]
```

### Questions you can ask

Often you want to *know* something about what you wrote:

| Word | Answers |
|---|---|
| `duration` | the total length, in whole notes |
| `length` | the number of notes |
| `pitches` | the MIDI numbers (60 is middle C), as a list |
| `durations` | the lengths of the notes, as a list |
| `key-of` | the key it is in |
| `chord-name` | the name of a chord |

```mu
[c d e f g a] duration
→ 3/2
[c d e f g a] length
→ 6
[c4 d e f g2] pitches
→ '[60 62 64 65 67]
[c4 d e f g2] durations
→ '[1/4 1/4 1/4 1/4 1/2]
[<c e g>1] chord-name
→ "C:M"
```

Six quarter notes are a bar and a half of 4/4, three halves: `3/2`.

### Exercises 2

1. A subject of four notes, answered by itself an octave lower after a
   bar of rest, and a third voice a bar later: a three-voice canon at the
   octave. (Hint: `delays`, and `12 -` for the octave.)
2. How many whole notes is `[c4 d8 e8 f2]`? Check with mu.

<details><summary>Answers</summary>

```mu
{[c4 d e f] [C3/4 d e f] [C2/4 d e f]} 1 delays
→ {[C4/4 D4 E4 F4] [r1 C3/4 D3 E3 F3] [r1*2/1 C2/4 D2 E2 F2]}
[c4 d8 e8 f2] duration
→ 1
```

In the first, each voice starts with an absolute note (`C3/4`, `C2/4`) so
that the register is exactly the one asked for, as level 1 advised.

</details>

## Lesson 3. Settings that shape the playing

### Contexts

A **context** is a bundle of settings, written `^{ }`. Put one *under*
music with `with`:

```mu
[c d e f] ^{ !tempo:60 !ff } with
→ [!tempo:60 !ff C4/4 D4 E4 F4]
[c d e f] 90 cresc
→ [!vol:50< C4/4 D4 E4 F4 !vol:90]
```

A context can have a name, be stored, and be *used by name*. That is how
a style stays consistent across a piece: you set it once.

```mu
^{loud: !ff !tempo:132} R!
→ :loud
[chorus: :loud c4 e g C5/4] R!
→ :chorus
:chorus R@
→ [chorus: :loud C4/4 E4 G4 C5]
```

Change `loud` later and every part that uses it changes with it.

### Two ways to write the same settings, and which wins

`with` *fills in* what the music leaves open: if the music says its own
tempo, the music wins. A context placed *before* the music at play time
does the opposite, it comes first and wins over what the music says. In
short: `with` changes the music; a context before `->` decides how it is
played now.

```
[!tempo:90 c d e] ^{ !tempo:60 } ->      plays at 60
```

### Feel: swing, groove, accents

These change what you hear and not what is written, so a swung part still
lines up bar for bar with a straight one:

| Write | Effect |
|---|---|
| `!swing` | jazz eighths (the long note of a pair lasts 0.6) |
| `!swing:0.7` | more swing; `!straight` is 0.5 |
| `!shuffle` | the triplet feel, 2/3 and 1/3 |
| `!swingUnit:16` | swing the sixteenths instead |
| `!laidBack`, `!pushed` | weak places a little late / early |
| `!accent:metric` | strong places of the bar louder, weak ones softer, by the meter |
| `!accentDepth:0..1` | how much, default 0.5 |

```
[!tempo:120 !swing c8 d e f g a b c] ~ ->
[!M:223 !accent:metric c8 c c c c c c c c c c c] ~ ->
[!M:232 !accent:metric c8 c c c c c c c c c c c] ~ ->
```

The last two are the same twelve eighths: `!M:223` groups them as four
groups of three (a 12/8 bar), `!M:232` as six groups of two. The grouping of
a meter is written as the factors of its pulses; the accents follow it.
Another way to say it: `!Meter:"7/8(2+2+3)"` spells a grouping out.

### Tempo with a note value

```mu
[!tempo:4.=90 c8 d e f g a]
→ [!tempo:4.=90 C4/8 D4 E4 F4 G4 A4]
```

### Exercises 3

1. Store a context `soft` with `!p` and `!tempo:60`, then a part
   `:lullaby` that uses it, then play it.
2. A bar of 7/8 grouped 2+2+3 and the same grouped 3+2+2, each with
   metric accents. Listen to the difference.

<details><summary>Answers</summary>

```mu
^{soft: !p !tempo:60} R!
→ :soft
[lullaby: :soft e4 g c' g e2] R!
→ :lullaby
```

For 2: `[!Meter:"7/8(2+2+3)" !accent:metric c8 c c c c c c] ~ ->` and then
the same with `"7/8(3+2+2)"`.

</details>

## Lesson 4. Repeats, endings, jumps

The text has the repeat signs of a score. A `volta` is a bracket of
endings; the *last* pass takes the last ending, the earlier ones take the
earlier ending(s):

```mu
[a b c d] 2 times [c2 b a] [a4] volta
→ repeat 2 [A3/4 B3 C4 D4] volta [[C4/2 B3 A3] [A3/4]]
```

(The word form: the phrase, `2 times`, then the endings, then `volta`.)
The same thing written as text, as in a file, reads naturally:

```
repeat 2 [a4 b c d] volta [[c2 b a] [a4]]
```

Jump marks sit in a seq and take no time:

| Mark | Meaning |
|---|---|
| `$` | the segno |
| `DS` | back to the segno |
| `DC` | back to the beginning |
| `Fine` | where the return stops |
| `Coda` | twice: the return leaves at the first for the second |
| `./.` | the bar before, once more (a repeat bar) |

To see exactly what a repeat or a jump plays, write it out with `unfold`:

```mu
[c d] 2 times [e] [f] volta unfold
→ [[C4/4 D4] [E4] [C4 D4] [F4]]
[c $ d DS e] unfold
→ [C4/4 D4 D4 E4]
[c d | ./. | e] unfold
→ [C4/4 D4 | C4 D4 | E4]
```

### Exercises 4

1. Write a sixteen-bar AABA form (A = four notes, B = four notes) using
   named parts and `concat`; then write the same as a repeat with endings.
2. Use `unfold` to check what `[c $ d e DS f]` plays.

<details><summary>Answers</summary>

```mu
[A: c4 e g e] R!
→ :A
[B: d4 f a f] R!
→ :B
[form: :A :A :B :A] R!
→ :form
[c $ d e DS f] unfold
→ [C4/4 D4 E4 D4 E4 F4]
```

The segno plays once, then `DS` returns to it, and the return pass goes
on past the `DS` without taking it again.

</details>

## Lesson 5. Instruments, drums and patterns

### Layering and instruments

```mu
[!i:40,73 c d e]
→ [!i:40,73 C4/4 D4 E4]
```

`!i:40,73` plays each note on *both* a violin (40) and a flute (73). On one
note: `c4\i:40,73`. The names and numbers are in [instruments](instruments.md);
`"viol" find-instrument` lists what a start of a name could mean.

### Drums by hand

```mu
[!kit:brush x8\snare x x x]
→ [!kit:brush x8\38 x x x]
x8\kick,clap
→ x8\36,39
```

`!kit:` chooses the drum kit: `standard`, `room`, `power`, `electronic`,
`tr808`, `jazz`, `brush`, `orchestra`, `sfx`. The last example is one
stroke that sounds two drums together.

### A drum groove as a grid

Writing a groove as a line of `x` is tedious and hard to see. A **pattern** is
drawn as a grid, one row for each drum, one cell for each sixteenth note:

```mu
X{ 4/4 kick x...x...x...x... snare ....x.......x... hhc x.x.x.x.x.x.x.x. }
→ X{ 4/4 db1 x...x...x...x... sna ....x.......x... hhc x.x.x.x.x.x.x.x. }
```

Read each row left to right; the sixteen characters are the sixteenths of
a 4/4 bar. The cells are:

| Cell | Is |
|---|---|
| `.` | nothing |
| `x` | a hit |
| `>` | an accent |
| `^` | a marcato (the loudest) |
| `-` | a ghost note (the softest) |

(mu prints a drum by its short name: `kick` is `db1`, `snare` is `sna`.) A
pattern plays once; repeat it as music:

```mu
X{ 4/4 kick x...x...x...x... snare ....>...^...x..- } 2 times
→ repeat 2 [X{ 4/4 db1 x...x...x...x... sna ....>...^...x..- }]
```

Several measures: put their number in front. A track of one measure goes
round all of them:

```mu
X{ 2 kick x...x...x...x... snare ....x.......x... }
→ X{ db1 x...x...x...x...|x...x...x...x... sna ....x.......x...|....x.......x... }
```

Other meters: write the meter, and the right number of cells (a measure of
`3/4` has twelve sixteenths, `7/8` fourteen):

```mu
X{ 3/4 kick x...x...x... snare ....x...x... }
→ X{ 3/4 db1 x...x...x... sna ....x...x... }
X{ 7/8 kick x..x..x..x..x. }
→ X{ 7/8 db1 x..x..x..x..x. }
```

The rows must all be the same length, and mu tells you if they are
not. A single row can be stored by itself and reused by name:

```mu
X[ kicks: kick x...x...x...x... ] R!
→ :kicks
X{ :kicks snare ....x.......x... }
→ X{ :kicks sna ....x.......x... }
```

### The Patterns window

In the GUI, **Patterns...** shows the same thing as a grid you can click. Pick a
stored pattern, or give a name, a meter and a number of measures and press
*New*. A click on a cell steps it through the five states. You can add or
remove a drum row. *Play* plays it, *Loop* repeats it, and a marker follows
the beat; *Save...* writes it out as `.mus` text. There is a tempo slider,
and a *latency* field to line the marker up with what you hear (if the
marker is ahead of or behind the sound, change it). Several patterns can
play together; one you start while others play joins at the next bar line.

### Exercises 5

1. A funk groove in 4/4: kick on 1, on the "and" of 2 and on the "e" of 3;
   snare on 2 and 4 with ghost notes around them; closed hi-hat on every
   sixteenth.
2. A 6/8 pattern: kick on the first dotted-quarter beat, snare on the
   second, hi-hat on every eighth.

<details><summary>Answers</summary>

```mu
X{ funk: kick x.....x..x...... snare ..-.x..-..-.x..- hhc xxxxxxxxxxxxxxxx }
→ X{ funk: db1 x.....x..x...... sna ..-.x..-..-.x..- hhc xxxxxxxxxxxxxxxx }
X{ 6/8 kick x.....x..... snare ......x..... hhc x.x.x.x.x.x. }
→ X{ 6/8 db1 x.....x..... sna ......x..... hhc x.x.x.x.x.x. }
```

The cells are always sixteenths: a bar of 6/8 has twelve of them, two
beats of six. A row of the wrong length is refused, and mu says which
rows differ.

</details>

## Lesson 6. Harmony

### Chord symbols in a seq

```mu
[C4/1:7 | F3/2:m7 B&3:7 | E&3/1:M7]
→ [<C4 E4 G4 B&4>1 | <F3 A&3 C4 E&4>2 <B&3 D4 F4 A&4> | <E&3 G3 B&3 D4>1]
```

The quality words are LilyPond's chord names: `m`, `M`, `7`, `m7`, `M7`,
`d`, `d7`, `A`, `sus4`, `9`, `11`, `13`; `.step` adds or alters a step
(`m7.5-` is a half-diminished chord, `7.9+` has a sharp nine), `^step`
removes one, and `/pitch` puts a note in the bass:

```mu
[C4/1:m7.5- C4:7.9+ C4:9^3 C4:7/E]
→ [<C4 E&4 G&4 B&4>1 <C4 E4 G4 B&4 D#5> <C4 G4 B&4 D5> <E3 C4 G4 B&4>]
```

### Scales, degrees and keys

```mu
D.major scale
→ [D4/4 E4 F#4 G4 A4 B4 C#5]
'[0 2 4] C.major degrees
→ [C4/4 E4 G4]
[c d e f g] D.major with
→ [!K:D.major C#4/4 D4 E4 F#4 G4]
```

The last one rewards a second look: notes written in C are *played in D
major* when `D.major with` puts them in that key; so `c` and `f` become
sharp, as the key signature would make them.

### Exercises 6

1. Write the chords of a ii-V-I in B&: Cm7, F7, B&maj7, one bar each, as
   chord symbols.
2. Get the notes of E&'s scale, and the first, third and fifth degrees as a
   chord (`degrees`).

<details><summary>Answers</summary>

```mu
[C4/1:m7 | F3/1:7 | B&3/1:M7]
→ [<C4 E&4 G4 B&4>1 | <F3 A3 C4 E&4> | <B&3 D4 F4 A4>]
E&.major scale
→ [E&4/4 F4 G4 A&4 B&4 C5 D5]
'[0 2 4] E&.major degrees
→ [E&4/4 G4 B&4]
```

</details>

## Lesson 7. Taking a phrase apart

Once music is a value, you can ask for part of it and change that part:

| Write | Does |
|---|---|
| `x 2 @` | the note at position 2 (counting from 0) |
| `x 1 g !` | put `g` at position 1 |
| `x 1 g insert` | put `g` before position 1 |
| `x 1 _` | delete position 1 |
| `x 1 3 slice` | the elements from 1 up to (not including) 3 |
| `x 1 4 '( [R] ) within` | do something to just those elements |
| `x '( test ) filter` | keep the notes that pass |
| `x '( test ) mute` | turn the ones that pass into rests, so the rhythm stays |
| `x 2 rotate` | move the start two places on |
| `x shuffle` | a random order |

A **test** is a short program between `'( )` that is asked about each note
and says yes or no. `pitch` is the note's MIDI number and `duration` its
length; `<`, `>` and `=` compare:

```mu
[c4 d e f g] 2 @
→ E4/4
[c d e f g] 1 g !
→ [C4/4 G4 E4 F4 G4]
[c d e] 1 g insert
→ [C4/4 G4 D4 E4]
[c d e f] 1 _
→ [C4/4 E4 F4]
[c4 d e f g] 1 3 slice
→ [D4/4 E4]
[c d e f g] 1 4 '( [R] ) within
→ [C4/4 F4 E4 D4 G4]
[c e g c'] '( pitch 65 < ) filter
→ [C4/4 E4]
[c e g c'] '( pitch 65 > ) mute
→ [C4/4 E4 r r]
[c d e f g] 2 rotate
→ [E4/4 F4 G4 C4 D4]
```

### Exercises 7

1. Take a C major scale from C4 and mute every note above G4.
2. Take a scale and reverse only its middle three notes.

<details><summary>Answers</summary>

```mu
[c d e f g a b c] '( pitch 67 > ) mute
→ [C4/4 D4 E4 F4 G4 r r r]
[c d e f g] 1 4 '( [R] ) within
→ [C4/4 F4 E4 D4 G4]
```

</details>

## Lesson 8. Playing live

Everything so far prepared music. The reason mu is a *live* tool is that it can
change what is sounding without stopping it. A **voice** is a named part that
is playing. Play a named seq again and only that voice is replaced.

```
[bass: C2/2 G2] ~ ->
[mel: E4/8 f g a] ~ ->
voices
```

The three ways to start something:

| Write | Plays |
|---|---|
| `x ->` | now, stopping what plays |
| `x +>` | now, joining what already plays |
| `x -\|>` | at the next boundary: at the end of the voice's pass |
| `x \| -\|>` | at the next bar line (`\|\|` the next stronger line, and so on up to `\|\|\|\|`) |
| `x +\|>` | at the boundary, joined |

So you prepare a change at leisure and it enters in time:

```
[bass: F2/2 C2] ~ -|>             the bass changes at the end of its pass
[mel: g8 a b c] ~ | -|>           the melody changes at the next bar line
:mel hush                           silence the melody, keeping its place
:mel hush                           and back
:bass solo                          only the bass; again to undo
:bass stop                          stop one voice; stop alone stops all
```

Bar lines you wrote (`|`, `||`, `|||`, `||||`) in the music are cues
too: with a `||` after every four bars, `x || -|>` takes the music over
at the next phrase end. This is the nearest thing to a conductor's beat.

A voice can be fetched, changed and put back:

```
:bass <-                what the bass is playing, on the pile
:bass <- 12 + :bass -|>  an octave up, at the boundary
:bass !tempo:140 with    the voice goes on at 140
```

`echo` prints every note as it sounds, and again to stop. `gui` opens
the window whose sliders change the same things while they play.

### Exercises 8 (with your ears)

1. Loop a bass and a drum pattern. Add a melody with `+>`. Change the
   bass at the next bar line.
2. Play a loop, then `hush` and `solo` each voice in turn.

## Lesson 9. Bringing music in, and sending it out

### Other notations

A file in LilyPond, ABC or GUIDO is read with `load`, just like a `.mus` file,
and converted as it is read:

```
"reel.abc" load
"piece.ly" load
"o-sanctissima.gmn" load
```

mu answers `stored :...` with the ids it used; `ids` lists them. A few
details are guaranteed:

- LilyPond's Dutch note names (`cis`, `bes`) are not accepted in the `.mus`
  notation: they are converted when a `.ly` file is loaded, but when
  you type by hand use `#` and `&`.
- A LilyPond or ABC file keeps its accidentals literal; the key signature
  does not add any. That is why imported text carries `!acc:explicit`.
- For converting by hand, [lilypond](lilypond.md) is a construct-by-construct
  table.

### From a keyboard

If you have a MIDI keyboard, the GUI's **Record MIDI** panel records what
you play and writes it back as text, which you can edit, name and save as a
`.mus` file. The set-up is in [setup](setup.md).

### Out

| Write | Gives |
|---|---|
| `x "x.mid" render` | a MIDI file |
| `x ~ "x.mid" 60 render` | the first 60 seconds of endless music |
| `"x.edn" save-session` | everything stored, and your own words |
| `"x.edn" restore-session` | brings it back |

## Capstone: a twelve-bar blues

Build, in a file `blues.mus`, a twelve-bar blues in a key of your choice
with a swung feel:

- a **context** `feel` with `!swing`, a tempo and a meter, used by every part;
- a **bass** walking in quarters over the changes I-IV-I-V-IV-I;
- a **chord** part of seventh chords as chord symbols;
- a **melody** in the blues scale with one repeated phrase
  (`times`, or a named phrase used twice);
- a **drum** pattern (`X{ }`) with a ghosted snare, repeated for twelve bars;
- the whole as a `{ }` called `:blues`, played and then rendered.

Play it, then take turns: mute the melody, rotate the bass pattern, change
the drum pattern at the next bar line with `-|>`.

You are ready for level 3 when you can do the capstone without
the lessons open, and explain what each of `with`, `delays`, `unfold`,
`-|>` and `X{ }` does.

Next: [Level 3, Pro](course-3-pro.md).
