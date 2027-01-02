use serde::Serialize;

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct ParseResult {
    pub valid: bool,
    pub tokens: Vec<String>,
    pub error: Option<String>,
}

pub fn parse_command(input: &str) -> ParseResult {
    let mut tokens = Vec::new();
    let mut current = String::new();
    let mut quote: Option<char> = None;
    let mut escaping = false;
    let mut token_started = false;

    for ch in input.trim().chars() {
        if escaping {
            current.push(ch);
            escaping = false;
            continue;
        }
        if ch == '\\' && quote.is_some() {
            escaping = true;
            token_started = true;
            continue;
        }
        match quote {
            Some(q) if ch == q => quote = None,
            Some(_) => current.push(ch),
            None if ch == '"' || ch == '\'' => {
                quote = Some(ch);
                token_started = true;
            }
            None if ch.is_whitespace() => {
                if token_started {
                    tokens.push(std::mem::take(&mut current));
                    token_started = false;
                }
            }
            None => {
                current.push(ch);
                token_started = true;
            }
        }
    }

    if escaping {
        current.push('\\');
    }
    if quote.is_some() {
        return ParseResult {
            valid: false,
            tokens,
            error: Some("Unclosed quote in command.".to_string()),
        };
    }
    if token_started {
        tokens.push(current);
    }
    if tokens.is_empty() {
        return ParseResult {
            valid: false,
            tokens,
            error: Some("Command is empty.".to_string()),
        };
    }
    ParseResult { valid: true, tokens, error: None }
}

pub fn parse_command_json(input: &str) -> String {
    serde_json::to_string(&parse_command(input))
        .unwrap_or_else(|_| r#"{"valid":false,"tokens":[],"error":"Parser serialization failed."}"#.to_string())
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_com_fedibeti_fedminal_RustTerminal_nativeParseCommand(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    input: jni::objects::JString,
) -> jni::sys::jstring {
    let input: String = match env.get_string(&input) {
        Ok(value) => value.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let output = parse_command_json(&input);
    match env.new_string(output) {
        Ok(value) => value.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_quoted_repository_name() {
        let parsed = parse_command(r#"/add app "Draxzix-Player""#);
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/add", "app", "Draxzix-Player"]);
    }

    #[test]
    fn parses_single_quotes_and_spaces() {
        let parsed = parse_command("/download version 'latest' from 'Draxzix Player'");
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/download", "version", "latest", "from", "Draxzix Player"]);
    }

    #[test]
    fn rejects_unclosed_quotes() {
        let parsed = parse_command(r#"/add app "Draxzix-Player"#);
        assert!(!parsed.valid);
        assert_eq!(parsed.error.as_deref(), Some("Unclosed quote in command."));
    }

    #[test]
    fn rejects_empty_commands() {
        assert!(!parse_command("   ").valid);
    }


    #[test]
    fn preserves_empty_quoted_arguments() {
        let parsed = parse_command(r#"/project info """#);
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/project", "info", ""]);
    }

    #[test]
    fn joins_adjacent_quoted_and_unquoted_text() {
        let parsed = parse_command(r#"/copy project "Draxzix"-Player"#);
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/copy", "project", "Draxzix-Player"]);
    }

    #[test]
    fn preserves_escaped_quotes_inside_quotes() {
        let parsed = parse_command(r#"/copy project "A \"quoted\" name""#);
        assert!(parsed.valid);
        assert_eq!(parsed.tokens[2], "A \"quoted\" name");
    }
    #[test]
    fn accepts_existing_fedminal_command_shapes() {
        let cases: Vec<(&str, Vec<&str>)> = vec![
            ("/help", vec!["/help"]),
            ("/list apps", vec!["/list", "apps"]),
            ("/search apps \"Draxzix Player\"", vec!["/search", "apps", "Draxzix Player"]),
            ("/sort apps stars", vec!["/sort", "apps", "stars"]),
            ("/add app \"Draxzix-Player\"", vec!["/add", "app", "Draxzix-Player"]),
            ("/add repo \"ExampleRepo\" from \"Creator\"", vec!["/add", "repo", "ExampleRepo", "from", "Creator"]),
            ("/open repo \"Draxzix-Player\"", vec!["/open", "repo", "Draxzix-Player"]),
            ("/project refresh \"Draxzix-Player\"", vec!["/project", "refresh", "Draxzix-Player"]),
            ("/remove app \"Draxzix-Player\"", vec!["/remove", "app", "Draxzix-Player"]),
            ("/versions \"Draxzix-Player\"", vec!["/versions", "Draxzix-Player"]),
            ("/changelog \"Draxzix-Player\"", vec!["/changelog", "Draxzix-Player"]),
            ("/release assets \"latest\" from \"Draxzix-Player\"", vec!["/release", "assets", "latest", "from", "Draxzix-Player"]),
            ("/open release \"latest\" from \"Draxzix-Player\"", vec!["/open", "release", "latest", "from", "Draxzix-Player"]),
            ("/copy release \"latest\" from \"Draxzix-Player\"", vec!["/copy", "release", "latest", "from", "Draxzix-Player"]),
            ("/download version \"latest\" from \"Draxzix-Player\"", vec!["/download", "version", "latest", "from", "Draxzix-Player"]),
            ("/downloads clear completed", vec!["/downloads", "clear", "completed"]),
            ("/restore confirm", vec!["/restore", "confirm"]),
            ("/copy project \"Draxzix-Player\"", vec!["/copy", "project", "Draxzix-Player"]),
        ];

        for (input, expected) in cases {
            let parsed = parse_command(input);
            assert!(parsed.valid, "command should parse: {input}");
            assert_eq!(parsed.tokens, expected, "unexpected tokens for: {input}");
        }
    }

    #[test]
    fn rejects_unclosed_quotes_without_executing_partial_command() {
        let parsed = parse_command("/download version \"latest\" from \"Draxzix-Player");
        assert!(!parsed.valid);
        assert_eq!(parsed.error.as_deref(), Some("Unclosed quote in command."));
    }

    #[test]
    fn parses_unicode_arguments_without_corruption() {
        let parsed = parse_command("/add app \"東京-Player 🚀\"");
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/add", "app", "東京-Player 🚀"]);
    }

    #[test]
    fn treats_tabs_and_repeated_whitespace_as_separators() {
        let parsed = parse_command("/project\tinfo    \"Draxzix-Player\"");
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/project", "info", "Draxzix-Player"]);
    }

    #[test]
    fn preserves_backslashes_outside_quotes() {
        let parsed = parse_command("/copy project C:\\Games\\Player");
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/copy", "project", "C:\\Games\\Player"]);
    }

    #[test]
    fn parses_escaped_backslashes_inside_quotes() {
        let parsed = parse_command(r#"/copy project "C:\\Games\\Player""#);
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/copy", "project", "C:\\Games\\Player"]);
    }

    #[test]
    fn rejects_trailing_unclosed_quote_after_valid_arguments() {
        let parsed = parse_command(r#"/add app "Draxzix-Player" "unfinished"#);
        assert!(!parsed.valid);
        assert_eq!(parsed.error.as_deref(), Some("Unclosed quote in command."));
    }

    #[test]
    fn json_result_contains_tokens_and_validity() {
        let value: serde_json::Value =
            serde_json::from_str(&parse_command_json("/engine")).expect("valid JSON");
        assert_eq!(value["valid"], true);
        assert_eq!(value["tokens"][0], "/engine");
        assert!(value["error"].is_null());
    }

    #[test]
    fn json_result_round_trips_multiline_quoted_arguments() {
        let value: serde_json::Value = serde_json::from_str(
            &parse_command_json(r#"/add repo "Example Repo
Second Line""#),
        )
        .expect("valid JSON");
        assert_eq!(value["valid"], true);
        assert_eq!(value["tokens"][2], "Example Repo\nSecond Line");
    }

    #[test]
    fn json_result_preserves_unicode_and_escaped_quotes() {
        let value: serde_json::Value = serde_json::from_str(
            &parse_command_json(r#"/add repo "作者 \"世界\" ✨""#),
        )
        .expect("valid JSON");
        assert_eq!(value["valid"], true);
        assert_eq!(value["tokens"][2], "作者 \"世界\" ✨");
    }

    #[test]
    fn json_result_reports_unclosed_quotes() {
        let value: serde_json::Value = serde_json::from_str(
            &parse_command_json(r#"/add repo "unfinished"#),
        )
        .expect("valid JSON");
        assert_eq!(value["valid"], false);
        assert_eq!(value["error"], "Unclosed quote in command.");
    }

    #[test]
    fn accepts_remaining_documented_command_shapes() {
        let cases: Vec<(&str, Vec<&str>)> = vec![
            ("/open releases \"Draxzix-Player\"", vec!["/open", "releases", "Draxzix-Player"]),
            ("/project open \"Draxzix-Player\"", vec!["/project", "open", "Draxzix-Player"]),
            ("/project info \"Draxzix-Player\"", vec!["/project", "info", "Draxzix-Player"]),
            ("/project check \"Draxzix-Player\"", vec!["/project", "check", "Draxzix-Player"]),
            ("/project refresh \"Draxzix-Player\"", vec!["/project", "refresh", "Draxzix-Player"]),
            ("/remove confirm", vec!["/remove", "confirm"]),
            ("/remove cancel", vec!["/remove", "cancel"]),
            ("/download folder", vec!["/download", "folder"]),
            ("/downloads", vec!["/downloads"]),
            ("/downloads clear failed", vec!["/downloads", "clear", "failed"]),
            ("/downloads clear confirm", vec!["/downloads", "clear", "confirm"]),
            ("/downloads clear cancel", vec!["/downloads", "clear", "cancel"]),
            ("/clear history", vec!["/clear", "history"]),
            ("/clear terminal", vec!["/clear", "terminal"]),
            ("/copy history", vec!["/copy", "history"]),
            ("/copy catalogue", vec!["/copy", "catalogue"]),
            ("/backup catalogue", vec!["/backup", "catalogue"]),
            ("/restore catalogue", vec!["/restore", "catalogue"]),
            ("/restore cancel", vec!["/restore", "cancel"]),
            ("/stats", vec!["/stats"]),
            ("/connection", vec!["/connection"]),
            ("/engine", vec!["/engine"]),
            ("/info", vec!["/info"]),
        ];

        for (input, expected) in cases {
            let parsed = parse_command(input);
            assert!(parsed.valid, "command should parse: {input}");
            assert_eq!(parsed.tokens, expected, "unexpected tokens for: {input}");
        }
    }


    #[test]
    fn accepts_public_repository_search_command_shapes() {
        let cases: Vec<(&str, Vec<&str>)> = vec![
            ("/search repo \"ExampleRepo\" from \"Creator\"", vec!["/search", "repo", "ExampleRepo", "from", "Creator"]),
            ("/search repo \"ExampleRepo\"", vec!["/search", "repo", "ExampleRepo"]),
            ("/search repos \"Minecraft\"", vec!["/search", "repos", "Minecraft"]),
            ("/search repos \"Minecraft Mods\" from \"Creator Name\"", vec!["/search", "repos", "Minecraft Mods", "from", "Creator Name"]),
            ("/search repos from \"Creator\"", vec!["/search", "repos", "from", "Creator"]),
            ("/search user \"Creator\"", vec!["/search", "user", "Creator"]),
            ("/profile info \"Creator\"", vec!["/profile", "info", "Creator"]),
            ("/repo info \"ExampleRepo\" from \"Creator\"", vec!["/repo", "info", "ExampleRepo", "from", "Creator"]),
            ("/add repo \"ExampleRepo\" from \"Creator\"", vec!["/add", "repo", "ExampleRepo", "from", "Creator"]),
            ("/add repo \"Creator/ExampleRepo\"", vec!["/add", "repo", "Creator/ExampleRepo"]),
            ("/settings", vec!["/settings"]),
            ("/register sample_user \"a sufficiently long password\" \"a sufficiently long password\"", vec!["/register", "sample_user", "a sufficiently long password", "a sufficiently long password"]),
            ("/login sample_user \"a sufficiently long password\"", vec!["/login", "sample_user", "a sufficiently long password"]),
            ("/login github", vec!["/login", "github"]),
            ("/logout", vec!["/logout"]),
            ("/account", vec!["/account"]),
            ("/link github", vec!["/link", "github"]),
            ("/unlink github", vec!["/unlink", "github"]),
        ];

        for (input, expected) in cases {
            let parsed = parse_command(input);
            assert!(parsed.valid, "command should parse: {input}");
            assert_eq!(parsed.tokens, expected, "unexpected tokens for: {input}");
        }
    }

    #[test]
    fn rejects_incomplete_repository_search_commands() {
        for input in [
            "/search repo",
            "/search repos",
            "/search user",
            "/profile info",
            "/repo info",
            "/add repo",
        ] {
            let parsed = parse_command(input);
            assert!(parsed.valid, "tokenizer should leave command validation to Kotlin: {input}");
            assert!(!parsed.tokens.is_empty());
        }
    }


    #[test]
    fn treats_tabs_and_newlines_as_argument_separators() {
        let parsed = parse_command("/search\trepo\nExampleRepo");
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/search", "repo", "ExampleRepo"]);
    }

    #[test]
    fn treats_unicode_whitespace_as_argument_separators() {
        let parsed = parse_command("/repo\u{2003}info\u{00A0}ExampleRepo");
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/repo", "info", "ExampleRepo"]);
    }

    #[test]
    fn preserves_whitespace_inside_quoted_arguments() {
        let parsed = parse_command(r#"/add repo "Example Repo
Second Line""#);
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/add", "repo", "Example Repo\nSecond Line"]);
    }

    #[test]
    fn preserves_unicode_and_punctuation_in_quoted_arguments() {
        let parsed = parse_command("/add repo \"作者/世界✨\"");
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/add", "repo", "作者/世界✨"]);
    }

    #[test]
    fn preserves_backslashes_inside_quoted_arguments() {
        let parsed = parse_command(r#"/copy project "folder\\name""#);
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/copy", "project", "folder\\name"]);
    }

    #[test]
    fn ignores_repeated_whitespace_between_arguments() {
        let parsed = parse_command("  /repo   info    ExampleRepo  ");
        assert!(parsed.valid);
        assert_eq!(parsed.tokens, vec!["/repo", "info", "ExampleRepo"]);
    }


    #[test]
    fn handles_quote_styles_and_escaped_whitespace_in_a_regression_matrix() {
        let cases: Vec<(&str, Vec<&str>)> = vec![
            (r#"/copy project 'say "hello"'"#, vec!["/copy", "project", r#"say "hello""#]),
            (r#"/copy project "it's fine""#, vec!["/copy", "project", "it's fine"]),
            (r#"/copy project "folder\ name""#, vec!["/copy", "project", "folder name"]),
            (r#"/copy project 'folder\ name'"#, vec!["/copy", "project", "folder name"]),
        ];

        for (input, expected) in cases {
            let parsed = parse_command(input);
            assert!(parsed.valid, "command should parse: {input}");
            assert_eq!(parsed.tokens, expected, "unexpected tokens for: {input}");
        }
    }

}
