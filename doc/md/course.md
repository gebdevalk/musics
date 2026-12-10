# The musics course

A course in three levels for a musician who does not program. It
assumes you read music and know your theory; it explains the program,
never the music.

| Level | For whom | You will be able to |
|---|---|---|
| [1. Beginner](course-1-beginner.md) | You have never used the program | write melodies, chords, parts and drums as text; play, store and save them; render a MIDI file; find your way in the window |
| [2. Intermediate](course-2-intermediate.md) | You can write music in it | transpose, invert, repeat and shift music with words; set feel and instruments; write drum grooves as patterns; take a phrase apart; play and change voices live; import LilyPond, ABC and GUIDO |
| [3. Pro](course-3-pro.md) | You want the program to make material | build rhythms and melodies from rules, put them on notes, write words of your own, steer them by settings while they sound, make counterpoint and basses, compose a piece as processes |

Each lesson is short, has examples to type, and ends with exercises and
folded answers. Every example in a box that shows an answer (a line
starting with `→`) was run against the program when the course was
written. The ones without an answer make sound, so only you can check them.

## How to use it

- Keep mu open next to the page. Type each example; do not paste a whole page.
- A line in a box is typed at the `mu` prompt. mu answers `ok` and keeps the
  result on its pile; a `→` line is what `.` would print (`.` prints and drops
  the top, `.s` shows the whole pile).
- When `.` prints something you did not expect, that is the lesson:
  read what it printed. It prints your music back in full, so you can see
  what it understood.
- `help`, `words`, `"word" see` and the Tab key are always there.

## Before you start

Install and sound: [setup](setup.md) (the Gervill sound needs nothing;
Fluidsynth is optional and fuller). Then start with
[level 1](course-1-beginner.md).

## Beside the course

[cheat sheet](cheat-sheet.md) (the signs on one page),
[parsing](parsing.md) (the full notation),
[instruments](instruments.md) (instrument and drum names),
[mu words](mu-words.md) (every word),
[algorithm cookbook](algo-cookbook.md) (58 recipes).
