# Parsing: the text notation and its parser

The musics notation is parsed in stages, each in its own module. The
grammar is always the source of truth: `resources/musics/input/musics.ebnf`
defines the literals, `resources/musics/mu.ebnf`, appended to it, the
top level -- a `.mus` file is mu input, read as the mu prompt reads.
Every example in this document is checked against it.

This is the reader's reference for what you write. How the comment and
variable rules were designed is in [grammar-notes.md](grammar-notes.md); the
same grammar written for a coding agent, with what the walker does with each
rule, is `resources/musics/CLAUDE.md`.

```
text
  │
  ├─ instaparse (musics.ebnf + mu.ebnf, from MuInput)
  │                                  raw parse tree (nested vectors)
  │    comments and variables are grammar rules, not a text
  │    pre-processing step: a parse error's line/column always
  │    matches the text as written
  │
  ├─ walker/walk-each       each literal walked, in one state,
  │    to a value: a flat {id -> node} map, not a tree of pointers
  │
  └─ musics.mu.store/read!   the music left stored; new and changed
                             ids land in one atomic swap!
```

In mu, `"song.mus" load` reads a file (`musics.mu.store/read-file!`): it
runs as mu input on a stack of its own, walked against what is already
stored (so references to earlier parts resolve), and the music it
leaves is stored at once. `musics.mu.value/read-domain` walks text made
only of literals without storing it; `musics.mu.grammar/parse` only
parses.

---

## 1. Brackets

| Bracket | Rule | Meaning |
|---|---|---|
| `[ ]` | `Sequence` | a musical sequence: its elements one after another |
| `{ }` | `Parallel` | simultaneous parts |
| `^{ }` | `Context` | a named set of instructions (a context/envelope definition), replayed where it's referenced |
| `'[ ]` | `Data` | a data container of plain values; `nil` is no value, a `'[ ]` or a `( )` inside is a list (`'[60 nil '[60 64]]`, `'[(/8 /4)(/8 /8 /8)]`; a `( )` needs no space beside its neighbours), and a `:keyword` may stand beside any value (`'[40 :Sea 73]`) |
| `( )` | `Grouping` | notes grouped as one element of a seq, `[c4 ( d e ) f]` (groups may touch: `[(c8 d4)(e8 f g)]`): inline, with no id, and its own instructions (`( !pp d e )`) apply to the group alone. Order words (`[R]`, `rotate`, `shuffle`, `take`) move it whole; pitch words (`+`, `[I]`, `[M]`) reach inside |
| `[ ]` after `transpose`, a row form or a tuplet count | `OpBody` | the body of `3:2[ c8 d e ]`, `transpose`, `retrograde`, `inversion`, `retrograde-inversion`, `mirror`: changed now, the result spliced, never a container of its own |

`( )` also closes and opens a slur when it's glued onto a note
(`c4( d e)`), which can never be confused with a `Scope` or a `Grouping`.

Sequences, parallels and contexts can carry an **Id**, which registers
them under that name; a **Reference** `:name` uses a registered part:

```mus
[verse: c4 d e f]
[song: :verse :verse g2]
```

A reference to a `^{ }` context replays its instructions onto the
current container at the current beat:

```mus
^{loud: !ff !tempo:132}
[chorus: :loud c4 e g c5]
```

A `Parallel` holds sequences, references, contexts, instructions and
commands — not bare notes (a chord is `<c e g>`):

```mus
{chorale: [sop: c'4 d e] [bass: c,2 g]}
```

## 2. Notes

### Pitch

A pitch is a letter, an optional accidental, an optional octave:

```
PitchLetter   a-g relative,  A-G absolute (then an octave digit 1-8)
Accidental    #  ##  &  &&  n    sharp, double sharp, flat, double flat, natural
Octave        4/ (absolute)   or   ' '' , ,, (relative ticks)
```

Relative vs. absolute is decided by the **case** of the letter:
uppercase is an absolute pitch (`C4`, `F#5`); lowercase is resolved
relative to the previous pitch — the nearest one, a fourth or fifth
away at most, LilyPond `\relative`-style — even for the first note of a
sequence (which is relative to C4). Ticks move a relative pitch an
octave up (`'`) or down (`,`). An uppercase letter without an octave
takes the octave of the pitch before it, as a note without a duration
takes its duration: `[C5/4 D E]` is C5 D5 E5, `<C5 E G>` C5 E5 G5, and
`C2/1:7 | F:7` F2 -- the octave number, not the nearest pitch (`C5 B` is
B5); octave 4 at the start.

The octave digit of an absolute pitch is followed by `/` when a
duration comes next (`C4/8`: C4, an eighth); without it the digits
would run together.

```mus
[c4 d e f]            // relative: C4 D4 E4 F4
[C4/4 G4/4 C5/2]      // absolute
[C5/4 D E <F A C>]    // absolute, the octave carried: C5 D5 E5 <F5 A5 C5>
[c4 f# b& cn']        // sharp, flat, natural (the accidental comes before the octave)
```

**Between the keys.** `%n` after a pitch adds n percent of a semitone, so `n` is also the cents:
`c%25` is C and a quarter of a semitone (MIDI 60.25), `d%-14` is D, 14 cents flat, `C4%50` a quarter
tone up. It belongs to its own note, as an accidental does: in `[c%25 d]` the d follows the c, not
the cents. It takes up to three digits, so a duration right after it needs the slash, as after an
absolute octave: `c%25/4`. A fractional MIDI number is a note of its own inside a seq, `60.25/4`,
`64.5` (the decimal point is what makes it one: `[1 2 3]` stays data written without its quote, and
a bare number at mu's top level is a number). Such a pitch is the exact ratio of semitones (`241/4`),
prints as the nearest key and the cents (`C4%25`, whole cents; halfway prints on the key below), and
sounds as a pitch bend on a channel of its own for each bend, the range (RPN 0, ±24 semitones) sent
first. In `'[ ]` data, whole and fractional numbers mix (`'[60.25 62]`).

```mus
[c4 c%25 d%-14 e%50/8]   // C4, then 25 cents up, 14 cents flat, a half-sharp eighth
[60.25/4 62 64.5/8]      // the same notes as numbers (62 is no note: write 62.0 or D)
```

**Scale degrees.** `S[ … ]` is a seq written in numbers: degrees of the scale of the key in force
where it plays. 1 is the tonic (in the octave of middle C), 8 the tonic an octave up in a seven-note
scale, 0 and -1 go below it. So `S[1 3 5]` is C E G, and `S[!K:D.major 1 3 5]` D F# A. A duration
follows the degree's slash (`1/4`), a `%n` may stand before it (`3%-14`), chords are `<1 3 5>`, and
rests, instructions and a nested `S[ ]` work as in `[ ]`. There is no `S{ }`: parts are
`{S[1 2] S[5 6]}`. A seq is note names or degrees, not both: a `[ ]` may gather `S[ ]` seqs
(`[S[1 2] S[5 6]]`) but not hold one beside notes of its own. Degrees print as degrees
as long as they are at their own pitches; after a word has changed a pitch (`+`, `[I]`) the notes
print as pitches. A degree that sounds off the MIDI keys is an error.

**Tunings.** `!tuning:` says how the notes are pitched: `12edo` (equal temperament, the default),
`just`, a tuning made of one fifth (below), or a Scala file of 1 to 12 pitches an octave,
`!tuning:werckmeister` reading `werckmeister.scl`: your own, here or in `tunings/`, else the one that
comes with mu (`resources/musics/tunings`, in the jar). Those are `werckmeister`,
`kirnberger`, `vallotti`, `young` (temperaments made for one start: `!tuning:vallotti.C`), `septimal`,
`harmonics`, `rast`, `slendro`, `pelog` and `divine9` (with its `.kbm`: fixed on C, A at 427.15 Hz).
`partch` (43 tones) has more than twelve pitches, so it is a scale only (below).

**Tunings of one fifth.** `pythagorean` (pure fifths), `meantone` (quarter-comma), `salinas`
(third-comma), `zarlino` (2/7-comma), `silbermann` (sixth-comma) and `Nedo`, so
many equal divisions of the octave (`19edo`, `31edo`, `53edo`), are each one size of fifth, `F`
cents. A note sounds by how it is **spelled**: counting fifths from the tonic (C to G is 1, to D
2, to F -1, to C# 7, to D& -5), `k` fifths lie `k × F` cents up, less whole octaves. So C# and D&
are two pitches: under `meantone.C` they are 76 and 117 cents above C, under `pythagorean.C` 114
and 90. A note with no spelling of its own (a number, one an algorithm made or a `transpose`
moved) is spelled by the key, as it prints. `Nedo` takes the step nearest a pure fifth; a
division whose fifth note names cannot follow (`8edo`) is refused, and in one where the chain of
fifths does not reach every step (`24edo`) the rest are written with steps (below), or as cents.

**Steps of a division.** In an equal division (`12edo`, `19edo`, `24edo`, `31edo` ...) `^` after a
letter is one step of the division up and `_` one down, as many as are written: `c^`, `c^^`, `d__`.
They stand where an accidental does and the two never meet (`c#^` is refused); a letter alone
sounds as its spelling does, the key's implied accidental included, and the steps go on from
there. So in `24edo`, `c c^ c^^ c^^^ d` are quarter tones up the whole tone, and `c^^` and `d__`
are one pitch; in `31edo` a step is 38.7 cents, in `19edo` 63.2, in `12edo` a semitone. They come
before the octave and the cents (`c^'`, `C^4/`, `c^%10`), a chord takes them (`<c^ e__>`), and the
notes print back as written. Under `meantone`, `pythagorean`, `just` and a Scala file there is no
step, and a note with one is an error.

In short: a tuning that is one fifth follows the spelling; every other tuning (`12edo`, `just`, a
`.scl` file) is a table of cents, one value per key, whatever the number of notes.

**A scale from a file.** A Scala file is also a scale: `D.slendro`, `C.pelog`, `C.partch` are keys
whose scale is the file's pitches, any number of them, from the tonic. `S[!K:D.slendro 1 2 3]` is
D and the next two steps (D, 64.4, 66.8), `D.slendro scale` writes them as notes with cents
(`[D4/4 E4%40 G4%-20 A4%20 C5%-40]`) and `'[0 2 4] D.slendro degrees` picks from them. Such a key has
no key signature: a letter takes no accidental from it. A scale of your own is a file
`name.scl` beside the music or in `tunings/`, and wins over one that comes with mu.

**The frequency of A.** `!a4:432` sets it, for 300 to 600 Hz. Unset, A stands at 440, or where a
tuning's `.kbm` puts it (`divine9`: 427.15); a written `!a4:` wins over both. Every pitched note
moves by the same amount, so a tuning keeps its intervals. Without a `.kbm` it is the
equal-tempered grid the tuning stands on that moves: under `just` on C, C is that of A = 432 and
A lies a just sixth above it.

**Reverb.** `!Reverb:0.8` (also `!reverb:`, `!R:`) sets how much of the synth's reverb a part gets,
0 dry to 1. It is sent as MIDI controller 91 with the note; unset, nothing is sent and the synth
keeps its own (0.31 on Gervill; FluidSynth adds next to none until told). It changes over time as
any setting does, `!Reverb:0.1<2:0.9`, read as each note starts. A voice's reverb is its channel's,
so a change also reaches the tail of the note before it.

**Chorus.** `!Chorus:0.5` (also `!chorus:`), 0 to 1, thickens a part with the synth's chorus; 0,
the default, is none. It is set and changes as reverb does. Gervill's effect is about three times as
strong as FluidSynth's.

**Vibrato.** `!Vibrato:0.5` (also `!vibrato:`), 0 to 1, how deep a part's notes waver; 0, the
default, is none. It is set and changes as reverb does, a whole note at a time, and drums take none.

**Expression and swells.** `!Expression:` (also `!expression:`), 0 to 1, is loudness that is
followed **while a note sounds**, where a dynamic is set once as the note starts: a ramp,
`!Expression:0.2<2:1`, grows through a held note and on across the notes after it. 1, the default, is
full, so it can only make a part quieter than its dynamic. `\swell` on a note or chord (`c1\swell`)
grows from half to full and back over that note, on top of the `!Expression:` in force. Under a tie
tied notes make one swell, whichever of them is marked (`c2\swell~ c2`: up through the first, down
through the second). A tie out of one `[ ]` into another is not followed: each side swells by
itself. Drums take neither. It needs a channel of the part's own: a part sharing one
(more parts than channels) plays level.

**The sustain pedal.** `!Pedal:1` (also `!pedal:`) puts it down and `!Pedal:0` lifts it; 0.5 and
up is down. Writing `!Pedal:1` again **changes** the pedal, as a pianist does at a new chord: it
lifts as that note starts and goes down again once the note sounds.

```
[!Pedal:1 <c e g>2 !Pedal:1 <d f a> !Pedal:1 <e g b> !Pedal:0 r]
```

The pedal moves where a note or a rest starts, and it is lifted when a voice ends or is stopped.
Drums take none.

**Sostenuto and soft pedal.** `!Sostenuto:1` holds the notes sounding where it is written, and
only those, until `!Sostenuto:0`; written again it lets them go and holds the new ones.
`!Soft:1` is the soft pedal (una corda).

```
[!Sostenuto:1 <C3 G3>1 C5/8 E5 G5 C6]  // the chord rings on under the short notes
[!Soft:1 c e g !Soft:0 c e g]
```

**The instrument's sound.** `!Brightness:`, `!Resonance:`, `!Attack:`, `!Decay:` and `!Release:`,
0 to 1, 0.5 the instrument's own. They and `!Soft:` are heard on Gervill; Fluidsynth ignores them
with the same soundfont.

**Pitch bend.** `!bend:1` bends a part up a semitone, `!bend:-2` down two, which is as far as it
goes. Like expression it is followed while a note sounds, so a ramp is a glide: `[!bend:0<1:2 c1]`
slides from c up to d. `c\bend:0.5` bends one note. On a note between the keys (`c%25`, a tuning
sent as bend) the two add.

**Glissando and portamento.** Both are written on the note where the slide starts, and go to the
next note of the same seq:

```
[c2\gliss e]          // c is held, c# d d# run over the last quarter of it, then e
[c1\gliss:1 G4]       // the run fills the whole note; above 0 up to 1
[c2\gliss:key G4]     // the notes of the key: c, d e f, then g
[c2\port e]           // the pitch slides up to e over the last quarter of the note
[c1\port:1 G4]        // over all of it; above 0 up to 1
[<c e>2\gliss <d f#>] // a chord: each note to its own
```

A portamento's target is not struck again: the sliding note sounds on through it, as a tied note
does (a target with an ornament or a glissando of its own is struck).

`\glissando` is `\gliss`, as LilyPond writes it. A rest or the end of the seq after the note means
no slide. A glissando plays separate notes; a portamento is the pitch wheel, so it reaches two
octaves, and a chord slides only when all its notes move as far (otherwise it is played without,
and says so). Drums take neither.

**Echo.** `!echo:0.3` (also `!Echo:`), in seconds, 0 to 2, repeats each note three times that
far apart, each at 0.6 of the loudness of the one before. It is read as the note starts, drums
have it too, and a tied note has none.

**How a tuning is sent.** A channel is retuned with the MIDI Tuning Standard's octave tuning, one
message, so a tuned part needs no channel of its own for each offset. Two spellings of one key
sounding at once (`<c# d&>` in meantone) take a channel each, the second by bend. A tuning that moves a key
more than 100 cents (`slendro`, `pelog`, a distant `!a4:`) is sent as pitch bend instead, as cents
on a note (`e%25`) always are. A synth that does not know the message plays those tunings untuned;
Gervill and FluidSynth know it.

**Fewer than twelve pitches** are laid on the keys: five on C D E G A and seven on the white keys
(counted from the table's start), any other number spread evenly. A key left out plays the pitch of
the mapped key below it. `S[ ]` plays the steps in turn under a key of the same shape:
`S[!K:C.pentatonic-major !tuning:slendro 1 2 3 4 5]`.

**A `.kbm` file** of the same name, Scala's keyboard mapping, says instead which key plays which
step: a map of twelve keys whose octave is the scale's (`x` leaves a key out). Its middle key then
starts the table, whatever the key of the music, and its reference key sounds at its reference
frequency; the range of keys it names is not used. It is a context setting,
so it is inherited, can change along a line and be set in `^{ }`. Every pitched note is tuned as it
plays, however it was written; drums are not, and the note itself (what words and printing see)
does not change. A tuning starts on the tonic of the key in force, which keeps its equal-tempered
pitch: under `!tuning:just`, E is 63.86 in C major and 64.04 in D major. `!tuning:just.D` starts it
on D whatever the key. Cents written on a note (`e%25`) are added to the tuned pitch.

**Key-implied accidentals.** A bare letter takes the accidental its key
implies, as on a real staff: under `!key:D.major`, `f` and `c` sound as
F# and C#. An accidental written on the note always wins. `!acc:explicit`
makes every bare letter natural instead (the importers write this, since
LilyPond and ABC text is literal); `!acc:implied` is the default. C major
implies nothing, so a piece without `!key:` is unaffected.

```mus
[!key:D.major f4 c d fn]    // F# C# D F
[!acc:explicit f4 c]        // F C
```

### Duration

```
4       quarter note (1/4)
8.      dotted eighth (3/16)
16..    double-dotted sixteenth
\longa  4 whole notes
\breve  2 whole notes
```

A note without a duration takes the previous one. A note value is a
power of two (`1 2 4 8 16 32 64 128`), dotted or not, or `\breve`/
`\longa`. A tuplet is a count before a group: `3:2[ c8 d e ]` is
three eighths in the time of two, `5:4[ c16 d e f g ]` five
sixteenths in the time of four. A single note can carry a factor of its
own, `*Ratio`, inherited by the following notes until a new duration is
written: `c8*2/3` is a triplet eighth.

```mus
[c4 d e f]                 // all quarters
[3:2[ c8 d e ] f4]        // an eighth-note triplet, then a quarter
[c8*2/3 d e f4]            // the same, as factors on the notes
```

### Articulation, ornaments, dynamics

```mus
[c4-. d-> e-_ f\staccato]         // shorthand -. -> -_ ..., or named
[c4\trill d\mordent e\fermata]     // ornaments
[c4 d\f e !vol:p< f g !vol:ff]    // a dynamic on one note; a crescendo
[c4\vol:80 d\pan:0.5]              // a modifier: any context key, on one note
```

- Shorthand articulations: `-.` `->` `-^` `-_` `-!` `-+` `--`. Named:
  `staccato`, `staccatissimo`, `tenuto`, `marcato`, `portato`, `accent`,
  `espressivo`.
- Ornaments (18): `prall`, `prallup`, `pralldown`, `upprall`,
  `downprall`, `prallprall`, `lineprall`, `prallmordent`, `mordent`,
  `upmordent`, `downmordent`, `trill`, `turn`, `reverseturn`,
  `shortfermata`, `fermata`, `longfermata`, `verylongfermata`. They're
  expanded into sub-notes at play time (`musics.domain.ornaments`), using
  the active key for scale-relative ones.
- A rest takes the four fermatas and nothing else (`r1\fermata`,
  `r4.\longfermata`): it is held 1½, 2, 3 or 4 times its written length, as a
  note is.
- A glued dynamic (`d\f`) is that note's own volume, like `d\vol:70`;
  the next note is back at the context's. A crescendo or decrescendo
  spans time, so it is an instruction: `!vol<` (toward whatever level
  comes next), `!vol:p<` (set p and start one), `!vol<2:ff` (timed).
- Tags after a note may repeat and come in any order; a tie `~` comes
  last.

### Chords, ties, slurs, tremolo

```mus
[<c e g>4 <d f# a>2.]      // chords: two or more pitches, one duration
[c4~ c8 d]                 // tie
[c4( d e f) g]             // slur
[c4:32 <c e>4:16]          // tremolo on a note or chord: 8, 16, 32, 64 or 128
[F3/1:7 | C4/2:m7 F3:7 | B&3/1:M7 | B3:d7 | G3:7.9-/B]   // chord symbols
```

- A note with a `:` quality is a chord: its root, then the quality.
  The qualities are LilyPond's chordmode words (`7`, `maj7`, `m7`,
  `dim7`, `aug`, `sus4`, `9`, `11`, `13`, ...) and the shorthand `m`
  minor, `M` major (`M` the triad, `M7`..`M13` the major-seventh
  chords), `d` diminished, `A` augmented, `s` suspended (`s` = `s4`).
  A bare number is dominant: `7` is C E G B♭.
- `.step` adds or alters a step, `^step` removes steps (`m7.5-`,
  `7.9+`, `9^3`); `/pitch` puts a chord tone in the bass, `/+pitch`
  adds one (`C4:7/E`).
- A chord symbol keeps the duration and the relative-pitch chain going,
  as a note does. A note without a quality stays a note; `:M` makes it
  a major triad.
- A chord prints with each tone spelled by its degree: the letter is the
  root's moved up `step - 1`, so `C4/1:7` is `<C4 E4 G4 B&4>1` (the seventh
  of C is a B, flat) and `C4/1:m7` is `<C4 E&4 G4 B&4>1`, not with sharps.

### Rests and drums

```mus
[r4 r]                     // rests; a bare r keeps the previous duration
[R1*4]                     // multi-measure rest: 4 bars of a whole note
[r1*4]                     // the same: a whole factor on a rest is R's *n
[x8\kick x x4\36 x]        // drum hits by name or MIDI number; a bare x is the previous drum
[x4\snare~ x8 x\kick]      // a tie: the snare is struck once, held a dotted quarter
[x8\kick,clap x x\42]      // layered: one stroke sounds every key listed
```

A drum's key is inherited like a duration: `x` plays the drum before it
(the first `x` of a piece, with none before, plays key 35). A tied drum
(`~`, last, as on a note) is struck once: the next drum, if it has the
same key, isn't struck and only adds its length, across a bar line too.
A drum with several keys (`x8\36,39`) is one stroke sounding all of
them on the drum channel; a bare `x` after it repeats the whole layer.

`R` also works without a duration (`R`, `R*4`): it then takes one bar's
length from the active `Meter`.

### Bar lines

```mus
[c4 d e f | g a b c' || c1]
```

`|` to `||||` are zero-duration markers. At playback each one fires a
`musics.conductor` `:mark` signal (its pipe count 1–4), a cue you can
schedule actions on. A run of several (`c4 | | d4`) is legal.

## 3. Instructions

`!` followed by a name, with no spaces inside:

```mus
[!mf !f c4 d]                        // a dynamic (a named constant)
[!vol:80 !pan:-0.5 c4]               // key:value, any context key
[!i:40 c4]                           // an instrument (a MIDI program)
[!i:seashore c1 d\i:birdTweet]       // or its General MIDI name, camelCase
[!i:sea c1 d\i:vib]                  // or its short name (vib the vibraphone; a drum's vib is the vibraslap)
[!kit:brush x8\sna x\hhc]            // the drum kit: standard room power electronic tr808 jazz brush orchestra sfx, or a number
[!i:40,73,0 c4 d]                    // several: each note played by all three
[c4\i:40,73 d]                       // on one note: c by two instruments, d as before
[!K:C.major !K:F#.dorian c4]         // a key: a tonic, # or &, and a scale (!K:, also !Key: !key: !k:)
[!key:B&.minor !key:d.harmonic-minor c4]
[!tempo:120 c4]                      // tempo in BPM (a quarter note)
[!tempo:3/8=90 c4]                   // note value = BPM (a dotted quarter at 90)
[!tempo:4.=90 c4]                    // the same, the note value dotted
[!allegro !marciaModerato c4]        // named tempo markings
[!Meter:7/8 c4]                      // a meter
[!Meter:"7/8(2+2+3)" c4]             // a meter with explicit grouping
[!M:223 c8]                          // a meter as the factors of its pulses: 2x2x3 eighths (12/8)
[!M:232 c8]                          // the same length grouped otherwise; !M:2232/16 sixteenths
[!swing c8 d e f]                    // swung eighths, the off-beat late (0.6)
[!swing:0.7 !swingUnit:16 c16 d e f] // the long note's share of a pair; sixteenths
[!straight !shuffle c8 d]            // 0.5 straight; !shuffle 2/3, a triplet feel
[!laidBack c16 d e f]                // weak places a little late (!groove:0.5)
[!groove:-0.3 c16 d e f]             // pushed: a little early
[!accent:metric c8 d e f g a b c]    // each note weighed by its level in the bar (by the meter)
[!accent:barlow c8 d e f g a b c]    // by Barlow's finer ranking, every pulse its own weight
[!accent:agogic !accentDepth:1 c16 d8 e4]   // or by its length; how much, 0..1 (0.5)
[!left !center !right c4]            // panning
[!/mf c4]                            // invalidate: clear a value set here
[partial 8 c8 | c4 d e f]           // a pickup: the first bar is an eighth
```

`!tempo:`, `!Tempo:` and `!T:` are the same key; every context key has
short aliases (see `musics.common.context-keys`). A `TempoMark` (`3/8=90`, `4.=90`) is
converted to quarter-note BPM when parsed. Only an instrument takes a list
(`!i:40,73`, or `\i:40,73` on one note): the note sounds once per
instrument, each instrument on its own MIDI channel. The full list of named
constants is `musics.common.music-data/instruction-context`.

`!cresc` is `!vol<`, and `!dim` or `!decresc` is `!vol>`: from the level in force, gradually to the
next one written (`!p c !cresc d e !ff f`). With no level after it, nothing changes. `!far` is
wetter and softer (`!Reverb:0.8 !Expression:0.6`), `!near` drier and full (`!Reverb:0.1
!Expression:1`); both leave the dynamic as written. `!recede` moves gradually that way and
`!approach` the other, each to the next mark that sets them (`!recede c d e !far f`).

### Ramps

A ramp moves a value over time. The direction (`<` up, `>` down) follows
the key name directly; an optional curve letter follows the direction
(`l` linear, the default; `s` smooth; `i` ease-in; `o` ease-out):

```mus
[!vol< c4 d !vol:ff e f]           // open-ended: ramps to the next value set
[!vol<s c4 d !vol:p e]             // with a curve
[!vol<16:ff c4 d e f]              // timed: over 16 (whole notes) to ff
[!vol<s:16:ff c4 d e f]            // timed, with a curve
[!vol:mf< c4 d !vol:ff e]          // set a value and start a ramp from it
[!vol:45<4:90 c4 d e f]            // a value and its timed ramp, one instruction: 45, then over 4 to 90
[!vol:45@2<14/4:90 c4 d e f]       // the same from two whole notes on: time right after the value
```

The time of an instruction, `@t` in whole notes, comes right after the value and before the
mark, in every form: `!vol:50@1<`, `!vol:45@2<14/4:90`. A value with its ramp starts from a number or a
dynamic mark, for any key written `!key:value` (not `!key:` for a tonic, and not a tempo mark).

The timed form's duration is a whole-note count, a product (`16*4`) or
a ratio (`16/1`); its target a dynamic mark or a number.

## 4. Commands

Backslash-prefixed, LilyPond-style.

```mus
[transpose c d [ c4 e g ]]                   // shift by the interval c -> d
[retrograde [ c4 d e f ]]                    // backwards (also retrograde [ … ])
[transpose 5 [ c4 d e ]]                     // transpose by 5 semitones
repeat 2 [c4 d e f]
repeat 4 [c8 d]
repeat 2 [c4 d] volta [e2]
repeat 3 [c4 d] volta [[e2] [f2]]  // several endings
repeat tremolo 4 [c16 d]                     // measured tremolo
repeat ~ [c4 d]                              // endlessly
repeat 2 [c4 d] volta [[e2] [f2]]            // with endings
[c4 $ d e DS f]                              // plays c d e d e f
[c4 d Fine e DC]                             // plays c d e c d
[c4 Coda d e DC Coda f]                      // plays c d e c f
[c4 d | ./. | e]                             // plays c d c d e
[grace c16 d4 acciaccatura e16 f4 afterGrace g4 a16]
```

- `transpose` and the row forms take an `OpBody` `[ ]` body. It's spliced
  into the parent, never registered as a part of its own. Neither
  reaches into a part referenced inside that body.
- `repeat` (`repeat 2 [ ]`, or `repeat tremolo 8 [ ]`) and its endings, `volta`, take a
  `Sequence` body, kept as a real container that an `Iterator` replays
  on each pass.
- A volta's endings follow LilyPond: every pass is followed by an
  ending, the last pass by the last one, the passes before it by the
  ones before, the earliest passes sharing the first. One ending
  follows every pass; several are written one bracket each inside the
  volta's, `volta [[e2] [f2]]`.
- `repeat ~` repeats endlessly and takes no `volta`.
- Jump marks sit inside a sequence and take no time: `$` the segno,
  `DS` and `DC` the jump back to it or to the sequence's start, `Fine`
  where the return pass stops, `Coda` twice (the return pass leaves at
  the first for the second). `./.` plays the bar before it once more,
  and stands alone in its bar: a bar line before it, a bar line or the
  end after it. A return pass goes on past its jump without taking it
  again; marks that can't be played are an error.
- Grace notes take two elements: `grace`, `acciaccatura`,
  `appoggiatura` and `slashedGrace` put the grace note first,
  `afterGrace` the main note first.

## 5. Variables

A variable is mu's: `'name value :=` binds, a backslash references:

```mus
'motif [c4 d e f] :=
[piano: \motif g a \motif]
```

- The reference splices the notes in flat, as direct siblings. An
  instruction inside the definition (`!f`, `c4\f`) takes effect at the
  reference and continues past it.
- A variable must be bound before it's referenced: the literals are
  read up to each `:=`, just before that part runs; a later binding of
  the same name replaces it from then on. An unbound reference is an
  error at its own line and column.
- Definitions are only allowed at the top level, never inside a bracket.
- A name is letters, digits and underscores, but not an ornament name or
  a command word (`trill`, `transpose`, `repeat`, …), so `\trill` always
  means the ornament.
- Variables persist across `parse` calls in the same session.

## 6. Comments

```mus
[c4 d e f]      // a line comment, to the end of the seq
/* a block
   comment */
```

Both are grammar rules (`Comment`), allowed wherever whitespace is; the
walker drops them.

## 7. What a program may contain at the top level

A program's top level holds containers, notes, `repeat` and variable
definitions. Instructions, references and `transpose`/the row forms/grace
commands are not allowed bare at the top level, because they'd write
into `:ROOT`, the read-only defaults. A bare note is wrapped in its own
one-note sequence, so `c4\f` at the top level is fine; a bare `repeat`
is wrapped the same way, so it gets an id of its own to play. Two bare
notes (`c4 d4`) are two separate sequences; group them with `[ ]`.

## 8. The walker

How the parse tree becomes the flat repo — the build state, the handler
per node type — is stage 2 of `doc/md/walk-through.md`.

## 9. Errors

A parse failure is reported with the source line, a caret under the
position, the tokens that were expected, and the line and column:

```
-- Parse error --- line 1, column 5 --
|
|  c4 d !
|      ^
|
|  Expected one of:
|    * pitch letter
|    * name
|    * duration (e.g. 4, 8., 16..)
------------------------------------------
```

mu prints its own form of this report; `read-domain` throws it.
