//! Words as they are compared: lower case, without accents or punctuation.

/// A word as the person said it, and as it is compared.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Word {
    pub raw: String,
    pub key: String,
}

fn plain(c: char) -> char {
    match c {
        'á' | 'à' | 'â' | 'ã' | 'ä' | 'å' => 'a',
        'é' | 'è' | 'ê' | 'ë' => 'e',
        'í' | 'ì' | 'î' | 'ï' => 'i',
        'ó' | 'ò' | 'ô' | 'õ' | 'ö' => 'o',
        'ú' | 'ù' | 'û' | 'ü' => 'u',
        'ç' => 'c',
        'ñ' => 'n',
        other => other,
    }
}

pub fn words(text: &str) -> Vec<Word> {
    // A combining accent belongs to the letter before it.
    let is_mark = |c: char| ('\u{300}'..='\u{36f}').contains(&c);
    text.split(|c: char| !(c.is_alphanumeric() || is_mark(c)))
        .filter(|w| !w.is_empty())
        .map(|raw| Word {
            raw: raw.to_string(),
            key: raw
                .chars()
                .filter(|c| !is_mark(*c))
                .flat_map(char::to_lowercase)
                .map(plain)
                .collect(),
        })
        .filter(|w| !w.key.is_empty())
        .collect()
}

pub fn keys(text: &str) -> Vec<String> {
    words(text).into_iter().map(|w| w.key).collect()
}

/// "vinte e cinco", "25" and "quinta" as numbers. Every word must take part.
pub fn number(words: &[&str]) -> Option<u32> {
    if let [one] = words {
        if let Ok(n) = one.parse::<u32>() {
            return (n <= 9_999).then_some(n);
        }
        if let Some(n) = ordinal(one) {
            return Some(n);
        }
    }
    let mut total = 0;
    let mut last = u32::MAX;
    let mut expects_value = true;
    for word in words {
        if *word == "e" && !expects_value {
            expects_value = true;
            continue;
        }
        let value = cardinal(word)?;
        // "vinte cinco" is a number; "dois vinte" is not.
        if last != u32::MAX && (value >= 10 && last < 100 || last < 20 || value >= last) {
            return None;
        }
        total += value;
        last = value;
        expects_value = false;
    }
    (!expects_value).then_some(total)
}

fn cardinal(word: &str) -> Option<u32> {
    Some(match word {
        "zero" => 0,
        "um" | "uma" => 1,
        "dois" | "duas" => 2,
        "tres" => 3,
        "quatro" => 4,
        "cinco" => 5,
        "seis" | "meia" => 6,
        "sete" => 7,
        "oito" => 8,
        "nove" => 9,
        "dez" => 10,
        "onze" => 11,
        "doze" => 12,
        "treze" => 13,
        "quatorze" | "catorze" => 14,
        "quinze" => 15,
        "dezesseis" => 16,
        "dezessete" => 17,
        "dezoito" => 18,
        "dezenove" => 19,
        "vinte" => 20,
        "trinta" => 30,
        "quarenta" => 40,
        "cinquenta" => 50,
        "sessenta" => 60,
        "setenta" => 70,
        "oitenta" => 80,
        "noventa" => 90,
        "cem" | "cento" => 100,
        "duzentos" | "duzentas" => 200,
        "trezentos" | "trezentas" => 300,
        "quatrocentos" | "quatrocentas" => 400,
        _ => return None,
    })
}

pub fn ordinal(word: &str) -> Option<u32> {
    const NAMES: [&str; 10] = [
        "primeir", "segund", "terceir", "quart", "quint", "sext", "setim", "oitav", "non", "decim",
    ];
    let stem = word.strip_suffix(['a', 'o'])?;
    NAMES.iter().position(|n| *n == stem).map(|i| i as u32 + 1)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn words_lose_case_accents_and_punctuation_only_to_compare() {
        let got = words("Coração, São-João! AC/DC");
        let raw: Vec<_> = got.iter().map(|w| w.raw.as_str()).collect();
        assert_eq!(raw, ["Coração", "São", "João", "AC", "DC"]);
        assert_eq!(keys("Corac\u{327}a\u{303}o É"), ["coracao", "e"]);
        assert!(words(" ... ").is_empty());
    }

    #[test]
    fn numbers_can_be_spoken_or_written() {
        for (said, n) in [
            ("25", 25),
            ("vinte e cinco", 25),
            ("cento e vinte e dois", 122),
            ("quinta", 5),
            ("decima", 10),
            ("cem", 100),
        ] {
            assert_eq!(
                number(&said.split(' ').collect::<Vec<_>>()),
                Some(n),
                "{said}"
            );
        }
        for said in ["dois tres", "vinte e", "e", "musica", "99999", "dez dois"] {
            assert_eq!(number(&said.split(' ').collect::<Vec<_>>()), None, "{said}");
        }
        assert_eq!(number(&[]), None);
    }
}
