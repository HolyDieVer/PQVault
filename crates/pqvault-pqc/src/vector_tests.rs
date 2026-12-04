use serde_json::Value;

pub(crate) fn parse(input: &str) -> Value {
    serde_json::from_str(input).expect("independent NIST fixture is valid JSON")
}

pub(crate) fn hex(value: &Value) -> Vec<u8> {
    let text = value.as_str().expect("NIST hex string");
    assert_eq!(text.len() % 2, 0);
    (0..text.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&text[i..i + 2], 16).expect("valid NIST hex"))
        .collect()
}
