//! The assistant is for the music of the app. Any other question is not an order.

use kodovoice::intent::{parse, Action};

#[test]
fn a_general_question_is_not_a_search_for_a_song() {
    for text in [
        "kodo que horas são",
        "kodo qual a previsão do tempo",
        "kodo vai chover amanhã",
        "kodo quem descobriu o brasil",
        "kodo quanto é dois mais dois",
        "kodo liga para minha mãe",
        "kodo manda uma mensagem para o João",
        "kodo me conta uma piada",
        "kodo abre o google",
        "kodo que dia é hoje",
        "kodo coloca um alarme para as sete",
    ] {
        assert_eq!(parse(text).action, Action::NotMusic, "{text}");
    }
}

#[test]
fn songs_that_look_like_questions_still_play() {
    for text in [
        "toca que horas são",
        "toca vai chover",
        "quem de nós dois",
        "o que é o que é",
        "coloca evidências",
        "abre a playlist forró",
        "me lembra",
        "manda ver",
    ] {
        assert_ne!(parse(text).action, Action::NotMusic, "{text}");
    }
    assert_eq!(parse("que música é essa").action, Action::NowPlaying);
}
