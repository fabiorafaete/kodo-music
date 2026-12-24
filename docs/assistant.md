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
   window to speak.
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

What is on the phone answers first. If nothing reaches 0.8, the playlists of the account, YouTube Music songs and
playlists are asked together, for at most 8 seconds each, and the best one from 0.48 on plays. A song found alone is followed
by others of its artist. When no playlist has a name like the one that was said, the first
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
  python train.py fit WORK ../../app/src/main/assets/kodo.bin
  ```

Measured on a computer with synthetic voices kept out of the training, half of them with other speech around, and 14.5
hours of speech and music without the name:

| Name with | Heard |
|---|---|
| no music | 76 % |
| music 10 dB below the voice | 61 % |
| music 5 dB below | 49 % |
| music as loud as the voice | 33 % |

These numbers are of the sure calls. The ones that need to be confirmed by the recognizer come on top of them and were
not measured. There was about one false call per hour (1.09; 0.84 in the half of the sounds that did not choose the threshold), and 4 %
of the phrases that sound like the name called it. "Kodo" alone is short: "Ei Kodo" was heard more often in an earlier
model. The threshold is `FALSE_CALLS_AN_HOUR` in `train.py`. In a
quiet room, without other speech, the whole engine heard 84 % of 396 calls: 95 % of the voices of the large set and only
62 % of the one Brazilian voice kept out. Real voices were not measured. On a Realme with Android 15,
the feature extractor took 14 % of one small core with continuous sound, and it rests in silence.

## Limits

- "Kodo próxima" without a pause is heard much less than with one: the training only had the name said alone.
- Android only opens the microphone with the app on the screen. If the system ends the service, it comes back the next
  time the app opens.
- Only one common app hears the microphone at a time. During a call or a dictation the assistant hears silence.
- Music louder than the voice hides the name. There is no echo cancellation yet: with Bluetooth the delay between the
  player and the speaker is long and changes.
