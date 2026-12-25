# Changelog

All notable changes to Kodo Music. The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and
the versions follow [Semantic Versioning](https://semver.org/).

The notes that the app shows, in Portuguese, are in [release-notes/pt-BR](release-notes/pt-BR).

## [Unreleased]

### Added

- "Fechar player", in the player of the main screen: stops the song or video, also in the TV, and takes the player and the
  notification away. Nothing comes back in the next launch. The player appears again with the next song.
- YouTube beside YouTube Music, and the first choice. The button with the screen icon, at the top, goes from one to the
  other. In YouTube the tabs are home, videos, Shorts, liked, playlists and live. "Baixadas" is only in YouTube Music,
  because only songs are kept on the phone.
- Video screen, for videos and for songs ("Ver vídeo"): play, 10 seconds back or forward, position, volume, full screen and
  resolution, automatic or chosen from the ones of each video. One finger up brings the next video and down the previous
  one, also with TalkBack. Leaving the screen or the app keeps the sound and only turns the picture off.
- "Assistir na TV", in the video screen: shows the video in a TV of the same Wi-Fi (DLNA), from the same moment and with the
  queue. The button says when it is connecting and connected, and then disconnects or changes the TV without searching
  again. The player of the main screen also says which TV it is. The control of the TV and the phone both pause,
  seek and change the volume. For the other TVs there is a shortcut to the screen mirroring of Android.
- Shorts skipped quickly, several at once, open without a long wait: the addresses of the next five are asked in advance.
- A media server that does not answer is left after 1.5 s instead of 2.5 s, and after 0.8 s in videos.
- Broadcasts also go to the TV, in one resolution. After a pause they come back at the present.
- "Desativar vídeo nas músicas", in the settings: songs are only heard. The videos of YouTube keep their picture.
- The app opens in the tab and in the search that were open.
- Assistant "Kodo", turned on in the settings. The button "Falar com o Kodo" of the main screen listens to one order
  without the name, also with the assistant off. "Toque", "procure", "encontre" and many other ways to ask work the same,
  and the first playlist of the search plays when none has that name. It understands orders in Brazilian Portuguese: songs,
  artists and playlists by name, next and previous song or playlist, a song by its number, pause, volume, shuffle and
  more. It also works with the screen off, and after the name alone it waits for the order. See
  [docs/assistant.md](docs/assistant.md).
- "Igualar o volume das músicas", in the settings and on from the start: turns down the songs recorded too loud, by what
  YouTube says of each one, as its own players do. No song is turned up. Songs already downloaded play as before.

### Changed

- "Ao vivo", in YouTube, shows what is on now in the channels of the person and the broadcasts that YouTube recommends, of
  any subject, and then the others. They open in the video screen. In YouTube Music the tab still has only music.
- The buttons of 10 seconds have the number in the icon, and the name of the app no longer breaks in two lines beside a long
  account name.
- Dragging up brings the next song and down the previous one, with one finger in the gesture area or two anywhere: the
  same directions as in the videos. It was the opposite.
- Songs play in Opus, as in YouTube Music, whenever YouTube offers it: the treble no longer sounds watery or with holes as in
  the AAC used until now. Downloads are still AAC, which every player opens.
- The search starts with the official songs of YouTube Music, and not with everything on YouTube, where many copies sent by
  other people have poor sound. Those come only after the last official song.
- The second row of filters of the search is gone: the tabs "Músicas" and "Playlists" already say what to look for.
- With the button "Falar com o Kodo", the name of a song or artist is enough: "Djavan" plays without a verb.
- The assistant plays the official songs of YouTube Music before the playlists made by other people, which often hold copies
  with poor sound. "As melhores da..." and "as mais tocadas do..." ask for the songs of that artist.
- The player no longer has the "Parar" button, which did almost the same as pausing. By voice, "encerra" still ends the
  playback and its notification.
- With the search box empty, "Músicas" shows the songs recommended to the connected account instead of an empty list.

### Fixed

- The app could close when a video still loading was sent to the TV.
- When YouTube asks for a login and the account opens the video, it comes in one file with picture and sound. The TV now
  plays it too, in 360p, instead of "Este vídeo não pode ir para a TV" for every video.
- A long video, as a film of one hour, now opens in the TV, and in seconds. The app made about a thousand small requests
  before sending it and YouTube refused them; now it makes about fifty.
- The list of TVs opens in about one and a half seconds, instead of three and a half, and always in the same order.
- "Este vídeo não pode ir para a TV" is only said of a video that cannot. When it was the internet, the app says so and the
  video stays in the phone at the same moment.
- A video is no longer called a song: the position bar, the next and previous buttons, the gesture area, the errors and the
  messages of liking and adding to a playlist say "vídeo" for videos.
- When the system ended the app while it played, it came back to the start of the song instead of the same moment.
- A song or video could wait up to a minute when the answer of YouTube never came. After 8 seconds it is asked once more.
- Foreign names that the recognizer writes as they sound, such as "lediga ga" or "giule bi", were refused although YouTube
  Music had found the artist. The assistant now accepts what the search corrected when its first songs agree.
- By voice, a pause after "toca a música" went on with the music, and one after "toca a playlist" skipped to the next
  playlist. The assistant now waits for the rest of the order, and longer for who speaks slowly.
- The assistant ignored a whole order when the recognizer wrote "touca" or "procuro" instead of "toca" or "procura". It now
  takes them as what was asked, and also looks for the verb in the other readings of the recognizer.
- After clearing the search box, "Playlists" and "Músicas" still showed the last search. They now show what is of the
  account.
- A song could take more than 10 seconds to start when a connection to the audio server was not answered. The player now
  gives up on it after 2.5 seconds for each address and asks again at once, with the usual patience for slow networks.
- When an audio server stopped answering, a song could stay silent for minutes, or be skipped. The player now goes on from
  the second server that the address itself names, and the library no longer takes silence for a refusal.
- On a weak network a song could cut many times in a row. The player now keeps at least a minute ready, and after running
  out it waits for 4 seconds of sound instead of 1.5.
- "Previous" went back two songs on Bluetooth speakers that send the button twice, such as the Echo.

## [1.2.0] - 2026-12-24

### Added

- "Ao vivo" tab with what YouTube is broadcasting now: radios, stations of artists from YouTube Music and concerts.
  Each page brings another kind of music, and the search finds broadcasts while this tab is open.

### Changed

- Live broadcasts no longer appear in any list of songs, nor in the queue saved by older versions. The ones found in the
  home list, the liked songs and the playlists come first in the "Ao vivo" tab.
- The tabs have icons, broadcasts have their own badge, and the player shows a drawing while there is no cover.
- Going back to a tab shows its list at once for five minutes. Tapping the open tab loads it again, and so do likes,
  changes to playlists and another account.
- Gestures work without being set up: two fingers on any phone, and the gesture area on Realme, Oppo and OnePlus or
  whenever a screen reader is on.
- Live broadcasts cannot be selected or downloaded and are not kept as the last queue.

### Removed

- Settings the app now decides by itself: audio quality, which had a single choice, downloads at the same time, always
  two, and hiding the YouTube Music filter.
- The choice of gestures in the settings, and with it the mode that changed tracks with the volume keys.

### Fixed

- When YouTube first offers a song at 70 kbps or less, the download asks for the usual 128 kbps before accepting it.
- Broadcasts, and sometimes songs, that YouTube refused until a login now play with the connected account.
- When something does not play, the player says why, such as the need to connect an account.
- A broadcast started up to one hour in the past. It now plays the present moment, also after a pause, a call or a
  failure of the network.

## [1.1.0] - 2026-12-24

### Added

- Songs of a downloaded playlist can be removed from the phone. A file used by another playlist stays.
- Downloaded playlists can be renamed or removed from the phone, in their options.
- Downloaded playlists are shown side by side with their covers, which also show up offline.
- The notice of finished downloads can be closed when songs failed.

### Fixed

- Videos made for kids play and download. YouTube refuses them to most of its own apps.
- Dialogs with long texts show all of their buttons.

## [1.0.1] - 2026-12-24

### Fixed

- The update check works when GitHub refuses its API because many people share an internet address.

### Changed

- The test channel is the default.

### Security

- The published app writes nothing to the log, and has no debug leftovers nor paths of the computer that built it.

## [1.0.0] - 2026-12-24

First public version. Before it, the app was called Music Lite and had private versions up to 1.4.0.

### Added

- Tab for downloaded playlists, with their number of songs. They play offline in the same screen of any other list.
- Songs already on the phone play from the file everywhere and are not downloaded again, including those of older
  versions.
- Self-update from GitHub Releases, with release notes, progress, and stable and test channels.
- Light equalizer with a limiter for Bluetooth speakers, TVs and cables, which can be turned off.
- Suggestions from the search history, voice search and search filters.
- Downloads that resume, retry and continue in the background, and a choice of folder.
- Settings for gestures, simultaneous downloads and Wi-Fi only.
- Gesture area for phones that do not deliver the two-finger gesture.
- The name of the connected account at the top of the screen.

### Changed

- The name is now Kodo Music. The account, the settings and the songs are kept.
- A paused song continues only when it is played again while still the current one. When the queue reaches it from
  another song, it starts from the beginning.
- The next song starts loading before its time, and the buffers are longer.
- Every tab fits on the screen, and short screens show more songs.

### Fixed

- The fixed volume gain could distort loud songs.
