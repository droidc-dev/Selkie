//! The keyboard's XKB keymap: the bundled US one (`us.xkb`), or one following the platform's
//! hardware keyboard layout (Selkie #153).
//!
//! A [`Layout`] lists what each key types at its four levels (none, Shift, AltGr, Shift+AltGr),
//! as the platform reports it. [`build`] starts from the US keymap, keeps its keycodes, types,
//! compatibility and every key the layout leaves out (modifiers, arrows, function keys), and
//! replaces the symbols of the keys the layout lists. When any key has an AltGr level, Right Alt
//! becomes `ISO_Level3_Shift` (Mod5), as on xkeyboard-config's AltGr layouts. Symbol types are
//! left out, so XKB picks them from the symbols (`ALPHABETIC`, `FOUR_LEVEL_SEMIALPHABETIC`, ...)
//! and Caps Lock works on letters.

use std::fmt::Write;

/// The bundled US keymap (see the README).
pub const US: &str = include_str!("us.xkb");

/// evdev code of Right Alt.
pub const KEY_RIGHTALT: u32 = 100;

/// A platform keyboard layout.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Layout {
    /// Shown by clients that name the layout (`name[group1]`).
    pub name: String,
    pub keys: Vec<Key>,
}

/// What one key types.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Key {
    /// Linux evdev key code.
    pub code: u32,
    /// None, Shift, AltGr, Shift+AltGr.
    pub levels: [Sym; 4],
}

/// What a key types at one level.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Sym {
    None,
    Char(char),
    /// A dead key, given as the combining accent it adds (U+0300 for a dead grave).
    Dead(char),
}

impl Sym {
    /// The XKB keysym, if any.
    pub fn keysym(self) -> Option<u32> {
        let k = match self {
            Sym::None => return None,
            Sym::Char(c) if c.is_control() => return None,
            Sym::Char(c) => u32::from(xkeysym::Keysym::from_char(c)),
            Sym::Dead(c) => dead(c)?,
        };
        (k != 0).then_some(k)
    }
}

/// `dead_*` keysyms (`xkbcommon-keysyms.h`) by combining accent.
fn dead(accent: char) -> Option<u32> {
    Some(match accent {
        '\u{300}' => 0xfe50, // dead_grave
        '\u{301}' => 0xfe51, // dead_acute
        '\u{302}' => 0xfe52, // dead_circumflex
        '\u{303}' => 0xfe53, // dead_tilde
        '\u{304}' => 0xfe54, // dead_macron
        '\u{306}' => 0xfe55, // dead_breve
        '\u{307}' => 0xfe56, // dead_abovedot
        '\u{308}' => 0xfe57, // dead_diaeresis
        '\u{30a}' => 0xfe58, // dead_abovering
        '\u{30b}' => 0xfe59, // dead_doubleacute
        '\u{30c}' => 0xfe5a, // dead_caron
        '\u{327}' => 0xfe5b, // dead_cedilla
        '\u{328}' => 0xfe5c, // dead_ogonek
        '\u{345}' => 0xfe5d, // dead_iota
        '\u{323}' => 0xfe60, // dead_belowdot
        '\u{309}' => 0xfe61, // dead_hook
        '\u{31b}' => 0xfe62, // dead_horn
        '\u{313}' => 0xfe64, // dead_abovecomma (psili)
        '\u{314}' => 0xfe65, // dead_abovereversedcomma (dasia)
        _ => return None,
    })
}

impl Layout {
    /// From Android: `keys` holds an evdev code then four `KeyCharacterMap.get` results for each
    /// key (0: nothing; `COMBINING_ACCENT` set: a dead key for that accent).
    pub fn from_android(name: String, keys: &[i32]) -> Layout {
        const COMBINING_ACCENT: u32 = 0x8000_0000;
        let sym = |v: i32| {
            let v = v as u32;
            let c = char::from_u32(v & !COMBINING_ACCENT);
            match c {
                None | Some('\0') => Sym::None,
                Some(c) if v & COMBINING_ACCENT != 0 => Sym::Dead(c),
                Some(c) => Sym::Char(c),
            }
        };
        let keys = keys
            .chunks_exact(5)
            .filter(|k| k[0] > 0)
            .map(|k| Key {
                code: k[0] as u32,
                levels: [sym(k[1]), sym(k[2]), sym(k[3]), sym(k[4])],
            })
            .collect();
        Layout { name, keys }
    }

    /// Whether any key has an AltGr level, so Right Alt is AltGr.
    pub fn has_altgr(&self) -> bool {
        self.keys
            .iter()
            .any(|k| k.levels[2].keysym().is_some() || k.levels[3].keysym().is_some())
    }
}

/// The xkb key name (`AC01`) of each evdev code, from the keymap's `xkb_keycodes` (`<AC01> = 38;`,
/// XKB codes being evdev + 8).
fn key_name(keymap: &str, code: u32) -> Option<&str> {
    let want = code + 8;
    let section = section(keymap, "xkb_keycodes")?;
    section.lines().find_map(|l| {
        let l = l.trim();
        let rest = l.strip_prefix('<')?;
        let (name, value) = rest.split_once('>')?;
        let value = value.trim().strip_prefix('=')?.trim().strip_suffix(';')?;
        (value.trim().parse::<u32>().ok()? == want).then_some(name)
    })
}

/// The text of a top-level section (`xkb_symbols "..." { ... };`), from its keyword to its `};`.
fn section<'a>(keymap: &'a str, keyword: &str) -> Option<&'a str> {
    let start = keymap.find(&format!("\n{keyword} "))? + 1;
    let end = start + keymap[start..].find("\n};")? + 3;
    Some(&keymap[start..end])
}

/// Removes the `key <NAME> { ... };` block for `name` from a symbols section.
fn remove_key(symbols: &mut String, name: &str) {
    let open = format!("key <{name}> {{");
    let Some(at) = symbols
        .match_indices(&open)
        .map(|(i, _)| i)
        .chain(
            symbols
                .match_indices(&format!("key  <{name}> {{"))
                .map(|(i, _)| i),
        )
        .next()
    else {
        return;
    };
    let line_start = symbols[..at].rfind('\n').map_or(0, |i| i + 1);
    let Some(close) = symbols[at..].find("};") else {
        return;
    };
    let mut end = at + close + 2;
    if symbols[end..].starts_with('\n') {
        end += 1;
    }
    symbols.replace_range(line_start..end, "");
}

/// The keymap for `layout` (see the module docs).
pub fn build(layout: &Layout) -> String {
    let Some(old) = section(US, "xkb_symbols") else {
        return US.to_string();
    };
    let mut symbols = old.to_string();
    let name: String = layout
        .name
        .chars()
        .filter(|c| !c.is_control() && *c != '"' && *c != '\\')
        .collect();
    if let Some(i) = symbols.find("name[group1]=\"English (US)\";") {
        let len = "name[group1]=\"English (US)\";".len();
        symbols.replace_range(i..i + len, &format!("name[group1]=\"{name}\";"));
    }
    let mut added = String::new();
    for key in &layout.keys {
        let Some(kname) = key_name(US, key.code) else {
            continue;
        };
        let mut syms: Vec<String> = key
            .levels
            .iter()
            .map(|s| s.keysym().map_or("NoSymbol".into(), |k| format!("0x{k:x}")))
            .collect();
        while syms.len() > 1 && syms.last().is_some_and(|s| s == "NoSymbol") {
            syms.pop();
        }
        if syms.iter().all(|s| s == "NoSymbol") {
            continue;
        }
        remove_key(&mut symbols, kname);
        let _ = writeln!(added, "    key <{kname}> {{ [ {} ] }};", syms.join(", "));
    }
    if layout.has_altgr() {
        remove_key(&mut symbols, "RALT");
        added.push_str("    key <RALT> { [ ISO_Level3_Shift ] };\n");
        symbols = symbols.replace(
            "modifier_map Mod1 { <RALT> };",
            "modifier_map Mod5 { <RALT> };",
        );
    }
    // New keys go just before the modifier maps, still inside the section.
    let at = symbols
        .find("    modifier_map")
        .unwrap_or(symbols.len() - 3);
    symbols.insert_str(at, &added);
    US.replacen(old, &symbols, 1)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn key(code: u32, levels: [Sym; 4]) -> Key {
        Key { code, levels }
    }

    fn azerty() -> Layout {
        use Sym::*;
        Layout {
            name: "French \"AZERTY\"".into(),
            keys: vec![
                key(16, [Char('a'), Char('A'), Char('æ'), Char('Æ')]), // KEY_Q
                key(26, [Dead('\u{302}'), Dead('\u{308}'), None, None]), // KEY_LEFTBRACE
                key(3, [Char('é'), Char('2'), Char('~'), None]),       // KEY_2
                key(18, [Char('e'), Char('E'), Char('€'), None]),      // KEY_E
            ],
        }
    }

    #[test]
    fn keysyms_for_characters_and_dead_keys() {
        assert_eq!(Sym::Char('a').keysym(), Some(0x61));
        assert_eq!(Sym::Char('€').keysym(), Some(0x20ac));
        assert_eq!(Sym::Char('ж').keysym(), Some(0x6d6));
        assert_eq!(Sym::Char('ʒ').keysym(), Some(0x100_0292));
        assert_eq!(Sym::Dead('\u{302}').keysym(), Some(0xfe52));
        assert_eq!(Sym::Dead('x').keysym(), None);
        assert_eq!(Sym::Char('\n').keysym(), None);
        assert_eq!(Sym::None.keysym(), None);
    }

    #[test]
    fn android_layouts_decode() {
        let l = Layout::from_android(
            "fr".into(),
            &[
                16,
                'a' as i32,
                'A' as i32,
                'æ' as i32,
                0,
                26,
                (0x8000_0302u32) as i32,
                0,
                0,
                0,
                0,
                1,
                2,
            ],
        );
        assert_eq!(
            l.keys,
            vec![
                key(
                    16,
                    [Sym::Char('a'), Sym::Char('A'), Sym::Char('æ'), Sym::None]
                ),
                key(26, [Sym::Dead('\u{302}'), Sym::None, Sym::None, Sym::None]),
            ],
            "a key with code 0 and a short tail are skipped"
        );
    }

    #[test]
    fn key_names_come_from_the_keycodes() {
        assert_eq!(key_name(US, 30), Some("AC01"));
        assert_eq!(key_name(US, 16), Some("AD01"));
        assert_eq!(key_name(US, 1), Some("ESC"));
        assert_eq!(key_name(US, 100), Some("RALT"));
        assert_eq!(key_name(US, 9999), None);
    }

    #[test]
    fn the_layout_replaces_only_its_keys() {
        let km = build(&azerty());
        let sym = section(&km, "xkb_symbols").unwrap();
        assert!(sym.contains("name[group1]=\"French AZERTY\";"), "{sym}");
        assert!(sym.contains("key <AD01> { [ 0x61, 0x41, 0xe6, 0xc6 ] };"));
        assert!(sym.contains("key <AD11> { [ 0xfe52, 0xfe57 ] };"));
        assert!(sym.contains("key <AE02> { [ 0xe9, 0x32, 0x7e ] };"));
        assert!(sym.contains("key <AD03> { [ 0x65, 0x45, 0x20ac ] };"));
        assert_eq!(sym.matches("key <AD01>").count(), 1, "the US key is gone");
        assert!(
            sym.contains("key <AD02>"),
            "keys the layout leaves out stay"
        );
        assert!(sym.contains("key  <ESC>"));
        assert!(sym.contains("key <RALT> { [ ISO_Level3_Shift ] };"));
        assert!(sym.contains("modifier_map Mod5 { <RALT> };"));
        assert!(!sym.contains("modifier_map Mod1 { <RALT> };"));
        assert!(km.ends_with(US.split_at(US.rfind("\n};").unwrap()).1));
        for s in ["xkb_keycodes", "xkb_types", "xkb_compatibility"] {
            assert_eq!(section(&km, s), section(US, s), "{s} unchanged");
        }
    }

    #[test]
    fn without_altgr_right_alt_stays_alt() {
        let l = Layout {
            name: "English (US)".into(),
            keys: vec![key(
                16,
                [Sym::Char('q'), Sym::Char('Q'), Sym::None, Sym::None],
            )],
        };
        assert!(!l.has_altgr());
        let km = build(&l);
        assert!(km.contains("key <RALT> {         [           Alt_R,          Meta_R ] };"));
        assert!(km.contains("modifier_map Mod1 { <RALT> };"));
    }

    /// Compiles the keymap with `xkbcomp` where it's installed, as clients would with xkbcommon.
    #[test]
    fn xkbcomp_accepts_it() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("in.xkb");
        std::fs::write(&src, build(&azerty())).unwrap();
        let out = dir.path().join("out.xkb");
        let Ok(r) = std::process::Command::new("xkbcomp")
            .args(["-xkb", "-w", "0"])
            .arg(&src)
            .arg(&out)
            .output()
        else {
            eprintln!("xkbcomp not installed; skipped");
            return;
        };
        assert!(r.status.success(), "{}", String::from_utf8_lossy(&r.stderr));
        let compiled = std::fs::read_to_string(out).unwrap();
        assert!(compiled.contains("dead_circumflex"), "{compiled}");
        assert!(compiled.contains("EuroSign"));
    }
}
