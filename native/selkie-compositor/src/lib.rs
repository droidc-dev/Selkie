//! Selkie's in-app Wayland compositor.
//!
//! Guest programs under proot connect to `$XDG_RUNTIME_DIR/wayland-0` (Selkie's `run/user/<uid>`
//! directory on the host) and their full-screen toplevel is drawn into an Android `Surface`. Clients
//! are nested session compositors (KWin, cosmic-comp, gamescope, ...) or `droidc bridge` for
//! headless ones (gnome-shell); see droidc's `docs/design-mvp.md`, "Graphical session".
//!
//! [`server`] is platform independent (tested on Linux); `android` adds the JNI entry points and the
//! `ANativeWindow` sink.

#[cfg(target_os = "android")]
mod android;
pub mod keymap;
pub mod scene;
pub mod server;

/// A client frame, `0xAARRGGBB` per pixel (alpha forced to opaque for xrgb buffers), tightly packed.
#[derive(Clone, PartialEq)]
pub struct Frame {
    pub width: u32,
    pub height: u32,
    pub pixels: Vec<u32>,
}

impl Frame {
    pub fn summary(&self) -> FrameSummary {
        let mut hash: u64 = 0xcbf2_9ce4_8422_2325;
        let mut colors = std::collections::HashSet::new();
        for (i, p) in self.pixels.iter().enumerate() {
            hash = (hash ^ *p as u64).wrapping_mul(0x100_0000_01b3);
            if i % 97 == 0 && colors.len() < 4096 {
                colors.insert(*p & 0x00ff_ffff);
            }
        }
        FrameSummary {
            width: self.width,
            height: self.height,
            hash,
            sampled_colors: colors.len(),
        }
    }

    /// Binary PPM (P6), for tests and the headless tool.
    pub fn to_ppm(&self) -> Vec<u8> {
        let mut out = format!("P6\n{} {}\n255\n", self.width, self.height).into_bytes();
        for p in &self.pixels {
            out.extend([(p >> 16) as u8, (p >> 8) as u8, *p as u8]);
        }
        out
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct FrameSummary {
    pub width: u32,
    pub height: u32,
    pub hash: u64,
    /// Distinct colours among sampled pixels: 1 means a uniform (blank) frame.
    pub sampled_colors: usize,
}

/// A frame up to this many pixels short of the output on each side is shown at its own size in the
/// top-left corner (the rest black) instead of stretched over the output: Selkie sizes desktop
/// sessions a few pixels under the view so GNOME can offer 150% and 200% (`DisplayScale.sessionSize`),
/// and stretching by a few pixels would blur every frame.
pub const PAD_MAX: u32 = 16;

/// Whether a `frame`-sized frame is shown unscaled on an `output`-sized view (see [`PAD_MAX`]).
pub fn unscaled(frame: (u32, u32), output: (u32, u32)) -> bool {
    frame.0 <= output.0
        && frame.1 <= output.1
        && output.0 - frame.0 < PAD_MAX
        && output.1 - frame.1 < PAD_MAX
}

/// Where frames go: an Android window, memory (tests), files (headless tool).
pub trait FrameSink: Send {
    fn present(&mut self, frame: &Frame);
}

/// Where text copied in the guest goes (Android's clipboard). Called off the compositor thread.
pub trait ClipboardSink: Send {
    fn copied(&mut self, text: String);
    /// An image the guest copied, when its selection has no text: `mime` is `image/png` or
    /// `image/jpeg`, `bytes` the file as the client wrote it.
    fn copied_image(&mut self, _mime: &str, _bytes: Vec<u8>) {}
    /// A drag the guest started, read whole: `mime` is `text/plain` (UTF-8) or an image type. The
    /// platform carries it from here; the guest's own drag has ended.
    fn dragged(&mut self, _mime: &str, _bytes: Vec<u8>) {}
}

/// A copied image: its MIME type and bytes.
pub type CopiedImage = (String, Vec<u8>);

/// Keeps the last copied text and the last copied image in memory.
#[derive(Clone, Default)]
pub struct MemoryClipboard(
    pub std::sync::Arc<std::sync::Mutex<Option<String>>>,
    pub std::sync::Arc<std::sync::Mutex<Option<CopiedImage>>>,
    /// The last drag a client started, as the platform was handed it.
    pub std::sync::Arc<std::sync::Mutex<Option<CopiedImage>>>,
);

impl ClipboardSink for MemoryClipboard {
    fn copied(&mut self, text: String) {
        *self.0.lock().unwrap() = Some(text);
    }
    fn copied_image(&mut self, mime: &str, bytes: Vec<u8>) {
        *self.1.lock().unwrap() = Some((mime.to_string(), bytes));
    }
    fn dragged(&mut self, mime: &str, bytes: Vec<u8>) {
        *self.2.lock().unwrap() = Some((mime.to_string(), bytes));
    }
}

/// What the focused guest text field (zwp_text_input_v3) asks of the input method. Offsets are in
/// UTF-16 code units, as Android counts them.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct TextInputState {
    /// The text around the cursor (the client may send only part of a long text), with the cursor
    /// and the other end of the selection; equal when nothing is selected.
    pub surrounding: Option<Surrounding>,
    /// `zwp_text_input_v3.content_hint` bits (completion 0x1, spellcheck 0x2, auto_capitalization
    /// 0x4, hidden_text 0x40, sensitive_data 0x80, multiline 0x200, ...).
    pub hint: u32,
    /// `zwp_text_input_v3.content_purpose` (normal 0, digits 2, number 3, phone 4, url 5, email 6,
    /// name 7, password 8, pin 9, date 10, time 11, datetime 12, terminal 13).
    pub purpose: u32,
    /// The cursor's rectangle in view pixels (x, y, width, height), when the client set one.
    pub cursor_rect: Option<[i32; 4]>,
    /// How many times the client has enabled this text input. Each new count asks for the keyboard
    /// and starts a new editing session: GTK sends `enable` again when the user taps a field that
    /// already has focus, after they hid the keyboard.
    pub enables: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Surrounding {
    pub text: String,
    pub cursor: usize,
    pub anchor: usize,
}

/// Where the focused guest text field's state goes (Android's InputConnection). Called on the
/// compositor thread; `None` when no guest text field wants input any more.
pub trait TextInputSink: Send {
    fn changed(&mut self, state: Option<TextInputState>);
}

/// Keeps the latest text input state in memory (tests).
#[derive(Clone, Default)]
pub struct MemoryTextInput(pub std::sync::Arc<std::sync::Mutex<Vec<Option<TextInputState>>>>);

impl TextInputSink for MemoryTextInput {
    fn changed(&mut self, state: Option<TextInputState>) {
        self.0.lock().unwrap().push(state);
    }
}

/// One input method update for the focused guest text field, applied in protocol order: delete
/// around the cursor, insert `commit` at the cursor, then show `preedit` (composing text) there.
/// Lengths are in UTF-16 code units; with no surrounding text from the client, one unit is taken as
/// one byte.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct TextInputUpdate {
    pub delete_before: usize,
    pub delete_after: usize,
    pub commit: Option<String>,
    /// Composing text, with the cursor at its end; `None` clears it.
    pub preedit: Option<String>,
}

/// Input in view (output) pixel coordinates; key codes are evdev codes, buttons are evdev
/// `BTN_*` codes.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Input {
    TouchDown {
        id: i32,
        x: f64,
        y: f64,
    },
    TouchMotion {
        id: i32,
        x: f64,
        y: f64,
    },
    TouchUp {
        id: i32,
    },
    TouchCancel,
    PointerMotion {
        x: f64,
        y: f64,
    },
    /// Motion of a captured pointer, which has no position (Android's pointer capture).
    PointerRelative {
        dx: f64,
        dy: f64,
    },
    PointerButton {
        button: u32,
        pressed: bool,
    },
    PointerAxis {
        dx: f64,
        dy: f64,
    },
    Key {
        code: u32,
        pressed: bool,
    },
}

/// What the compositor is showing; read by tests and Selkie's status/e2e hooks.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct Stats {
    pub clients: usize,
    pub toplevels: usize,
    pub commits: u64,
    pub presented: u64,
    /// Input events delivered to the shown client (events with no client to receive them are dropped).
    pub inputs: u64,
    pub output: (u32, u32),
    /// App mode's scale (output pixels per logical pixel); `None` in session mode.
    pub app_scale: Option<f64>,
    /// A client holds a pointer lock: it wants relative motion, so the platform should capture
    /// the pointer.
    pub pointer_locked: bool,
    pub frame: Option<FrameSummary>,
}

impl Stats {
    pub fn to_json(&self) -> String {
        let f = match &self.frame {
            Some(f) => format!(
                "{{\"width\":{},\"height\":{},\"hash\":\"{:016x}\",\"sampled_colors\":{}}}",
                f.width, f.height, f.hash, f.sampled_colors
            ),
            None => "null".into(),
        };
        let app_scale = match self.app_scale {
            Some(v) if v.is_finite() => format!("{v}"),
            _ => "null".into(),
        };
        format!(
            "{{\"clients\":{},\"toplevels\":{},\"commits\":{},\"presented\":{},\"inputs\":{},\"output\":[{},{}],\"app_scale\":{},\"pointer_locked\":{},\"frame\":{}}}",
            self.clients, self.toplevels, self.commits, self.presented, self.inputs, self.output.0, self.output.1, app_scale, self.pointer_locked, f
        )
    }
}

/// Keeps the latest frame in memory.
#[derive(Clone, Default)]
pub struct MemorySink(pub std::sync::Arc<std::sync::Mutex<Option<Frame>>>);

impl FrameSink for MemorySink {
    fn present(&mut self, frame: &Frame) {
        *self.0.lock().unwrap() = Some(frame.clone());
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unscaled_only_a_few_pixels_short() {
        assert!(unscaled((1920, 1428), (1920, 1432)));
        assert!(unscaled((1080, 1848), (1080, 1857)));
        assert!(unscaled((800, 600), (800, 600)));
        assert!(!unscaled((1920, 1432), (1920, 1600)));
        assert!(!unscaled((1930, 1432), (1920, 1432)));
    }

    #[test]
    fn stats_json_says_app_mode_scale() {
        assert!(Stats::default().to_json().contains("\"app_scale\":null,"));
        let s = Stats {
            app_scale: Some(2.625),
            ..Stats::default()
        };
        assert!(
            s.to_json().contains("\"app_scale\":2.625,"),
            "{}",
            s.to_json()
        );
    }
}
