//! One order for songs, artists, albums and playlists, on the phone and online, by how close they are to what was said.

use crate::text::keys;
use serde::{Deserialize, Serialize};
use strsim::jaro_winkler;

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Request {
    pub query: String,
    pub title: String,
    pub artist: String,
    /// The names of [`crate::intent::Kind`].
    pub kind: String,
    pub candidates: Vec<Candidate>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Candidate {
    pub title: String,
    pub artist: String,
    /// "song", "playlist", "album" or "artist".
    pub kind: String,
    /// Already on the phone: plays at once, without internet.
    pub local: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Ranked {
    pub index: usize,
    /// From 0 to 1: how much of what was said is there. The app compares this one with its limits.
    pub score: f64,
}

const LOCAL: f64 = 0.08;
const ASKED_KIND: f64 = 0.25;
const UNWANTED_VERSION: f64 = 0.10;
const SONG_FIRST: f64 = 0.05;
/// The services already order by relevance: enough to settle a tie, not to beat a better name.
const PER_PLACE: f64 = 0.004;
const FUZZY_FROM: f64 = 0.86;

const SMALL: &[&str] = &[
    "a", "o", "as", "os", "e", "de", "do", "da", "dos", "das", "em", "no", "na", "the", "of",
    "and", "um", "uma",
];
/// Common in titles of videos; says nothing about the song.
const NOISE: &[&str] = &[
    "official",
    "oficial",
    "video",
    "videoclipe",
    "clipe",
    "clip",
    "music",
    "audio",
    "lyrics",
    "lyric",
    "letra",
    "legendado",
    "hd",
    "4k",
    "hq",
    "feat",
    "ft",
    "part",
];
const VERSIONS: &[&str] = &[
    "karaoke",
    "cover",
    "remix",
    "instrumental",
    "playback",
    "slowed",
    "nightcore",
    "8d",
    "reaction",
    "aula",
    "tutorial",
];

/// The best first.
pub fn rank(request: &Request) -> Vec<Ranked> {
    let query = keys(&request.query);
    if query.is_empty() {
        return Vec::new();
    }
    let split = (keys(&request.title), keys(&request.artist));
    let mut found: Vec<(Ranked, f64)> = request
        .candidates
        .iter()
        .enumerate()
        .map(|(index, c)| {
            let score = closeness(&query, &split, c, &request.kind);
            let total =
                score + preference(&query, c, &request.kind) - PER_PLACE * index.min(20) as f64;
            (Ranked { index, score }, total)
        })
        .collect();
    found.sort_by(|a, b| b.1.total_cmp(&a.1));
    found.into_iter().map(|(ranked, _)| ranked).collect()
}

fn closeness(
    query: &[String],
    (title, artist): &(Vec<String>, Vec<String>),
    c: &Candidate,
    kind: &str,
) -> f64 {
    let c_title = keys(&c.title);
    let c_artist = keys(&c.artist);
    if kind == "artist" {
        // The name can also be only in the title: "Legião Urbana - Tempo Perdido".
        return coverage(query, &c_artist).max(0.95 * coverage(query, &c_title));
    }
    let all: Vec<String> = c_title.iter().chain(&c_artist).cloned().collect();
    let whole = (0.8 * coverage(query, &all) + 0.2 * precision(query, &c_title))
        .max(0.8 * coverage(query, &c_artist));
    if title.is_empty() || artist.is_empty() {
        return whole;
    }
    let by = (0.8 * coverage(artist, &c_artist) + 0.2 * precision(artist, &c_artist))
        .max(0.9 * coverage(artist, &c_title));
    let named =
        0.65 * (0.8 * coverage(title, &c_title) + 0.2 * precision(query, &c_title)) + 0.35 * by;
    whole.max(named)
}

fn preference(query: &[String], c: &Candidate, kind: &str) -> f64 {
    let mut extra = if c.local { LOCAL } else { 0.0 };
    match kind {
        "playlist" | "album" if c.kind == kind => extra += ASKED_KIND,
        // An album also answers who asked for a playlist, and the other way round, but later.
        "playlist" | "album" if c.kind != "song" => extra += ASKED_KIND / 2.0,
        "song" | "artist" if c.kind == "song" => extra += ASKED_KIND,
        "any" | "" if c.kind == "song" => extra += SONG_FIRST,
        _ => {}
    }
    let title = keys(&c.title);
    let live = |words: &[String]| {
        words.windows(2).any(|w| w[0] == "ao" && w[1] == "vivo")
            || words.iter().any(|w| w == "live")
    };
    let other_version = title
        .iter()
        .any(|w| VERSIONS.contains(&w.as_str()) && !query.contains(w))
        || (live(&title) && !live(query));
    if other_version {
        extra -= UNWANTED_VERSION;
    }
    extra
}

fn weight(word: &str) -> f64 {
    if SMALL.contains(&word) {
        0.15
    } else {
        (word.chars().count() as f64).sqrt()
    }
}

fn alike(a: &str, b: &str) -> f64 {
    if a == b {
        return 1.0;
    }
    let near = jaro_winkler(a, b);
    // Short words are too easy to mistake for others.
    if near >= FUZZY_FROM && a.chars().count().min(b.chars().count()) >= 4 {
        near * 0.95
    } else {
        0.0
    }
}

/// How much of `wanted` is in `there`.
fn coverage(wanted: &[String], there: &[String]) -> f64 {
    let total: f64 = wanted.iter().map(|w| weight(w)).sum();
    if total == 0.0 {
        return 0.0;
    }
    let got: f64 = wanted
        .iter()
        .map(|w| weight(w) * there.iter().map(|t| alike(w, t)).fold(0.0, f64::max))
        .sum();
    // The recognizer joins and splits words: "ana vitória" and "Anavitória".
    let glued = |words: &[String]| words.concat();
    let joined = alike(&glued(wanted), &glued(there)).max(
        there
            .iter()
            .map(|t| alike(&glued(wanted), t))
            .fold(0.0, f64::max),
    );
    (got / total).max(joined)
}

/// How much of the title was said: "Amor" is closer to "Amor" than to "Amor de mãe".
fn precision(said: &[String], title: &[String]) -> f64 {
    let useful: Vec<String> = title
        .iter()
        .filter(|w| !NOISE.contains(&w.as_str()))
        .cloned()
        .collect();
    coverage(&useful, said)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn c(title: &str, artist: &str, kind: &str, local: bool) -> Candidate {
        Candidate {
            title: title.into(),
            artist: artist.into(),
            kind: kind.into(),
            local,
        }
    }

    fn best(said: &str, candidates: Vec<Candidate>) -> (String, f64) {
        let command = crate::intent::parse(said);
        let kind = serde_json::to_value(command.kind)
            .unwrap()
            .as_str()
            .unwrap()
            .to_string();
        let query = if command.query.is_empty() {
            said.to_string()
        } else {
            command.query
        };
        let r = Request {
            query,
            title: command.title,
            artist: command.artist,
            kind,
            candidates,
        };
        let first = rank(&r)[0].clone();
        (
            format!(
                "{} / {}",
                r.candidates[first.index].title, r.candidates[first.index].artist
            ),
            first.score,
        )
    }

    #[test]
    fn title_and_artist_beat_the_same_title_of_another() {
        let list = || {
            vec![
                c("Evidências (Karaokê)", "Canta Brasil", "song", false),
                c("Evidências", "Ana Castela", "song", false),
                c(
                    "Evidências (Ao Vivo)",
                    "Chitãozinho & Xororó",
                    "song",
                    false,
                ),
                c("Sinônimos", "Chitãozinho & Xororó", "song", false),
            ]
        };
        let (name, score) = best("toca evidencias de chitaozinho e xororo", list());
        assert_eq!(name, "Evidências (Ao Vivo) / Chitãozinho & Xororó");
        assert!(score > 0.8, "{score}");
        assert_eq!(
            best("toca evidências", list()).0,
            "Evidências / Ana Castela"
        );
        assert_eq!(
            best("toca karaokê evidências", list()).0,
            "Evidências (Karaokê) / Canta Brasil"
        );
    }

    #[test]
    fn a_preposition_can_belong_to_the_name() {
        let (name, score) = best(
            "toca flor de lis",
            vec![
                c("Flor", "Lis Banda", "song", false),
                c("Flor de Lis", "Djavan", "song", false),
            ],
        );
        assert_eq!(name, "Flor de Lis / Djavan");
        assert!(score > 0.95);
    }

    #[test]
    fn the_phone_comes_first_only_when_as_good() {
        let both = || {
            vec![
                c("Tempo Perdido", "Legião Urbana", "song", false),
                c("Tempo Perdido", "Legião Urbana", "song", true),
            ]
        };
        let r = Request {
            query: "tempo perdido".into(),
            candidates: both(),
            ..Default::default()
        };
        assert_eq!(rank(&r)[0].index, 1);
        assert_eq!(
            best(
                "tempo perdido",
                vec![
                    c("Tempo", "Outro", "song", true),
                    c("Tempo Perdido", "Legião", "song", false)
                ]
            )
            .0,
            "Tempo Perdido / Legião"
        );
    }

    #[test]
    fn playlists_win_when_asked_and_songs_when_not() {
        let list = || {
            vec![
                c("Sertanejo", "Ana", "playlist", false),
                c("Sertanejo", "Zé", "song", false),
            ]
        };
        assert_eq!(
            best("toca a playlist sertanejo", list()).0,
            "Sertanejo / Ana"
        );
        assert_eq!(best("toca sertanejo", list()).0, "Sertanejo / Zé");
        assert_eq!(
            best(
                "toca viagem de carro",
                vec![
                    c("Viagem", "Zé", "song", false),
                    c("Viagem de carro", "Ana", "playlist", true)
                ]
            )
            .0,
            "Viagem de carro / Ana"
        );
    }

    #[test]
    fn mistakes_of_the_recognizer_are_forgiven() {
        assert!(
            best(
                "toca anavitória",
                vec![c("Trevo", "Ana Vitória", "song", false)]
            )
            .1 > 0.6
        );
        assert!(
            best(
                "toca Marília Mendonsa",
                vec![c("Infiel", "Marília Mendonça", "song", false)]
            )
            .1 > 0.6
        );
    }

    #[test]
    fn something_else_stays_below_the_limit() {
        assert!(
            best(
                "toca bohemian rhapsody",
                vec![c("Boate Azul", "Bruno e Marrone", "song", true)]
            )
            .1 < 0.4
        );
        assert!(
            best(
                "toca a playlist de forró",
                vec![c("Rock nacional", "Ana", "playlist", true)]
            )
            .1 < 0.4
        );
        assert!(rank(&Request::default()).is_empty());
        let r = Request {
            query: "de".into(),
            candidates: vec![c("", "", "", false)],
            ..Default::default()
        };
        assert_eq!(rank(&r)[0].score, 0.0);
    }

    #[test]
    fn songs_of_an_artist() {
        let list = vec![
            c("Roberto", "Outro", "song", false),
            c("Detalhes", "Roberto Carlos", "song", false),
        ];
        assert_eq!(
            best("toca músicas do roberto carlos", list).0,
            "Detalhes / Roberto Carlos"
        );
    }
}
