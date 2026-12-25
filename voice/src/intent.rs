//! What the person asked for, from what the speech recognizer wrote. Pure rules for Brazilian Portuguese: no network,
//! no model, the same answer every time.

use crate::text::{number, words, Word};
use serde::Serialize;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Action {
    /// Nothing was asked: only the name of the assistant, or silence.
    None,
    Play,
    /// Looks for [`Command::query`] only in the list that is playing.
    PlayHere,
    /// The song at position [`Command::number`] of the list that is playing.
    PlayItem,
    PlayLiked,
    PlayDownloaded,
    PlayRecommended,
    Next,
    Previous,
    NextPlaylist,
    PreviousPlaylist,
    Pause,
    Resume,
    Stop,
    Restart,
    SeekForward,
    SeekBack,
    VolumeUp,
    VolumeDown,
    /// [`Command::number`] from 0 to 100.
    VolumeSet,
    ShuffleOn,
    ShuffleOff,
    NowPlaying,
    Like,
    Download,
    Cancel,
    AssistantOff,
    Help,
    /// A question or an order that is not about the music of the app, such as the time or a phone call.
    NotMusic,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Kind {
    Any,
    Song,
    Playlist,
    Artist,
    Album,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Command {
    pub action: Action,
    pub kind: Kind,
    /// What to look for, as the person said it.
    pub query: String,
    /// "Evidências" and "Chitãozinho" of "Evidências de Chitãozinho". Empty without an artist.
    pub title: String,
    pub artist: String,
    /// Position, times, seconds or percent, as the action says.
    pub number: u32,
    /// The name of the assistant was written, or a word it is often taken for, followed by a clear order.
    pub named: bool,
}

impl Command {
    fn new(action: Action) -> Self {
        Command {
            action,
            kind: Kind::Any,
            query: String::new(),
            title: String::new(),
            artist: String::new(),
            number: 0,
            named: false,
        }
    }

    fn with(action: Action, number: u32) -> Self {
        Command {
            number,
            ..Self::new(action)
        }
    }
}

/// The recognizer gives several readings, the most likely first. Another one only wins when the first is a loose keyword
/// and the other is a command: "próxima" is often written as a similar name. The name counts in any of them.
pub fn parse_best<S: AsRef<str>>(readings: &[S]) -> Command {
    let parsed: Vec<_> = readings
        .iter()
        .map(|r| parse_with_verb(r.as_ref()))
        .collect();
    let named = parsed.iter().any(|(c, _)| c.named);
    let loose = |a: Action| matches!(a, Action::Play | Action::None);
    let best = match parsed.first() {
        None => Command::new(Action::None),
        Some((first, said_verb)) if !loose(first.action) || *said_verb => first.clone(),
        Some((first, _)) => parsed
            .iter()
            .map(|(c, _)| c)
            .find(|c| !loose(c.action))
            // "Touca Djavan" says nothing, but "toca Djavan" is there too.
            .or_else(|| {
                parsed
                    .iter()
                    .find(|(c, said_verb)| *said_verb && c.action == Action::Play)
                    .map(|(c, _)| c)
            })
            .unwrap_or(first)
            .clone(),
    };
    Command { named, ..best }
}

pub fn parse(text: &str) -> Command {
    parse_with_verb(text).0
}

/// The command, and whether a verb said it was to play something.
fn parse_with_verb(text: &str) -> (Command, bool) {
    let all = with_playlist(words(text));
    let said = without_name(&all);
    let order = |said: &[Word], named: bool| {
        let (command, clear) = parse_said(without_courtesy(said));
        (Command { named, ..command }, clear)
    };
    let is_name = |w: &Word| NAMES.contains(&w.key.as_str());
    let removed = &all[..all.len() - said.len()];
    if removed.iter().any(is_name) {
        return order(said, true);
    }
    // "e quando", "ei todo": it was the name if what comes next is clearly an order.
    if removed.len() == 2 {
        let (command, clear) = order(said, false);
        let named = clear && !said.is_empty();
        return (Command { named, ..command }, clear);
    }
    // The name alone at the beginning may be written as a real word, which may also begin a song: "Todo Azul do Mar".
    // It is the name when nothing comes next, or when what comes next is clearly an order.
    if let Some((first, rest)) = said.split_first() {
        if removed.is_empty() && MISHEARD_ALONE.contains(&first.key.as_str()) {
            let (command, clear) = order(rest, !rest.is_empty());
            if rest.is_empty() || clear {
                return (command, clear);
            }
        }
    }
    let (command, clear) = order(said, false);
    // With music on, the recognizer may write some of the lyrics before the name.
    if !clear {
        if let Some(at) = said.iter().rposition(is_name) {
            return order(&said[at + 1..], true);
        }
    }
    (command, clear)
}

/// One word for the ways the recognizer writes "playlist": "playliste", "pleilist", "play list". "Lista de reprodução" is the
/// same thing.
fn with_playlist(all: Vec<Word>) -> Vec<Word> {
    let is_one = |key: &str| {
        key.len() >= 7
            && key.starts_with('p')
            && ["playlist", "playliste"]
                .iter()
                .any(|p| strsim::damerau_levenshtein(key, p) <= 2)
    };
    let mut out: Vec<Word> = Vec::with_capacity(all.len());
    let mut at = 0;
    while at < all.len() {
        let key = |i: usize| all.get(at + i).map_or("", |w| w.key.as_str());
        let size = if key(0) == "playlists" {
            0
        } else if is_one(key(0)) {
            1
        } else if ["play", "plei"].contains(&key(0)) && ["list", "liste", "lista"].contains(&key(1))
        {
            2
        } else if key(0) == "lista"
            && key(1) == "de"
            && (key(2) == "reproducao" || key(2) == "musicas" && OF.contains(&key(3)))
        {
            3
        } else {
            0
        };
        if size == 0 {
            out.push(all[at].clone());
        } else {
            out.push(Word {
                raw: "playlist".into(),
                key: "playlist".into(),
            });
        }
        at += size.max(1);
    }
    out
}

fn parse_said(said: &[Word]) -> (Command, bool) {
    if said.is_empty() {
        return (Command::new(Action::None), false);
    }
    let keys: Vec<&str> = said.iter().map(|w| w.key.as_str()).collect();
    if let Some(command) = volume(&keys)
        .or_else(|| seek(&keys))
        .or_else(|| position(&keys))
        .or_else(|| fixed(&keys))
    {
        return (command, true);
    }
    if is_not_music(&keys) {
        return (Command::new(Action::NotMusic), true);
    }
    play(said, &keys)
}

/// How requests that are not for a music player begin. Whole beginnings, and not only "quem" or "que": "Quem de Nós Dois"
/// is a song. With a verb, as in "toca vai chover", it is always a song.
const NOT_MUSIC: &[&[&str]] = &[
    &["que", "horas"],
    &["que", "dia", "e"],
    &["qual", "a", "previsao"],
    &["qual", "e", "a", "previsao"],
    &["previsao", "do", "tempo"],
    &["como", "esta", "o", "tempo"],
    &["como", "esta", "o", "clima"],
    &["vai", "chover"],
    &["qual", "a", "capital"],
    &["qual", "e", "a", "capital"],
    &["quem", "descobriu"],
    &["quem", "inventou"],
    &["quem", "foi"],
    &["quem", "ganhou"],
    &["quanto", "e"],
    &["quanto", "custa"],
    &["quanto", "vale"],
    &["quantos", "anos"],
    &["onde", "fica"],
    &["liga", "para"],
    &["liga", "pra"],
    &["ligar", "para"],
    &["ligar", "pra"],
    &["ligue", "para"],
    &["ligue", "pra"],
    &["me", "conta", "uma"],
    &["conta", "uma", "piada"],
    &["me", "lembra", "de"],
    &["me", "lembre", "de"],
    &["me", "acorda"],
    &["me", "acorde"],
];
const NOT_MUSIC_VERBS: &[&str] = &[
    "abre", "abra", "abrir", "coloca", "coloque", "bota", "bote", "poe", "cria", "crie", "define",
    "defina", "ativa", "ative", "programa", "programe", "manda", "mande", "envia", "envie",
];
const NOT_MUSIC_THINGS: &[&str] = &[
    "alarme",
    "despertador",
    "lembrete",
    "timer",
    "temporizador",
    "cronometro",
    "mensagem",
    "email",
    "google",
    "whatsapp",
    "youtube",
    "instagram",
    "facebook",
    "camera",
    "calculadora",
    "agenda",
    "navegador",
];

fn is_not_music(keys: &[&str]) -> bool {
    if NOT_MUSIC.iter().any(|p| keys.starts_with(p)) {
        return true;
    }
    let Some((verb, rest)) = keys.split_first() else {
        return false;
    };
    let thing = rest.iter().find(|k| !ARTICLES.contains(k));
    NOT_MUSIC_VERBS.contains(verb) && thing.is_some_and(|t| NOT_MUSIC_THINGS.contains(t))
}

const GREETINGS: &[&str] = &[
    "ei", "hey", "hei", "ey", "e", "eh", "ai", "oi", "ok", "ola", "rei", "a", "o",
];
const NAMES: &[&str] = &[
    "kodo", "codo", "koto", "coto", "kodu", "codu", "kodou", "koda", "godo", "kondo", "condo",
    "coudo", "kodor",
];
/// The recognizer knows no "Kodo" and writes real words. They only count right after a clear greeting.
const MISHEARD: &[&str] = &[
    "todo", "corpo", "couro", "cobro", "copo", "coro", "doido", "code", "cod", "gordo", "kobo",
];

const MISHEARD_ALONE: &[&str] = &[
    "todo", "toda", "quando", "corpo", "couro", "cobro", "copo", "coro", "doido", "code", "cod",
    "gordo", "kobo", "codigo", "conto", "como", "corro", "colo", "coco", "cobra", "pode", "cordo",
    "comodo", "rodo", "lodo", "modo", "podo", "acordo", "corda",
];

fn without_name(said: &[Word]) -> &[Word] {
    let key = |i: usize| said.get(i).map_or("", |w| w.key.as_str());
    if NAMES.contains(&key(0)) {
        return &said[1..];
    }
    if GREETINGS.contains(&key(0)) && NAMES.contains(&key(1)) {
        return &said[2..];
    }
    // "Ei Kodo", which also calls, is often written as "e quando": nobody starts a request of music with these words.
    if ["e", "ei", "hey"].contains(&key(0)) && key(1) == "quando" {
        return &said[2..];
    }
    if ["ei", "hey", "hei", "ey"].contains(&key(0)) {
        return if MISHEARD.contains(&key(1)) {
            &said[2..]
        } else {
            &said[1..]
        };
    }
    said
}

const COURTESY_BEFORE: &[&[&str]] = &[
    &["por", "favor"],
    &["por", "gentileza"],
    &["voce", "pode"],
    &["voce", "poderia"],
    &["pode"],
    &["poderia"],
    &["agora"],
    &["entao"],
];
const COURTESY_AFTER: &[&[&str]] = &[
    &["por", "favor"],
    &["por", "gentileza"],
    &["pra", "mim"],
    &["para", "mim"],
    &["pra", "gente"],
    &["ai"],
    &["agora"],
    &["ja"],
    &["logo"],
    &["obrigado"],
    &["obrigada"],
];

fn without_courtesy(mut said: &[Word]) -> &[Word] {
    let same = |part: &[Word], phrase: &[&str]| {
        part.len() == phrase.len() && part.iter().zip(phrase).all(|(w, p)| w.key == *p)
    };
    while let Some(p) = COURTESY_BEFORE
        .iter()
        .find(|p| said.len() > p.len() && same(&said[..p.len()], p))
    {
        said = &said[p.len()..];
    }
    while let Some(p) = COURTESY_AFTER
        .iter()
        .find(|p| said.len() > p.len() && same(&said[said.len() - p.len()..], p))
    {
        said = &said[..said.len() - p.len()];
    }
    said
}

fn volume(keys: &[&str]) -> Option<Command> {
    const UP: &[&str] = &[
        "aumenta", "aumente", "aumentar", "sobe", "suba", "subir", "levanta", "mais",
    ];
    const DOWN: &[&str] = &[
        "diminui", "diminua", "diminuir", "abaixa", "abaixe", "abaixar", "baixa", "baixe",
        "baixar", "reduz", "reduza", "menos",
    ];
    const SOUND: &[&str] = &["volume", "som"];
    // Only words of volume: "Aumenta o som" is a command, "Aumenta que isso aí é rock and roll" is a song.
    const AROUND: &[&str] = &[
        "o",
        "a",
        "do",
        "da",
        "de",
        "no",
        "na",
        "em",
        "pela",
        "para",
        "pra",
        "ao",
        "um",
        "pouco",
        "pouquinho",
        "musica",
        "bem",
        "muito",
        "coloca",
        "coloque",
        "bota",
        "bote",
        "poe",
        "ponha",
        "deixa",
        "deixe",
        "por",
        "cento",
        "e",
        "mais",
        "menos",
    ];
    const TOP: &[&str] = &["maximo", "toda", "tudo"];
    let known = |k: &str| {
        [UP, DOWN, SOUND, AROUND, TOP]
            .iter()
            .any(|set| set.contains(&k))
            || k == "minimo"
            || k == "metade"
    };
    let digits: Vec<&str> = keys
        .iter()
        .copied()
        .filter(|k| !known(k) || *k == "um")
        .collect();
    let has_sound = keys.iter().any(|k| SOUND.contains(k));
    let up = keys.iter().any(|k| UP.contains(k));
    let down = keys.iter().any(|k| DOWN.contains(k));
    let has_verb_only = keys.len() == 1
        && [
            "aumenta", "aumente", "abaixa", "abaixe", "diminui", "diminua",
        ]
        .contains(&keys[0]);
    if !has_sound && !has_verb_only {
        return match keys {
            ["mais", "alto"] | ["mais", "alto", _] | ["fala", "mais", "alto"] => {
                Some(Command::new(Action::VolumeUp))
            }
            ["mais", "baixo"] | ["mais", "baixo", _] => Some(Command::new(Action::VolumeDown)),
            ["tira", "o", "mudo"] => Some(Command::with(Action::VolumeSet, 50)),
            ["mudo"] | ["silencio"] | ["fica", "mudo"] | ["muta"] => {
                Some(Command::with(Action::VolumeSet, 0))
            }
            _ => None,
        };
    }
    let spoken: Vec<&str> = keys
        .iter()
        .copied()
        .skip_while(|k| known(k) && number(&[k]).is_none())
        .take_while(|k| !["por", "%"].contains(k))
        .collect();
    let amount = number(&spoken);
    let unknown = digits.iter().any(|k| number(&[k]).is_none());
    if unknown {
        return match keys {
            ["tira" | "corta" | "desliga", "o", "som"] => Some(Command::with(Action::VolumeSet, 0)),
            _ => None,
        };
    }
    if keys.iter().any(|k| TOP.contains(k)) {
        return Some(Command::with(Action::VolumeSet, 100));
    }
    if keys.contains(&"minimo") {
        return Some(Command::with(Action::VolumeSet, 10));
    }
    if keys.contains(&"metade") {
        return Some(Command::with(Action::VolumeSet, 50));
    }
    if let Some(n) = amount
        .filter(|_| !keys.ends_with(&["um", "pouco"]) && !keys.ends_with(&["um", "pouquinho"]))
    {
        // From 0 to 10, as in other assistants, unless a percentage was said.
        let percent = if n <= 10 && !keys.contains(&"cento") {
            n * 10
        } else {
            n
        };
        return Some(Command::with(Action::VolumeSet, percent.min(100)));
    }
    match (up, down) {
        (true, false) => Some(Command::new(Action::VolumeUp)),
        (false, true) => Some(Command::new(Action::VolumeDown)),
        _ => None,
    }
}

/// "avança trinta segundos", "volta um minuto".
fn seek(keys: &[&str]) -> Option<Command> {
    let (verb, rest) = keys.split_first()?;
    let action = match *verb {
        "avanca" | "avance" | "avancar" | "adianta" | "adiante" | "adiantar" | "pula" | "pule" => {
            Action::SeekForward
        }
        "volta" | "volte" | "voltar" | "retrocede" | "retroceda" | "recua" | "recue" => {
            Action::SeekBack
        }
        _ => return None,
    };
    let (unit, amount) = rest.split_last()?;
    let scale = match *unit {
        "segundo" | "segundos" => 1,
        "minuto" | "minutos" => 60,
        _ => return None,
    };
    let amount = match amount {
        ["em" | "uns" | "mais", rest @ ..] => rest,
        all => all,
    };
    Some(Command::with(action, number(amount)?.saturating_mul(scale)))
}

/// "pula para a música cinco", "toca a terceira música", "pula duas músicas".
fn position(keys: &[&str]) -> Option<Command> {
    const GO: &[&str] = &[
        "pula", "pule", "pular", "vai", "va", "ir", "toca", "toque", "tocar", "poe", "coloca",
        "coloque", "bota", "volta", "volte",
    ];
    const JOIN: &[&str] = &["para", "pra", "a", "o", "na", "no", "ate"];
    const ITEM: &[&str] = &["musica", "faixa", "numero", "cancao"];
    let rest = &keys[keys.iter().take_while(|k| GO.contains(k)).count()..];
    if let ([verb], [amount @ .., "musicas" | "faixas"]) = (&keys[..keys.len() - rest.len()], rest)
    {
        let times = number(amount)?;
        return match *verb {
            "pula" | "pule" | "pular" => Some(Command::with(Action::Next, times)),
            "volta" | "volte" => Some(Command::with(Action::Previous, times)),
            _ => None,
        };
    }
    let rest = &rest[rest.iter().take_while(|k| JOIN.contains(k)).count()..];
    let named = rest.iter().take_while(|k| ITEM.contains(k)).count();
    let place = if named > 0 {
        number(&rest[named..])
    } else {
        match rest {
            ["ultima", "musica" | "faixa"] => Some(u32::MAX),
            [nth, "musica" | "faixa" | "cancao"]
            | [nth, "musica" | "faixa", "da", "playlist" | "lista"] => crate::text::ordinal(nth),
            _ => None,
        }
    }?;
    (place > 0).then(|| Command::with(Action::PlayItem, place))
}

/// Commands without anything to look for. The small words do not change them.
fn fixed(keys: &[&str]) -> Option<Command> {
    const SMALL: &[&str] = &[
        "o", "a", "os", "as", "um", "pra", "para", "me", "esta", "essa", "este", "esse", "isso",
        "do", "da", "no", "na", "em", "de", "dessa", "desta", "desse", "deste", "nessa", "nesta",
        "musica", "faixa", "cancao",
    ];
    // At the start it is not a small word: "para a música" is an order to stop.
    let kept: Vec<&str> = keys
        .iter()
        .enumerate()
        .filter(|(i, k)| *i == 0 && **k == "para" || !SMALL.contains(k))
        .map(|(_, k)| *k)
        .collect();
    let kept: Vec<&str> = if kept.is_empty() { keys.to_vec() } else { kept };
    let phrase = kept
        .iter()
        .map(|k| same_verb(k))
        .collect::<Vec<_>>()
        .join(" ");
    use Action::*;
    let action = match phrase.as_str() {
        "proxima" | "proximo" | "proximas" | "prox" | "pula" | "pula uma" | "avanca"
        | "avanca uma" | "passa" | "toca proxima" | "vai proxima" | "pula proxima"
        | "passa proxima" | "avanca proxima" | "coloca proxima" | "seguinte" | "outra"
        | "toca outra" | "coloca outra" | "muda" | "vai frente" | "next" => Next,
        "anterior" | "anteriores" | "volta" | "volta uma" | "toca anterior" | "volta anterior"
        | "vai anterior" | "coloca anterior" | "retorna" => Previous,
        "proxima playlist"
        | "toca proxima playlist"
        | "pula playlist"
        | "pula proxima playlist"
        | "vai proxima playlist"
        | "passa proxima playlist"
        | "avanca proxima playlist"
        | "muda playlist"
        | "outra playlist"
        | "toca outra playlist"
        | "coloca outra playlist"
        | "avanca playlist"
        | "playlist seguinte" => NextPlaylist,
        "playlist anterior"
        | "volta playlist"
        | "toca playlist anterior"
        | "volta playlist anterior"
        | "vai playlist anterior" => PreviousPlaylist,
        "pausa" | "da pausa" | "da uma pausa" | "da pause" | "espera" | "para" | "para toca"
        | "para som" | "para com" => Pause,
        "continua"
        | "volta toca"
        | "continua tocando"
        | "continua toca"
        | "despausa"
        | "play"
        | "da play"
        | "solta som"
        | "solta"
        | "toca"
        | "toca onde parou"
        | "continua onde parou"
        | "segue"
        | "segue tocando" => Resume,
        "encerra" | "encerra tudo" | "para tudo" | "para vez" | "desliga" | "desliga som"
        | "encerra player" | "encerra reproducao" | "stop" => Stop,
        "recomeca" | "repete" | "toca novo" | "toca novamente" | "comeca novo" | "volta comeco"
        | "volta inicio" | "toca comeco" | "toca inicio" | "mais uma vez" | "toca mais uma vez" => {
            Restart
        }
        "aleatorio"
        | "modo aleatorio"
        | "ordem aleatoria"
        | "ativa aleatorio"
        | "ativa modo aleatorio"
        | "toca aleatorio"
        | "toca modo aleatorio"
        | "toca ordem aleatoria"
        | "embaralha"
        | "embaralha playlist"
        | "embaralha musicas"
        | "mistura musicas"
        | "shuffle" => ShuffleOn,
        "desliga aleatorio"
        | "tira aleatorio"
        | "desliga modo aleatorio"
        | "tira modo aleatorio"
        | "sem aleatorio"
        | "ordem normal"
        | "toca ordem"
        | "toca ordem normal"
        | "desembaralha" => ShuffleOff,
        "qual" | "qual e" | "qual nome" | "qual e nome" | "qual tocando" | "qual ta tocando"
        | "tocando" | "ta tocando" | "que e" | "que tocando" | "que ta tocando" | "que toca"
        | "quem canta" | "quem ta cantando" | "quem cantando" | "quem e cantor" | "quem e"
        | "diz nome" | "fala nome" => NowPlaying,
        "curte" | "gostei" | "eu gostei" | "favorita" | "adiciona curtidas"
        | "adiciona favoritas" | "adiciona favoritos" | "coloca curtidas" => Like,
        "baixa" | "faz download" | "download" | "salva" | "salva celular" | "baixa celular" => {
            Download
        }
        "cancela" | "deixa" | "deixa la" | "nada" | "esquece" | "nao" | "nao e nada" => Cancel,
        "desliga assistente" | "desliga microfone" | "desliga kodo" | "para ouvir"
        | "para escutar" => AssistantOff,
        "ajuda" | "me ajuda" | "comandos" | "quais comandos" | "quais sao comandos"
        | "que voce faz" | "que voce sabe faz" | "que posso falar" | "que posso dizer"
        | "que eu posso falar" => Help,
        // "para" is also a preposition ("para sempre"): only what was asked to stop counts.
        "para reproducao" | "para video" | "para com isso" => Pause,
        other if other.starts_with("pausa ") => Pause,
        _ => return liked_or_downloaded(&kept),
    };
    // "pula" and "volta" say how many times.
    let times = u32::from(matches!(action, Next | Previous));
    Some(Command::with(action, times))
}

/// One form for the ways to say the same order: "toque", "tocar" and "reproduza" are "toca".
fn same_verb(word: &str) -> &str {
    match word {
        "toque" | "tocar" | "reproduz" | "reproduza" | "reproduzir" => "toca",
        "coloque" | "colocar" | "bota" | "bote" | "botar" | "poe" | "ponha" => "coloca",
        "pule" | "pular" => "pula",
        "avance" | "avancar" | "adianta" | "adiante" => "avanca",
        "passe" | "passar" => "passa",
        "va" | "ir" => "vai",
        "mude" | "mudar" | "troca" | "troque" | "trocar" => "muda",
        "volte" | "voltar" => "volta",
        "retorne" | "retornar" => "retorna",
        "pause" | "pausar" | "pausei" => "pausa",
        "espere" | "esperar" => "espera",
        "pare" | "parar" => "para",
        "continue" | "continuar" | "retoma" | "retome" | "retomar" => "continua",
        "encerre" | "encerrar" | "fecha" | "feche" => "encerra",
        "recomece" | "recomecar" | "reinicia" | "reinicie" | "reiniciar" => "recomeca",
        "repita" | "repetir" => "repete",
        "embaralhe" | "embaralhar" => "embaralha",
        "misture" | "misturar" => "mistura",
        "desembaralhe" | "desembaralhar" => "desembaralha",
        "ative" | "ativar" | "liga" | "ligue" | "ligar" => "ativa",
        "desativa" | "desative" | "desativar" | "desligue" | "desligar" => "desliga",
        "tire" | "tirar" => "tira",
        "curta" | "curtir" => "curte",
        "favorite" | "favoritar" => "favorita",
        "adicione" | "adicionar" => "adiciona",
        "baixe" | "baixar" => "baixa",
        "faca" | "fazer" => "faz",
        "salve" | "salvar" => "salva",
        "cancele" | "cancelar" => "cancela",
        "esqueca" | "esquecer" => "esquece",
        "lista" | "playliste" => "playlist",
        other => other,
    }
}

fn liked_or_downloaded(kept: &[&str]) -> Option<Command> {
    const START: &[&str] = &[
        "toca",
        "toque",
        "tocar",
        "coloca",
        "coloque",
        "bota",
        "bote",
        "poe",
        "ponha",
        "reproduz",
        "reproduza",
        "quero",
        "ouvir",
        "escutar",
        "abre",
        "abra",
    ];
    const OWN: &[&str] = &[
        "minhas", "meus", "minha", "todas", "musicas", "playlist", "lista", "que", "eu", "ja",
    ];
    let rest = &kept[kept.iter().take_while(|k| START.contains(k)).count()..];
    let rest: Vec<&str> = rest.iter().copied().filter(|k| !OWN.contains(k)).collect();
    let started = rest.len() < kept.len();
    let action = match rest.as_slice() {
        ["curtidas" | "favoritas" | "favoritos" | "curti" | "gosto" | "gostei"] if started => {
            Action::PlayLiked
        }
        ["curtidas"] => Action::PlayLiked,
        ["baixadas" | "baixados" | "downloads" | "baixei"] => Action::PlayDownloaded,
        ["celular"] | ["offline"] | ["sem", "internet"] if started => Action::PlayDownloaded,
        ["recomendadas" | "recomendacoes" | "sugestoes"] => Action::PlayRecommended,
        ["qualquer"] | ["qualquer", "coisa"] | ["alguma"] | ["alguma", "coisa"] | ["algo"]
            if started =>
        {
            Action::PlayRecommended
        }
        // "toca uma música", "toca músicas"
        ["uma"] | ["umas"] if started => Action::PlayRecommended,
        [] if kept.len() > 1 && kept.contains(&"musicas") && !kept.contains(&"playlist") => {
            Action::PlayRecommended
        }
        _ => return None,
    };
    Some(Command::new(action))
}

const PLAY: &[&str] = &[
    "toca",
    "toque",
    "tocar",
    "reproduz",
    "reproduza",
    "reproduzir",
    "bota",
    "bote",
    "botar",
    "coloca",
    "coloque",
    "colocar",
    "poe",
    "ponha",
    "por",
    "procura",
    "procure",
    "procurar",
    "busca",
    "busque",
    "buscar",
    "pesquisa",
    "pesquise",
    "pesquisar",
    "roda",
    "rode",
    "inicia",
    "inicie",
    "abre",
    "abra",
    "abrir",
    "ouvir",
    "escutar",
    "encontra",
    "encontre",
    "encontrar",
    "acha",
    "ache",
    "achar",
    "localiza",
    "localize",
    "localizar",
    "procurr",
    "procur",
    "rodar",
    "iniciar",
    "comeca",
    "comece",
    "comecar",
    "solta",
    "solte",
    "soltar",
    "ouve",
    "ouca",
    "escuta",
    "escute",
    "play",
];
/// How the recognizer writes "toca" and "procura" when they are said fast or softly. Only where the verb would be.
const HEARD_AS_PLAY: &[&str] = &[
    "touca", "toka", "toco", "toqui", "tocou", "toquei", "procuro", "procurou", "busco", "pesquiso",
];
/// What people say before the verb. They only count with a verb after them: "vamos ouvir" and not "Vamos Fugir".
const BEFORE_VERB: &[&[&str]] = &[
    &["me"],
    &["eu", "quero"],
    &["eu", "queria"],
    &["quero"],
    &["queria"],
    &["quero", "que", "voce"],
    &["eu", "quero", "que", "voce"],
    &["quero", "que"],
    &["eu", "quero", "que"],
    &["eu", "gostaria", "de"],
    &["gostaria", "de"],
    &["voce", "consegue"],
    &["consegue"],
    &["tenta"],
    &["tente"],
    &["da", "para"],
    &["da", "pra"],
    &["tem", "como"],
    &["ve", "se"],
    &["vamos"],
    &["bora"],
    &["deixa", "eu"],
];
/// What asks without a verb of music, when a kind comes next: "quero uma playlist", "tem a música".
const BEFORE_KIND: &[&[&str]] = &[
    &["eu", "quero"],
    &["eu", "queria"],
    &["quero"],
    &["queria"],
    &["eu", "preciso", "de"],
    &["preciso", "de"],
    &["voce", "tem"],
    &["tem"],
];
const WHICH: &[&str] = &[
    "primeira", "primeiro", "qualquer", "alguma", "algum", "outra", "outro",
];
const PLAYLIST: &[&str] = &["playlist", "playlists", "lista"];
const ARTICLES: &[&str] = &[
    "a", "o", "as", "os", "um", "uma", "umas", "uns", "aquela", "aquele", "minha", "essa",
];
const OF: &[&str] = &["de", "do", "da", "dos", "das"];

/// Where what was asked begins, and whether a verb asked for it.
fn after_verb(keys: &[&str]) -> (usize, bool) {
    let is_verb = |at: usize| {
        keys.len() > at + 1 && (PLAY.contains(&keys[at]) || HEARD_AS_PLAY.contains(&keys[at]))
    };
    let me = |at: usize| at + usize::from(keys.get(at) == Some(&"me"));
    let found = std::iter::once(0)
        .chain(
            BEFORE_VERB
                .iter()
                .filter(|p| keys.starts_with(p))
                .map(|p| me(p.len())),
        )
        .find(|&at| is_verb(at));
    let Some(verb) = found else {
        let at = BEFORE_KIND
            .iter()
            .filter(|p| keys.starts_with(p))
            .map(|p| p.len())
            .find(|&at| kind_at(keys, at).0 != Kind::Any);
        return (at.unwrap_or(0), false);
    };
    let mut at = verb + 1;
    // "procure por", "toca aí"
    if keys.len() > at + 1 && ["por", "ai"].contains(&keys[at]) {
        at += 1;
    }
    if keys.len() > at + 2 && ["pra", "para"].contains(&keys[at]) {
        // "toca para mim", "bota para tocar"
        if ["mim", "gente", "tocar", "ouvir"].contains(&keys[at + 1]) {
            at += 2;
        }
    }
    // "procure e toque"
    if keys.get(at) == Some(&"e") && is_verb(me(at + 1)) {
        at = me(at + 1) + 1;
    }
    (at, true)
}

/// Without what only says again to play it: "encontre X e toque", "coloca X para tocar", "a primeira que encontrar".
fn before_the_end(keys: &[&str], from: usize) -> usize {
    let mut end = keys.len();
    loop {
        let rest = &keys[from..end];
        let extra = match rest {
            [.., "para" | "pra", "tocar" | "ouvir" | "escutar"] => 2,
            [.., "para" | "pra", "eu", "ouvir" | "escutar"] => 3,
            [.., "que", "voce", "encontrar" | "achar" | "tiver"] => 3,
            [.., "que", "encontrar" | "achar" | "aparecer" | "tiver"] => 2,
            [.., "e", verb] if PLAY.contains(verb) => 2,
            [.., "e", verb, "ela" | "ele" | "essa" | "isso"] if PLAY.contains(verb) => 3,
            _ => 0,
        };
        if extra == 0 || extra >= rest.len() {
            return end;
        }
        end -= extra;
    }
}

fn play(said: &[Word], keys: &[&str]) -> (Command, bool) {
    let (at, verb) = after_verb(keys);
    let (said, keys) = if verb || at > 0 {
        let end = before_the_end(keys, at);
        (&said[..end], &keys[..end])
    } else {
        (said, keys)
    };
    let (end, here) = in_this_list(keys, at);
    let (mut kind, start) = kind_at(&keys[..end], at);
    if here && start < end {
        let command = Command {
            kind,
            query: join(&said[start..end]),
            ..Command::new(Action::PlayHere)
        };
        return (command, true);
    }
    if start >= end {
        // "toca uma música" or "toca uma playlist", without a name.
        let action = if kind == Kind::Playlist {
            Action::NextPlaylist
        } else {
            Action::PlayRecommended
        };
        return (Command::new(action), true);
    }
    if !verb && kind == Kind::Any && keys.last() != Some(&"playlist") {
        return (Command::new(Action::None), false);
    }
    // If "playlist" appears anywhere in the phrase (e.g. "toca rock playlist"),
    // treat the request strictly as a playlist search.
    let playlist_words = ["playlist", "playlists"];
    let filtered: Vec<Word>;
    let query_words = if keys[start..end].iter().any(|k| playlist_words.contains(k)) {
        kind = Kind::Playlist;
        filtered = said[start..end]
            .iter()
            .filter(|w| !playlist_words.contains(&w.key.as_str()))
            .cloned()
            .collect();
        &filtered[..]
    } else {
        &said[start..end]
    };
    let query = join(query_words);
    let (title, artist) = match kind {
        Kind::Any | Kind::Song | Kind::Album => split_artist(query_words),
        _ => Default::default(),
    };
    (
        Command {
            kind,
            query,
            title,
            artist,
            ..Command::new(Action::Play)
        },
        verb || kind != Kind::Any,
    )
}

fn in_this_list(keys: &[&str], from: usize) -> (usize, bool) {
    let end = match keys {
        [.., "nessa" | "nesta" | "dessa" | "desta", "playlist" | "lista"] => keys.len() - 2,
        [.., "na" | "da", "playlist" | "lista", "atual"] => keys.len() - 3,
        _ => return (keys.len(), false),
    };
    if end > from {
        (end, true)
    } else {
        (keys.len(), false)
    }
}

/// The kind the person named, and where the name begins.
fn kind_at(keys: &[&str], from: usize) -> (Kind, usize) {
    let skip =
        |at: usize, set: &[&str]| at + keys[at..].iter().take_while(|k| set.contains(k)).count();
    let mut article = skip(from, ARTICLES);
    // "a primeira playlist", "qualquer música do Djavan"
    if keys.get(article).is_some_and(|k| WHICH.contains(k))
        && keys
            .get(article + 1)
            .is_some_and(|k| PLAYLIST.contains(k) || ["musica", "cancao", "faixa"].contains(k))
    {
        article += 1;
    }
    let named = |at: usize| {
        let at = if let ["chamada" | "chamado" | "intitulada", ..] = &keys[at..] {
            at + 1
        } else {
            at
        };
        if let ["com" | "de" | "que", "nome" | "titulo", ..] = &keys[at..] {
            let at = at + 2;
            return if let ["de", ..] = &keys[at..] {
                at + 1
            } else {
                at
            };
        }
        at
    };
    let last = article + 1 >= keys.len();
    if let Some(at) = best_of(keys, article) {
        return artist_at(keys, at);
    }
    match keys.get(article).copied().unwrap_or("") {
        // "A Banda" is a song: nothing says which band.
        "artista" | "cantor" | "cantora" | "banda" | "dupla" | "grupo" | "album" | "disco"
        | "cd"
            if last =>
        {
            (Kind::Any, from)
        }
        "musica" | "cancao" | "faixa" | "som" => {
            let at = named(article + 1);
            // "uma música do Roberto Carlos": any song of the artist.
            if at < keys.len() && OF.contains(&keys[at]) {
                artist_at(keys, at + 1)
            } else {
                (Kind::Song, at)
            }
        }
        "musicas" | "cancoes" | "sucessos" | "hits" | "algo" => {
            let at = article + 1;
            if at < keys.len() && OF.contains(&keys[at]) {
                artist_at(keys, at + 1)
            } else {
                (Kind::Any, at)
            }
        }
        "playlist" | "playlists" | "lista" => {
            // "só de forró", "com músicas de forró": the name is what comes last.
            let mut at = skip(named(article + 1), OF);
            for set in [&["so"][..], &["com", "de"], &["musicas", "cancoes"]] {
                let next = skip(at, set);
                let more = keys
                    .get(next)
                    .is_some_and(|k| OF.contains(k) || *k == "com");
                // "playlist músicas para dormir" keeps its name.
                if next > at && next < keys.len() && (more || set[0] != "musicas") {
                    at = next;
                }
            }
            (Kind::Playlist, skip(at, OF))
        }
        "album" | "disco" | "cd" => (Kind::Album, skip(named(article + 1), OF)),
        "artista" | "cantor" | "cantora" | "banda" | "dupla" | "grupo" => {
            (Kind::Artist, article + 1)
        }
        // The article may belong to the name: "A Banda", "O Sol".
        _ => (Kind::Any, from),
    }
}

/// "as melhores da Ana Castela", "as músicas mais tocadas do Djavan": where the name of the artist begins.
fn best_of(keys: &[&str], from: usize) -> Option<usize> {
    let songs = |at: usize| {
        at + usize::from(matches!(
            keys.get(at),
            Some(&("musicas" | "cancoes" | "sucessos" | "hits"))
        ))
    };
    let at = songs(from);
    let at = match keys.get(at..)? {
        ["melhores" | "maiores", ..] => songs(at + 1),
        ["mais", "tocadas" | "ouvidas" | "famosas", ..] => at + 2,
        _ => return None,
    };
    (at + 1 < keys.len() && OF.contains(&keys[at])).then_some(at + 1)
}

const ARTIST_NOUNS: &[&str] = &["cantor", "cantora", "banda", "dupla", "grupo", "artista"];

fn artist_at(keys: &[&str], at: usize) -> (Kind, usize) {
    let noun = usize::from(keys.len() > at + 1 && ARTIST_NOUNS.contains(&keys[at]));
    (Kind::Artist, at + noun)
}

/// "[música] de [artista]". The last preposition separates them, unless the person named the artist ("da banda").
/// It may be wrong ("Flor de Lis"): the ranking also compares the whole name.
fn split_artist(name: &[Word]) -> (String, String) {
    let key = |i: usize| name.get(i).map_or("", |w| w.key.as_str());
    let inside = 1..name.len().saturating_sub(1);
    let sure = inside.clone().find(|&i| {
        OF.contains(&key(i)) && ARTIST_NOUNS.contains(&key(i + 1)) && i + 2 < name.len()
    });
    if let Some(i) = sure {
        return (join(&name[..i]), join(&name[i + 2..]));
    }
    match inside
        .rev()
        .find(|&i| OF.contains(&key(i)) || ["com", "by"].contains(&key(i)))
    {
        Some(i) => (join(&name[..i]), join(&name[i + 1..])),
        None => Default::default(),
    }
}

fn join(part: &[Word]) -> String {
    part.iter()
        .map(|w| w.raw.as_str())
        .collect::<Vec<_>>()
        .join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn all(action: Action, phrases: &[&str]) {
        for p in phrases {
            let got = parse(p);
            assert_eq!(got.action, action, "{p}: {got:?}");
        }
    }

    #[test]
    fn simple_orders_in_many_words() {
        use Action::*;
        all(
            Next,
            &[
                "próxima",
                "Próxima música",
                "pula",
                "pula essa música",
                "avança",
                "passa para a próxima",
                "toca a próxima música",
                "Ei Kodo, próxima por favor",
                "vai para a próxima",
                "muda a música",
                "outra música",
            ],
        );
        all(
            Previous,
            &[
                "volte",
                "volta",
                "anterior",
                "música anterior",
                "volta a música",
                "toca a anterior",
                "volta para a anterior",
            ],
        );
        all(
            NextPlaylist,
            &[
                "próxima playlist",
                "pula para a próxima playlist",
                "muda de playlist",
                "troca a playlist",
                "toca outra playlist",
            ],
        );
        all(
            PreviousPlaylist,
            &[
                "playlist anterior",
                "volta para a playlist anterior",
                "volta a playlist",
            ],
        );
        all(
            Pause,
            &[
                "pause",
                "pausa",
                "para a música",
                "pare a música",
                "para",
                "parar",
                "pare de tocar",
                "pode parar",
                "pausa aí",
            ],
        );
        all(
            Resume,
            &[
                "continua",
                "continue",
                "continuar a música",
                "volta a tocar",
                "dá play",
                "toca",
                "toque a música",
                "retomar",
            ],
        );
        all(Stop, &["encerrar", "para tudo"]);
        all(
            Restart,
            &[
                "repete",
                "toca de novo",
                "volta para o começo",
                "recomeça a música",
                "toca essa música de novo",
                "mais uma vez",
            ],
        );
        all(
            ShuffleOn,
            &[
                "aleatório",
                "ativa o modo aleatório",
                "embaralha",
                "toque em ordem aleatória",
                "embaralhar as músicas",
            ],
        );
        all(
            ShuffleOff,
            &[
                "desativa o modo aleatório",
                "tira do aleatório",
                "desliga o aleatório",
            ],
        );
        all(
            NowPlaying,
            &[
                "que música é essa",
                "qual é o nome dessa música",
                "o que está tocando",
                "quem canta essa música",
                "qual música está tocando",
            ],
        );
        all(
            Like,
            &["curtir essa música", "curte essa", "gostei dessa música"],
        );
        all(
            Download,
            &[
                "baixa essa música",
                "baixe a música",
                "faz o download da música",
            ],
        );
        all(Cancel, &["cancela", "deixa pra lá", "esquece"]);
        all(
            AssistantOff,
            &[
                "desativa o assistente",
                "desligar o microfone",
                "pare de ouvir",
            ],
        );
        all(
            Help,
            &["ajuda", "quais são os comandos", "o que você sabe fazer"],
        );
        all(
            None,
            &["", "ei kodo", "e quando", "Hey Codo", "Ei, todo", "Kodo"],
        );
    }

    #[test]
    fn volume_by_steps_and_by_value() {
        all(
            Action::VolumeUp,
            &[
                "aumenta o volume",
                "aumentar o som",
                "mais alto",
                "aumenta",
                "sobe o volume um pouco",
                "aumenta o volume um pouquinho",
            ],
        );
        all(
            Action::VolumeDown,
            &[
                "abaixa o volume",
                "diminui o som",
                "mais baixo",
                "baixa o volume",
                "abaixe um pouco o som",
            ],
        );
        for (said, percent) in [
            ("volume 5", 50),
            ("volume em 35 por cento", 35),
            ("volume cinco", 50),
            ("coloca o volume em trinta", 30),
            ("volume no máximo", 100),
            ("volume no mínimo", 10),
            ("volume 300", 100),
            ("mudo", 0),
            ("volume pela metade", 50),
            ("volume 5 por cento", 5),
            ("aumenta o volume para 80", 80),
            ("volume zero", 0),
            ("tira o som", 0),
        ] {
            assert_eq!(
                parse(said),
                Command::with(Action::VolumeSet, percent),
                "{said}"
            );
        }
        assert_eq!(
            parse("aumenta que isso aí é rock and roll").action,
            Action::None
        );
        assert_eq!(
            parse("toca aumenta que isso aí é rock and roll").action,
            Action::Play
        );
    }

    #[test]
    fn numbers_choose_a_song_or_a_time() {
        for (said, action, n) in [
            ("pula para a música 5", Action::PlayItem, 5),
            ("pula para a música número doze", Action::PlayItem, 12),
            ("toca a música vinte e dois", Action::PlayItem, 22),
            ("toca a terceira música", Action::PlayItem, 3),
            ("vai para a faixa 7", Action::PlayItem, 7),
            ("toca a última música", Action::PlayItem, u32::MAX),
            ("pula duas músicas", Action::Next, 2),
            ("volta 3 músicas", Action::Previous, 3),
            ("próxima", Action::Next, 1),
            ("avança 30 segundos", Action::SeekForward, 30),
            ("volta um minuto", Action::SeekBack, 60),
        ] {
            let got = parse(said);
            assert_eq!((got.action, got.number), (action, n), "{said}");
        }
        assert_ne!(parse("toca a música zero").action, Action::PlayItem);
    }

    #[test]
    fn searches_say_what_and_who() {
        for (said, kind, query, title, artist) in [
            ("Ei Kodo toque Evidências", Kind::Any, "Evidências", "", ""),
            (
                "toca Evidências de Chitãozinho e Xororó",
                Kind::Any,
                "Evidências de Chitãozinho e Xororó",
                "Evidências",
                "Chitãozinho e Xororó",
            ),
            (
                "toca a música Aquarela do cantor Toquinho",
                Kind::Song,
                "Aquarela do cantor Toquinho",
                "Aquarela",
                "Toquinho",
            ),
            ("playlist sertanejo", Kind::Playlist, "sertanejo", "", ""),
            ("toca a playlist de forró", Kind::Playlist, "forró", "", ""),
            ("toque a play list Viagem", Kind::Playlist, "Viagem", "", ""),
            (
                "coloca músicas do Roberto Carlos",
                Kind::Artist,
                "Roberto Carlos",
                "",
                "",
            ),
            (
                "toca uma música da banda Legião Urbana",
                Kind::Artist,
                "Legião Urbana",
                "",
                "",
            ),
            (
                "toca as melhores da Ana Castela",
                Kind::Artist,
                "Ana Castela",
                "",
                "",
            ),
            (
                "toca as músicas mais tocadas da cantora Ana Castela",
                Kind::Artist,
                "Ana Castela",
                "",
                "",
            ),
            (
                "toca as melhores músicas do Djavan",
                Kind::Artist,
                "Djavan",
                "",
                "",
            ),
            ("toca Melhores Amigos", Kind::Any, "Melhores Amigos", "", ""),
            ("toca as melhores", Kind::Any, "as melhores", "", ""),
            (
                "quero ouvir Tempo Perdido",
                Kind::Any,
                "Tempo Perdido",
                "",
                "",
            ),
            (
                "eu quero ouvir Tempo Perdido",
                Kind::Any,
                "Tempo Perdido",
                "",
                "",
            ),
            ("toca Legião Urbana", Kind::Any, "Legião Urbana", "", ""),
            (
                "toca o álbum Dois da Legião Urbana",
                Kind::Album,
                "Dois da Legião Urbana",
                "Dois",
                "Legião Urbana",
            ),
            ("procure por Asa Branca", Kind::Any, "Asa Branca", "", ""),
            (
                "toca para mim Asa Branca por favor",
                Kind::Any,
                "Asa Branca",
                "",
                "",
            ),
            ("toca volta", Kind::Any, "volta", "", ""),
            ("toca A Banda", Kind::Any, "A Banda", "", ""),
        ] {
            let got = parse(said);
            assert_eq!(
                (got.action, got.kind),
                (Action::Play, kind),
                "{said}: {got:?}"
            );
            assert_eq!(
                (&*got.query, &*got.title, &*got.artist),
                (query, title, artist),
                "{said}"
            );
        }
        assert_eq!(parse("Legião Urbana").action, Action::None);
        assert_eq!(parse("para sempre vou te amar").action, Action::None);
        assert_eq!(parse("pausa o vídeo").action, Action::Pause);
        assert_eq!(parse("para a reprodução").action, Action::Pause);
        for phrase in [
            "próximo",
            "próximas",
            "pula uma",
            "vai pra frente",
            "troca de música",
        ] {
            assert_eq!(parse(phrase).action, Action::Next, "{phrase}");
        }
        for phrase in ["voltar", "volta a música", "volta uma", "anteriores"] {
            assert_eq!(parse(phrase).action, Action::Previous, "{phrase}");
        }
    }

    #[test]
    fn searches_inside_the_playlist_and_own_lists() {
        for said in [
            "toca saudade nessa playlist",
            "toque saudade na playlist atual",
            "saudade nesta lista",
        ] {
            let got = parse(said);
            assert_eq!(
                (got.action, &*got.query),
                (Action::PlayHere, "saudade"),
                "{said}"
            );
        }
        all(
            Action::PlayLiked,
            &[
                "toca minhas músicas curtidas",
                "toca as curtidas",
                "toque as músicas que eu gosto",
                "toca minhas favoritas",
            ],
        );
        all(
            Action::PlayDownloaded,
            &[
                "toca as músicas baixadas",
                "toca as baixadas",
                "toca minhas músicas baixadas",
            ],
        );
        all(
            Action::PlayRecommended,
            &[
                "toca uma música",
                "toca músicas",
                "toca qualquer coisa",
                "toca as recomendadas",
                "toca alguma música",
            ],
        );
    }

    #[test]
    fn another_reading_only_replaces_a_loose_keyword() {
        assert_eq!(parse_best(&["Máxima", "próxima"]).action, Action::Next);
        assert_eq!(parse_best(&["toca Máxima", "próxima"]).query, "Máxima");
        assert_eq!(parse_best(&["pausa", "próxima"]).action, Action::Pause);
        assert_eq!(parse_best::<&str>(&[]).action, Action::None);
        assert_eq!(parse_best(&["toca Djavan", "Jávan"]).query, "Djavan");
    }

    #[test]
    fn the_name_alone_may_be_written_as_another_word() {
        all(
            Action::Next,
            &[
                "Kodo próxima",
                "todo próxima",
                "Quando, próxima música",
                "código próxima",
                "como próxima",
            ],
        );
        all(
            Action::None,
            &["Kodo", "todo", "quando", "Código", "Todo Azul do Mar"],
        );
        for (text, query) in [
            ("todo toca Evidências", "Evidências"),
            ("Kodo toca Todo Azul do Mar", "Todo Azul do Mar"),
            ("toca Como Nossos Pais", "Como Nossos Pais"),
        ] {
            assert_eq!(parse(text).query, query, "{text}");
        }
    }

    #[test]
    fn strange_text_never_panics() {
        for said in [
            "%%%",
            "de de de",
            "toca de",
            "a",
            "o",
            "volume",
            "pula para",
            "música",
            "playlist",
            "nessa playlist",
            "com nome",
            "toca a música com nome de",
            "ei",
            "🎵",
            "avança segundos",
            "toca por",
        ] {
            parse(said);
        }
    }

    fn asks(kind: Kind, query: &str, phrases: &[&str]) {
        let wrong: Vec<_> = phrases
            .iter()
            .map(|p| (p, parse(p)))
            .filter(|(_, c)| (c.action, c.kind, c.query.as_str()) != (Action::Play, kind, query))
            .map(|(p, c)| format!("{p}: {:?} {:?} {:?}", c.action, c.kind, c.query))
            .collect();
        assert!(wrong.is_empty(), "{wrong:#?}");
    }

    #[test]
    fn a_playlist_is_asked_in_many_ways() {
        asks(
            Kind::Playlist,
            "forró",
            &[
                "toque playlist de forró",
                "toque playliste de forró",
                "tocar a playlist de forró",
                "Kodo, procure playlist de forró",
                "procurar uma playlist de forró",
                "procurr playliste de forró",
                "encontre plalyliste de forró",
                "encontrar playlist de forró",
                "ache uma playlist de forró",
                "achar playlist forró",
                "localize a playlist forró",
                "busca pra mim uma playlist de forró",
                "me encontra uma playlist de forró",
                "procure e toque uma playlist de forró",
                "encontre uma playlist de forró e toque",
                "procura aí uma playlist de forró pra mim",
                "quero uma playlist de forró",
                "eu queria uma playlist de forró",
                "quero ouvir uma playlist de forró",
                "você consegue tocar uma playlist de forró",
                "dá para tocar uma playlist de forró",
                "tem alguma playlist de forró",
                "toque a primeira playlist de forró",
                "toque a primeira playlist de forró que encontrar",
                "toque qualquer playlist de forró",
                "toque uma playlist só de forró",
                "toque uma playlist com músicas de forró",
                "toque uma playlist de músicas de forró",
                "toque uma lista de reprodução de forró",
                "comece a playlist de forró",
                "rodar playlist de forró",
                "forró playlist",
                "toca play list de forró",
                "toca play liste de forró",
                "toca a pleilist de forró",
            ],
        );
    }

    #[test]
    fn a_song_is_asked_in_many_ways() {
        asks(
            Kind::Any,
            "Evidências",
            &[
                "toque Evidências",
                "tocar Evidências",
                "procure Evidências",
                "procurr Evidências",
                "encontre Evidências",
                "encontrar Evidências",
                "achar Evidências",
                "localiza Evidências",
                "me toca Evidências",
                "procure e toque Evidências",
                "encontre Evidências e toque",
                "encontra Evidências e coloca para tocar",
                "coloca Evidências para tocar",
                "bota pra tocar Evidências",
                "quero escutar Evidências",
                "tem como tocar Evidências",
                "consegue achar Evidências",
                "vamos ouvir Evidências",
                "solta Evidências",
                "ouça Evidências",
                "iniciar Evidências",
            ],
        );
        asks(
            Kind::Song,
            "Evidências",
            &[
                "procure a música Evidências",
                "encontre a música Evidências",
                "quero a música Evidências",
                "tem a música Evidências",
            ],
        );
        asks(
            Kind::Artist,
            "Djavan",
            &[
                "procure músicas do Djavan",
                "quero uma música do Djavan",
                "encontre algo do Djavan",
            ],
        );
    }

    #[test]
    fn new_ways_to_ask_do_not_take_other_orders_nor_names() {
        assert_eq!(parse("toca a primeira música").action, Action::PlayItem);
        assert_eq!(
            parse("toca a playlist músicas para dormir").query,
            "músicas para dormir"
        );
        assert_eq!(parse("toca Playback").query, "Playback");
        assert_eq!(parse("solta o som").action, Action::Resume);
        assert_eq!(parse("próxima playlist").action, Action::NextPlaylist);
        assert_eq!(parse("me ajuda").action, Action::Help);
        for (said, query) in [
            ("toca Vamos Fugir", "Vamos Fugir"),
            ("toca Tem Café", "Tem Café"),
            ("toca Primeira Vez", "Primeira Vez"),
            ("toca Procura-se", "Procura se"),
            ("toca Deixa Tocar", "Deixa Tocar"),
            ("toca Eu e Você", "Eu e Você"),
        ] {
            assert_eq!(parse(said).query, query, "{said}");
        }
        for lyrics in [
            "eu quero ser feliz",
            "tem dias que a gente",
            "quero te encontrar",
        ] {
            assert_eq!(parse(lyrics).action, Action::None, "{lyrics}");
        }
    }

    #[test]
    fn the_name_confirms_a_doubtful_call() {
        for said in [
            "Kodo",
            "ei Kodo",
            "codo próxima",
            "todo próxima",
            "e quando pausa",
            "ei todo toca Djavan",
        ] {
            assert!(parse(said).named, "{said}");
        }
        for lyrics in [
            "",
            "todo",
            "todo o meu amor",
            "quando a gente ama",
            "e quando",
            "volta",
            "toca a próxima",
            "ei amor",
        ] {
            assert!(!parse(lyrics).named, "{lyrics}");
        }
        let late = parse("não vá embora Kodo próxima");
        assert_eq!((late.action, late.named), (Action::Next, true));
        assert!(parse_best(&["próxima", "Kodo próxima"]).named);
        assert!(!parse_best::<&str>(&[]).named);
        // An order that is already clear is not cut by a word that looks like the name.
        assert_eq!(parse("toca Koda").query, "Koda");
    }

    #[test]
    fn a_verb_heard_wrong_still_asks_for_music() {
        for said in [
            "touca Ana Castela",
            "Kodo toco Ana Castela",
            "procuro Ana Castela",
            "eu quero que toque Ana Castela",
        ] {
            let got = parse(said);
            assert_eq!(
                (got.action, &*got.query),
                (Action::Play, "Ana Castela"),
                "{said}"
            );
        }
        let other = parse_best(&["roça Ana Castela", "toca Ana Castela"]);
        assert_eq!((other.action, &*other.query), (Action::Play, "Ana Castela"));
        // Without a verb in any reading, and with a song that begins like one.
        assert_eq!(parse_best(&["Ana Castela", "Ana"]).action, Action::None);
        assert_eq!(parse("tocando em frente").action, Action::None);
        assert_eq!(parse("toca Tocando em Frente").query, "Tocando em Frente");
        assert_eq!(parse("touca").action, Action::None);
    }

    #[test]
    fn natural_stop_and_pause_phrases_work() {
        for phrase in ["para", "pare", "para já", "para com isso", "pausa aí"] {
            assert_eq!(parse(phrase).action, Action::Pause, "{phrase}");
        }
        for phrase in [
            "para tudo",
            "para de vez",
            "desliga a música",
            "encerra tudo",
        ] {
            assert_eq!(parse(phrase).action, Action::Stop, "{phrase}");
        }
        assert_eq!(parse("cômodo pausa").action, Action::Pause);
        assert_eq!(parse("acordo próxima").action, Action::Next);
        assert_eq!(parse("cômodo").action, Action::None);
        for phrase in ["tocar", "reproduzir", "continua de onde parou"] {
            assert_eq!(parse(phrase).action, Action::Resume, "{phrase}");
        }
        let pl = parse("tocar playliste de rock");
        assert_eq!(pl.action, Action::Play);
        assert_eq!(pl.kind, Kind::Playlist);
        assert_eq!(pl.query, "rock");
        let pl2 = parse("toque sertanejo playliste");
        assert_eq!(pl2.action, Action::Play);
        assert_eq!(pl2.kind, Kind::Playlist);
        assert_eq!(pl2.query, "sertanejo");
    }
}
