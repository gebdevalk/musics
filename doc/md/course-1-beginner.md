# Course, level 1: Beginner

*Write a tune, hear it, keep it.*

This level assumes you can read music and know your theory. It assumes
nothing about computers beyond typing into a window and saving a file.
By the end you will have written a small piece for several instruments,
played it, saved it as a text file and as a MIDI file, and opened the
graphical window next to it.

How the course works:

- Each lesson is short. Type the examples; do not just read them.
- A line in a box is something you type. A line starting with `→` shows
  the music you would see if you typed `.` after it. mu itself only
  answers `ok`; lesson 1 explains how to look at what you wrote.
- **Try it** sections are small tasks. **Exercises** close each lesson;
  answers are folded below them. Try before you look.
- Levels: [Beginner](course-1-beginner.md) (this one),
  [Intermediate](course-2-intermediate.md), [Pro](course-3-pro.md). The
  [course map](course.md) says who each is for.

## Lesson 1. Starting, and hearing a note

`musics` is a program in which you write music as **text** and hear it
played. You use it through **mu**, a window of text where you type a line
and the program answers, and through a graphical window (the GUI) that
sits beside it; the GUI comes in lesson 9.

### Start mu

Whoever installed the program for you will have given you one of these:

```bash
bin/mu          # the single-file version
lein mu         # from the project folder, the developer's way
```

A banner appears, then a **prompt**:

```
mu<0>
```

The prompt is where you type. The number inside is how many things mu is
holding for you right now ("the stack", lesson 2 explains it). Zero: it is
empty. To leave, type `bye`, or press Ctrl+D.

If a line goes wrong mu says so and carries on; you cannot break anything
by typing. Pressing the Tab key completes what you are writing, which
saves a lot of typing and also shows you what exists.

### Choose a sound

```
gervill
```

`gervill` connects the synthesizer that comes with Java: nothing to
install. (A fuller sound through Fluidsynth is described in
[setup](setup.md); it can wait.) If you hear nothing later, this is the
first thing to check.

### Your first note

```
[c] ->
```

`[c]` is one middle C. The square brackets hold music: notes one after
another, like one line on a staff. The program calls such a line of music
a **seq** (short for sequence), and the word comes back all through the
course. `->` means *play it now*. Anything you play is stopped with:

```
stop
```

Now four notes:

```
[c d e f] ->
```

You wrote no durations, so they are quarter notes. You wrote no octave,
so the first note is in the octave of middle C (c4 in scientific
notation) and the rest follow it, as the next lessons explain.

### What mu answers: `ok`, `.` and `.s`

When you type music and press Enter, mu does not print it back. It says
`ok` and keeps the music on the **pile** (the stack, lesson 2). To *see* it,
use one of two words:

| You type | You get |
|---|---|
| `.` | prints the top of the pile and takes it off |
| `.s` | shows the whole pile, top first (`0>` is the top), and leaves it |

```
mu<0> [c d e f]
ok
mu<1> .
[C4/4 D4 E4 F4]
ok
mu<0>
```

(The number in the prompt is the depth of the pile, so you can see that
the music is there.) `.` prints the music with the octave of every note
spelled out, which is the way to check that mu understood you. Make it a
habit: **write, then `.`**. It is also how you check the tutorial's
examples, which show the printed result after a `→`.

### Asking mu for help

| You type | You get |
|---|---|
| `help` | the whole program in a few lines |
| `"chord" help` | every word that mentions chords |
| `words` | every word there is |
| `"dup" see` | what one word does |

A **word** is a name you type that does something, like `->` or `stop`.
Music itself (the part in brackets) is never a word: it is what the words
work on.

> **Try it.** Type `help`, then `"transpose" help`. Read what they say; you
> need not understand all of it.

## Lesson 2. Pitches

A note is a letter. Lowercase letters are **relative**: each note is
placed in the octave *nearest to the note before it*, at most a fourth or
a fifth away, and the very first note is relative to middle C. This is
the way LilyPond writes music; if you have never seen it, the rule is
quickly learned, and it saves a great deal of typing.

Type `.` after a line to see what mu understood, with the octaves spelled
out. Here and from now on, a box shows the input, then `→` and what the `.`
would print.

```mu
[c d e f g a b c]
→ [C4/4 D4 E4 F4 G4 A4 B4 C5]
```

Read `C4/4` as *C in octave 4, a quarter note*. The 4 after the slash
is the note value; mu leaves it out when it equals the note before.

The rule at work: the seventh step up and the octave. After `b` the
nearest `c` is the one a semitone above, so the scale went on up. A
leap of a sixth is not "nearest", so it comes out the other way:

```mu
[c a]
→ [C4/4 A3]
```

`c` then `a` is a minor third *down*, not a sixth up. To make the sixth
up, move the `a` an octave with a tick: `'` raises an octave, `,` lowers
one.

```mu
[c a']
→ [C4/4 A4]
[c e g c]
→ [C4/4 E4 G4 C5]
[c g]
→ [C4/4 G3]
[c g']
→ [C4/4 G4]
```

Ticks pile up (`c''` is two octaves up), but you will use them rarely:
melodies mostly move by step, and when they leap by a fourth or fifth
the rule already chooses the way a singer would.

### Absolute pitches

An **uppercase** letter with an octave number is exact, no matter what
came before:

```mu
[C4/4 G4 C5/2]
→ [C4/4 G4 C5/2]
[C3/4 G2 C2/2]
→ [C3/4 G2 C2/2]
```

Without a number an uppercase letter keeps the octave of the note before,
so `[C5/4 D E]` is C5 D5 E5, and a leap does not matter. Use absolute
pitches for a bass line that must sit exactly in one register, relative
pitches for a tune.

> The slash after the octave (`C4/4`) is not decoration. Without it the
> program would read `C44` as one thing. When you write a note with an
> octave and a value, the slash is mandatory.

### The stack, in one paragraph

Each line of music you type goes onto the **stack**, a pile mu holds. A
**word** works on the top of the pile. That is why `[c d e] 5 +` works:
the music is on the pile, `5` goes on top of it, and `+` takes both and
leaves the music moved up five semitones.

```mu
[c d e] 5 +
→ [!K:F.major F4/4 G4 A4]
```

(The `!K:F.major` it adds is mu keeping the spelling right for the new
key.) `.` prints the top of the pile and drops it, `.s` shows the whole
pile and `clear` empties it. Nothing of what is on the
pile is sounding or saved; it is only there for the next word to use.

### Exercises 2

1. Write the first four notes of *Frère Jacques* (C D E C), twice.
2. Write a descending C major scale from C5.
3. Write an octave leap up, from the C below middle C to middle C, using
   only lowercase letters and ticks.

<details><summary>Answers</summary>

```mu
[c d e c c d e c]
→ [C4/4 D4 E4 C4 C4 D4 E4 C4]
[C5/4 b a g f e d c]
→ [C5/4 B4 A4 G4 F4 E4 D4 C4]
[c, c']
→ [C3/4 C4]
```

For the third, `c,` is C3. Then `c'` is the C *nearest to the note before*
(C3 itself) moved up one octave: C4. When a relative rule surprises you,
look at what mu printed, and if need be write the note absolute (`C4`).
That is the standard way out.

</details>

## Lesson 3. Durations and rests

A number after a note is its value, as the *denominator*: `4` quarter,
`8` eighth, `2` half, `1` whole, `16` sixteenth. A dot adds half again.
**A note without a number keeps the value of the note before it**, so
you write the number only when it changes.

```mu
[c4 d e f g2 g]
→ [C4/4 D4 E4 F4 G4/2 G4]
[c8 d e f g4 g]
→ [C4/8 D4 E4 F4 G4/4 G4]
[c4. d8 e4 f g2~ g2]
→ [C4/4. D4/8 E4/4 F4 G4/2~ G4]
```

The last one has a dotted quarter, an eighth, and a half note tied to a
half note. The tie `~` comes *last*, after the value, and joins the note to
the next one on the same pitch.

### Rests

`r` is a rest and takes values just as a note does:

```mu
[c4 r d r e2 r]
→ [C4/4 r D4 r E4/2 r]
```

A rest of several bars in one go: `R1*4` (or, the same, `r1*4`) is four
whole-note bars (see lesson 5 for meter). A bare `R` is one bar of the
current meter.

### Triplets and other tuplets

A **tuplet** is a count and a ratio before a bracket: `3:2[ ... ]` is three
notes in the time of two.

```mu
[3:2[ c8 d e ] f4 g a b]
→ [3:2[C4/8 D4 E4] F4/4 G4 A4 B4]
[5:4[ c16 d e f g ] a4]
→ [5:4[C4/16 D4 E4 F4 G4] A4/4]
```

### Bar lines

Bar lines are optional and have no length. They are useful to the eye, and
the program uses them while playing (lesson 6 and later). Write them as `|`:

```mu
[c4 d e f | g a b c | c1]
→ [C4/4 D4 E4 F4 | G4 A4 B4 C5 | C5/1]
```

The program does not check that a bar adds up. A bar line is a mark, not
a counter, so the bar lengths are yours to keep.

### Comments

Anything after `//` to the end of the line is for you:

```mu
[c4 d e f] // the opening motif
→ [C4/4 D4 E4 F4]
```

### Exercises 3

1. Write a rhythm on one pitch (G): a dotted eighth, a sixteenth, three
   quarters, a half.
2. Write a bar of 6/8: two groups of three eighths, C E G and then G E C.
3. Write a triplet of quarter notes (three quarters in the time of two).

<details><summary>Answers</summary>

```mu
[g8. g16 g4 g g g2]
→ [G3/8. G3/16 G3/4 G3 G3 G3/2]
[c8 e g g e c]
→ [C4/8 E4 G4 G4 E4 C4]
[3:2[ c4 d e ]]
→ [3:2[C4/4 D4 E4]]
```

In answer 1 every `g` after the first is G3 again: a repeated letter is
the same pitch, the "nearest" G to a G being itself.

</details>

## Lesson 4. Accidentals and keys

An accidental is written after the letter: `#` sharp, `##` double sharp,
`&` flat, `&&` double flat, `n` natural. (The flat is the ampersand
because `b` is already a note.)

```mu
[c4 f# b& cn e&]
→ [C4/4 F#4 B&4 C5 E&5]
[c4 d## e&& f]
→ [C4/4 D##4 E&&4 F4]
```

The `n` is a natural: it matters when a key (below) would otherwise give
the note an accidental.

An accidental belongs to *its note only*. It does not last through the
bar the way it does on a staff, so write it each time.

### The key

`!key:` sets a key, and from then on a bare letter takes the accidental of
the key signature, **as on a real staff**:

```mu
[!key:D.major d4 e f g a b c d]
→ [!key:D.major D4/4 E4 F#4 G4 A4 B4 C#5 D5]
[!key:B&.major b& c d e f g a b&]
→ [!key:B&.major B&3/4 C4 D4 E&4 F4 G4 A4 B&4]
```

An accidental written on a note always wins over the key. To cancel a
sharp of the key, write `n`: `[!key:D.major f4 fn]` is F# then F natural.
The minor keys follow the scale you name: `a.minor` is natural minor,
`a.harmonic-minor` raises the seventh by itself.

Keys are written as a tonic, a dot and a scale name: `C.major`,
`a.minor`, `F#.dorian`, `d.harmonic-minor`. (`!K:` and `!k:` mean the
same as `!key:`.) The key matters for a bare letter and later for
transposition and the key-aware tools of levels 2 and 3. It does not
change the pitch of a note you have written with an accidental.

> **Compare** `[!key:G.major g a b c d e f g]` with and without the
> `!key:`. With it, `f` is F#. Without it, `f` is F.

### Exercises 4

1. Write the G major scale up from G3 in two ways: with the key, and with
   an explicit `#`.
2. Write the A harmonic minor scale up from A3, and check the seventh.

<details><summary>Answers</summary>

```mu
[!key:G.major g a b c d e f g]
→ [!key:G.major G3/4 A3 B3 C4 D4 E4 F#4 G4]
[g a b c d e f# g]
→ [G3/4 A3 B3 C4 D4 E4 F#4 G4]
[!key:A.harmonic-minor a b c d e f g a]
→ [!key:A.harmonic-minor A3/4 B3 C4 D4 E4 F4 G#4 A4]
```

The key supplies the G#; you did not write it.

</details>

## Lesson 5. Chords, meter, tempo

### Chords

A chord is notes inside `< >` with one value for all of them:

The relative rule works inside a chord too, each note nearest to the one
before it, and the first note of a chord is relative to the first note of
the chord before. So `<b d g>` after `<c f a>` is a B *below* middle C. Add
a comma and the chord drops another octave, a common slip, and the reason
to read the printout:

```mu
[<c e g>2 <c f a> <b d g>1]
→ [<C4 E4 G4>2 <C4 F4 A4> <B3 D4 G4>1]
[<c e g>2 <c f a> <b, d g>1]
→ [<C4 E4 G4>2 <C4 F4 A4> <B2 D3 G3>1]
```

### Chord symbols

A jazz or pop player can write a chord by its name: a root and a quality
after a colon.

```mu
[C4/1:7 | F3/2:m7 B&3:7 | E&3/1:M7]
→ [<C4 E4 G4 B&4>1 | <F3 A&3 C4 E&4>2 <B&3 D4 F4 A&4> | <E&3 G3 B&3 D4>1]
```

`:7` is a dominant seventh, `:m7` minor seventh, `:M7` major seventh,
`:m` a minor triad, `:d` diminished, `:A` augmented, `:sus4`, `:9`, `:13`.
Anything LilyPond's chord names can say works; the full list is in
[parsing](parsing.md#chords-ties-slurs-tremolo). The chord keeps its
value like a note, which is why `B&3:7` after `F3/2:m7` is also a half note.

### Meter

`!Meter:` states the time signature. The program uses it to find where the
bars fall (for repeating, for accents, and for the bar-line cues of the
later levels):

```mu
[!Meter:3/4 c4 d e | f g a]
→ [!Meter:3/4 C4/4 D4 E4 | F4 G4 A4]
[!Meter:6/8 c8 d e f g a]
→ [!Meter:6/8 C4/8 D4 E4 F4 G4 A4]
```

A pickup (anacrusis) is a first bar shorter than the meter, said with
`partial`:

```mu
[partial 4 g4 | c2 e4 g | c1]
→ [partial 1/4 G3/4 | C4/2 E4/4 G4 | C5/1]
```

### Tempo

`!tempo:` gives beats per minute of a quarter note; to say something else,
write the note and the count: `!tempo:3/8=90`, or the dotted note `!tempo:4.=90`.
Italian words work too:

```mu
[!tempo:72 c4 d e f]
→ [!tempo:72 C4/4 D4 E4 F4]
[!tempo:4.=60 c8 d e f g a]
→ [!tempo:4.=60 C4/8 D4 E4 F4 G4 A4]
[!andante c4 d e f]
→ [!andante C4/4 D4 E4 F4]
```

Without a tempo the program plays a quarter at 100.

### Exercises 5

1. Write two bars of a waltz in A major, right hand only: an A major chord
   and then a B minor chord, each a dotted half, in 3/4 with the dotted
   half at 50.
2. Write a bar of 5/4 with chords: Dm7, G7 on the first two beats (a half
   each) and Cmaj7 on the last (a dotted half: beats 3 to 5).

<details><summary>Answers</summary>

```mu
[!key:A.major !Meter:3/4 !tempo:2.=50 <a c e>2. <b d f>]
→ [!key:A.major !Meter:3/4 !tempo:2.=50 <A3 C#4 E4>2. <B3 D4 F#4>]
[!Meter:5/4 D4/2:m7 G3:7 C4/2.:M7]
→ [!Meter:5/4 <D4 F4 A4 C5>2 <G3 B3 D4 F4> <C4 E4 G4 B4>2.]
```

The key gave `c` and `f` their sharps, as it does for single notes. One
seq is one line of music: to play a bass note *under* the chord you need
two parts, lesson 7.

</details>

## Lesson 6. Dynamics, articulation, ornaments

### Dynamics

A dynamic is an **instruction**: a name with an exclamation mark, and
it stays in force *from there on*:

```mu
[!pp c4 d !f e f !ppp g]
→ [!pp C4/4 D4 !f E4 F4 !ppp G4]
```

The marks are `!pppp !ppp !pp !p !mp !mf !f !ff !fff !ffff`. To change
*one note only*, glue the mark to it with a backslash; the next note
returns to the level you had set:

```mu
[!mf c4 d\f e f]
→ [!mf C4/4 D4\volume:70 E4 F4]
```

A crescendo is also an instruction: `!vol:p<` means *start at p and go up*
(`>` goes down) until the next volume mark:

```mu
[!vol:p< c4 d e f g a b c !vol:ff]
→ [!vol:p< C4/4 D4 E4 F4 G4 A4 B4 C5 !vol:ff]
```

The `<` and `>` are the hairpins of your score. The value after
`!vol:` can also be a plain number, 0 to 100.

### Articulation

Shorthand glued to the note, as on the page:

| Written | Is |
|---|---|
| `c4-.` | staccato |
| `c4->` | accent |
| `c4-^` | marcato |
| `c4-_` | tenuto |
| `c4\fermata` | fermata |
| `c4\trill` | trill |

```mu
[c4-. d-> e-_ f\fermata]
→ [C4/4-. D4-> E4-_ F4\fermata]
```

A slur is a pair of parentheses glued onto the first and last note,
`c4( d e f)`. The program plays a slur as legato: the notes are joined
rather than separated.

Many ornaments are known by name: `\trill`, `\mordent`, `\prall`, `\turn`,
`\fermata`... They are played out as real notes, using the key of the
passage to find the neighbouring note.

### Exercises 6

1. Write the first phrase of *Ode to Joy* (E E F G | G F E D | C C D E |
   E. D D2) in quarter notes, mezzo-forte, with a crescendo over the
   first two bars to *f* and the last note a fermata.
2. Write four staccato quarters and a tenuto half note, then the same four
   notes slurred.

<details><summary>Answers</summary>

```mu
[!vol:mf< e4 e f g | g f e d !vol:f | c c d e | e4. d8 d2\fermata]
→ [!vol:mf< E4/4 E4 F4 G4 | G4 F4 E4 D4 !vol:f | C4 C4 D4 E4 | E4/4. D4/8 D4/2\fermata]
```

```mu
[c4-. d-. e-. f-. g2-_]
→ [C4/4-. D4-. E4-. F4-. G4/2-_]
[c4( d e f) g]
→ [C4/4-- D4-- E4-- F4-- G4]
```

An articulation belongs to the note it is written on: write it on each
note. (mu prints a slur as `--` on the slurred notes: legato.)

</details>

## Lesson 7. Several parts at once

So far one seq is one line of music, in order. To have parts sounding
together, use braces `{ }`: everything inside starts at the same time.

```mu
{[c4 e g c] [E4/4 g c e]}
→ {[C4/4 E4 G4 C5] [E4 G4 C5 E5]}
```

Each bracket inside is a **part**. Mind one thing: the relative chain
does not start again in a new part. The first note of the second part is
relative to the *last note written before it*, here the C5, even though
it is in another part. That is why the second part above begins with an
absolute `E4/4`. Begin each part with an absolute pitch and you cannot go
wrong.

Give a part a **name**, a word and a
colon at the start, and it is easier to read and to point at later:

```mu
{duet: [up: C5/4 d e f] [down: C3/2 g]}
→ {duet: [up: C5/4 D5 E5 F5] [down: C3/2 G2]}
```

Here each part begins with an absolute pitch, `C5` and `C3`, so each sits
in its own register, and the notes after them follow their own part.

### Instruments

An instrument is an instruction like any other, set on a seq with
`!i:` and a General MIDI name (see [instruments](instruments.md) for all
128 and the drum names):

```mu
{[!i:violin C5/2 d e] [!i:cello C3/1]}
→ {[!i:violin C5/2 D5 E5] [!i:cello C3/1]}
```

`!i:vibraphone`, `!i:trumpet`, `!i:acousticGrand`, `!i:churchOrgan`... the
names read in any case, and the start of a name is enough when it can mean
only one (`!i:trump`). An instruction goes for its seq and everything in
it; put it outside both parts, and it covers both.

### Drums

Drums use the letter `x`, with the drum's name after a backslash:

```mu
[x4\kick x\snare x\kick x\snare]
→ [x4\36 x\38 x\36 x\38]
```

A `x` alone repeats the drum before it (as a note keeps its value), so
`x8\kick x x4\snare` is two eighth kicks and a quarter snare. The
drum names are in [instruments](instruments.md#drums); Tab completes them
after `x8\`. Level 2 has a better way to write a drum groove.

### Playing parts together

Put the parts you want together on the pile and play:

```
{[!i:violin C5/2 d e] [!i:cello C3/1]} ->
```

### Parts that name themselves, and the voice

When a *named* seq is played, it becomes a **voice**, and playing it again
replaces that voice only:

```
[bass: C3/4 G2] ~ ->
[mel: E4/4 f g a] ~ ->
voices
```

The `~` in the first line makes the seq repeat, forever, until it is
stopped. The second `->` starts a *second* voice; the bass goes on.
`voices` lists the ones playing. `:bass stop` stops only the bass; `stop`
stops all.

### Exercises 7

1. Write a two-part invention opening: the right hand a C major scale up
   in eighths from middle C, the left hand the same scale an octave
   lower, starting a half note later (so after a rest).
2. A drum bar of four quarter kicks with the hi-hat on every eighth.
   (Two parts; write both with `x`.)

<details><summary>Answers</summary>

```mu
{[c8 d e f g a b c] [r2 C3/8 D E F G A B C4]}
→ {[C4/8 D4 E4 F4 G4 A4 B4 C5] [r2 C3/8 D3 E3 F3 G3 A3 B3 C4]}
{[x4\kick x x x] [x8\hhc x x x x x x x]}
→ {[x4\36 x x x] [x8\42 x x x x x x x]}
```

The rest `r2` is a silent half note in the left-hand part. The last note
is `C4`, not `C`: an uppercase letter without a number keeps the octave of
the note before, so a bare `C` after `B3` would be C3.

</details>

## Lesson 8. Names, files, and MIDI

### Naming a part and using it again

A part stays on the pile only until a word uses it. To **keep** it, store
it with `R!`; it then has a name you can use anywhere inside music with a
colon:

```mu
[a: c d e f] R!
→ :a
[b: g a b c] R!
→ :b
[song: :a :b :a] R!
→ :song
```

`R!` leaves the name it stored under on the pile. `:song R@` fetches the
part back, and `->` plays it. `ids` lists what is stored.

```mu
:song R@
→ [song: :a :b :a]
```

That is a *song* which is *a, b, a*. Change `a` and `song` follows it.
Storing over a name another part uses is refused, so you do not
change a piece by accident; `R!!` says "yes, I mean it".

### Names for the session

A shorter way, for a name used while you work: `'name value :=`.

```mu
'riff [c8 e g e] :=
[\riff \riff c4]
→ [C4/8 E4 G4 E4 C4 E4 G4 E4 C4/4]
```

`\riff` puts its notes right where you write it. The name goes away when
mu ends; `R!` is the one that persists in a saved session.

### A file of music

Everything you type can be put in a plain text file with the ending
`.mus` and read in with `load`. Write it in any text editor:

```
// my-tune.mus
[a: c4 d e f]
[b: g4 a b c]
[song: :a :b :a]
```

```
"my-tune.mus" load
:song ->
```

`load` stores every named part it finds. Loading the file again after
you edit it replaces the old versions: **editing the file and loading it
again is the way most people work**. Files from LilyPond (`.ly`), ABC
(`.abc`) and GUIDO (`.gmn`) load the same way, converted as they are
read.

`"my-tune.mus" structure` prints the file's groups drawn as brackets,
with name, line numbers and size, and what looks wrong in them (a bracket never closed, a
movement with other parts than the rest) in a fraction of a second,
without reading the music. A large file is read in parts side by side.

### A MIDI file

To get a MIDI file for your notation program, a DAW or a friend:

```
:song R@ "my-tune.mid" render
```

Music that has no end (a looping seq, for instance) refuses; give the
number of seconds to write: `:song R@ ~ "my-tune.mid" 60 render`.

### A saved session

`"work.edn" save-session` writes everything stored so far, and
`"work.edn" restore-session` brings it back. The pile itself is not saved.

### Exercises 8

1. Store a four-bar tune as `:tune`, and a variation `:tune2` that is `:tune`
   followed by the same thing an octave higher. Play it.
2. Put both in a `.mus` file, load it, and render a MIDI file.

<details><summary>Answers</summary>

```mu
[tune: c4 d e c | c d e c | e f g2 | e4 f g2] R!
→ :tune
[tune2: :tune :tune] R!
→ :tune2
```

For an octave higher you need the transposition word of level 2
(`12 +`). For now `:tune2` repeats the tune. A file with those lines,
loaded, does the same.

</details>

## Lesson 9. The GUI

```
gui
```

opens a window beside mu. Closing it leaves mu running. Its top row has
the **transport**: Connect, Play, Pause, Resume, Stop. Under that is a field
where you type the name of a stored part to **watch**, and a row of
buttons that open the other windows. The ones you will use first:

- **Editor...** a text window. Type the same text you would put in a
  `.mus` file, press *Parse*, and it is stored just as `load` stores it.
  *Save* writes the text to a file. This is the comfortable way to write a
  longer piece.
- **Browser...** the stored parts and what is inside them.
- **Play Builder...** choose what to play, then *Play (replace)* or
  *Play Add (join)* to start it alone or add it to what already sounds.
- **Patterns...** a grid for drums: a row for each drum and a cell for each
  sixteenth; click a cell to change it. *Play* and *Loop* play it with a
  moving marker. (Level 2 explains patterns.)
- **Settings...** sliders for the session's named settings (level 3
  explains them): a change is heard at the next note, while it plays.
- **Assist** looks at where you are and says what the next useful step is:
  connect a sound, parse something, play it.

Type a part's name in the *Watch* field and it gets a window of its own: a
row for each setting the part carries (volume, tempo, meter, key,
instrument, pan...). Click a row and a small slider opens; what you move
there changes what you hear. It is the quickest way to find the balance
of a mix.

> Do not worry if some windows look unfamiliar. Every control in the GUI is
> also a line of text in mu, and the other way round: they work on the
> same stored parts, so you can use whichever is nearer to hand.

## Final project: a small piece for four

Write, in a file `first-piece.mus`, a piece of eight to sixteen bars with:

- a **melody** (violin, flute or trumpet);
- a **bass** line (cello or acoustic bass) in absolute pitches;
- **chords** in a keyboard part, written with chord symbols;
- a **drum** part (kick, snare, hi-hat) that you repeat with `times`, or
  with `~` when you play it;
- a key, a meter and a tempo given once;
- one crescendo and one fermata.

Store the parts under their own names, and a `{ }` that gathers them,
then play it, render it and open the GUI to rebalance the volumes with
the sliders.

A skeleton to start from:

```
// first-piece.mus
[melody: !i:flute !mf e4 e f g | g f e d | c c d e | e4. d8 d2]
[bass:   !i:acousticBass C2/2 G2 | C2 G2 | C2 G2 | C2 G2/1]
[chords: !i:acousticGrand C3/1:M | G2/1:M | C3/1:M | G2/1:7 ]
[drums:  x4\kick x\hhc x\snare x\hhc]
{piece: :melody :bass :chords :drums}
```

```
"first-piece.mus" load
:piece ->
```

(The drum bar plays once, while the others have sixteen. Level 2 shows
how to repeat it for the whole length: `4 times`, and with `X{ }`
patterns.)

## Check yourself

You are ready for level 2 when you can, without looking:

- write a melody with durations, rests, ties and a key;
- say why `[c a]` goes down and how to make it go up;
- write chords both as `< >` and as symbols;
- put two parts together with `{ }` and give each an instrument;
- store a part, use it in another, and save everything to a file;
- play, stop, loop and render.

Next: [Level 2, Intermediate](course-2-intermediate.md).
