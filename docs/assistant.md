# The assistant "Kodo"

Voice control of the music, also with the screen off. It is off until the person turns on *Assistente Kodo* in the
settings. The button *Falar com o Kodo* of the main screen listens to one order without the name; with the assistant off,
the service and its microphone end after the answer.

It only looks after the music of this app. It answers no general questions, and never opens or asks the assistant of the
phone: `NOT_MUSIC` says so for what is clearly something else. Android only turns the voice into text.

## How a call works

1. **Waiting.** `AssistantService` keeps `Microphone` open: 16 kHz, mono, from the phone itself and never from a Bluetooth
   device, so the music stays in the quality of music (A2DP).
2. **The name.** `libkodovoice.so` looks at 80 ms at a time and answers whether "Kodo" was said: no, sure or perhaps.
   Sure is two steps in a row over the threshold. Perhaps is a little less than that, and also happens with other words
   and songs, so nothing changes, not even the volume, until the recognizer writes the name. If it does not in 4
   seconds, the call never happened. This is only done with the recognizer inside the phone: a doubt never leaves it.
3. **The order.** The music goes down to 15 % (`Ducking`). The last 1.5 seconds, with the name, and what comes next go to
   the speech recognizer of Android. "Kodo, próxima" is done at once. After "Kodo" alone, a short sound opens a
   window to speak. The recognizer also gets a list of foreign artists to expect (`InterfaceText.FOREIGN_NAMES`, Android
   13+); it may ignore it. When what was heard stops before the name ("toca a música", "toca as melhores da"), it listens once
   more, for at most 4 seconds if nothing is said, and joins the two parts (`OrderTiming.mayGoOn`).
4. **The answer.** The library turns the text into a command, `VoiceActions` does it, and the music gets its volume back,
   whatever happened. When the music itself is the answer, the assistant says nothing.

## Who does what

| Where | Class or module | Responsibility |
|---|---|---|
| Kotlin | `AssistantService` | Life of the microphone, notification and threads. |
| | `Microphone`, `SoundPipe` | Sound in, without creating objects while it waits. |
| | `OrderListener` | Speech recognizer of Android. |
| | `AssistantSession` | The steps of one call. No Android: tested. |
| | `VoiceActions`, `MusicFinder` | What each command does, and the search. No Android: tested. |
| | `VoiceEngine` | The only one that calls the native library. |
| Rust, folder `voice` | `mel`, `net`, `wake`, `engine` | The name, in 80 ms steps. |
| | `intent`, `text` | Brazilian Portuguese to commands. |
| | `rank` | One score for songs, artists and playlists. |

`intent`, `text` and `rank` know nothing about Android, so another app can use them.

## Privacy

- Before the name, the sound only passes through a buffer of 3 seconds in memory. It is never saved, logged or sent.
- What only sounds like the name is read by the recognizer inside the phone, and forgotten if it was not. Without that
  recognizer, it is ignored.
- After the name, it goes to the recognizer inside the phone when there is one (Android 12+). Otherwise the recognizer
  chosen in Android receives it, and it may use the internet.

## The search

What is on the phone answers first. If nothing reaches 0.8, the playlists of the account, the official
songs of YouTube Music and the playlists of other people are asked together, for at most 8 seconds each. The best one from
0.48 on plays, but the playlists of other people, which often hold copies with poor sound, only count when nothing else
reaches it, or when the person asks for a playlist or an album. When the names
are not alike but four of the first five songs share a title or an artist, the search corrected what was heard ("lediga ga")
and that is played. A song asked as a song never becomes a playlist. A song found
alone is followed by others of its artist; the name of an artist brings the songs of the search. When no playlist has a name like the one that was said, the first
one of the search plays, and the assistant says its name. A playlist that is not found gives way to the next one, and the assistant says so.

## The model

`app/src/main/assets/kodo.bin` has the window and bands of the sound, a feature extractor and a small classifier.

- The extractor is the `speech_embedding` of Google (Apache 2.0), as converted by
  [openWakeWord](https://github.com/dscripka/openWakeWord). `net.rs` computes only the new part of each step, with the
  same results.
- The classifier is ours. `voice/training` makes it again:
  ```
  python speech.py VOICES WORK/speech       # synthetic voices of Piper reading Brazilian phonemes
  python sounds.py DOWNLOADS WORK/sounds    # Brazilian speech of FLEURS and music of the Free Music Archive (CC BY)
  python train.py mix WORK FEATURES         # FEATURES: cargo build --release --example features
  python train.py fit WORK WORK/new.bin
  python train.py join WORK ../../app/src/main/assets/kodo.bin OLD.bin WORK/new.bin
  python train.py score WORK MODEL          # measures any model with the same sounds
  ```

The classifier is two networks side by side, and the answer is their average. The first learned from the name said alone, the
second also from the name with an order in the same breath ("Kodo próxima"), and from other words followed by an order.
Training only the second heard more of these, but fewer of the name alone. The first is the `kodo.bin` of the commit 4d90c99.

Measured on a computer with synthetic voices kept out of the training and 14.5 hours of speech and music without the name.
The numbers are the sure calls, and with the ones that the recognizer still has to confirm:

| Name with | alone, before | alone, now | with an order, before | with an order, now |
|---|---|---|---|---|
| no music | 72 % (82) | 73 % (81) | 33 % (53) | 55 % (67) |
| music 10 dB below the voice | 58 % (71) | 62 % (71) | 24 % (40) | 40 % (56) |
| music 5 dB below | 48 % (60) | 52 % (60) | 21 % (36) | 36 % (47) |
| music as loud as the voice | 32 % (43) | 35 % (44) | 15 % (26) | 25 % (36) |

There was about one false sure call per hour (0.96; 0.98 in the half of the sounds that did not choose the threshold), the same
as before; with music on, 0.4 instead of 0.7, but with only speech around, 10 in 4.4 hours instead of 7. About 4 doubts per hour are read by the recognizer. "Kodo" alone is short: "Ei
Kodo" was heard more often in an earlier model. The threshold comes from `FALSE_CALLS_AN_HOUR` in `train.py`. Real voices were
not measured.

On a Realme with Android 15, the feature extractor took 14 % of one small core with continuous sound, and it rests in silence.

## Limits

- "Kodo próxima" without a pause is heard less than with one.
- Android only opens the microphone with the app on the screen. If the system ends the service, it comes back the next
  time the app opens.
- Only one common app hears the microphone at a time. During a call or a dictation the assistant hears silence.
- Music louder than the voice hides the name. There is no echo cancellation yet: with Bluetooth the delay between the
  player and the speaker is long and changes.
