//! Text input (`zwp_text_input_v3`): guest apps ask for an input method, and the platform (Android's
//! keyboard, through [`TextInputSink`] and [`Command::TextInput`](super::Command)) sends them
//! composed text.
//!
//! Each client's text inputs get `enter` and `leave` as keyboard focus moves to and from its
//! surfaces. Client state is double-buffered and applied on `commit`; the text input that is entered
//! and enabled (the most recently enabled one, if a client enables several) is the active one, and
//! the sink hears its state whenever that changes, or `None` once none is active. Platform updates
//! go to the active text input as `delete_surrounding_text`, `commit_string` and `preedit_string`,
//! then `done` with the count of commits the client has sent.
//!
//! The protocol counts bytes of UTF-8 and the platform counts UTF-16 code units (Android); the
//! conversion uses the surrounding text the client last committed.

use super::State;
use crate::{Surrounding, TextInputSink, TextInputState, TextInputUpdate};
use wayland_protocols::wp::text_input::zv3::server::{
    zwp_text_input_manager_v3, zwp_text_input_v3,
};
use wayland_server::backend::{ClientId, ObjectId};
use wayland_server::{
    Client, DataInit, Dispatch, DisplayHandle, GlobalDispatch, New, Resource, WEnum,
};

/// One text input's state, as the client sets it (`pending`) and as last committed (`current`).
#[derive(Debug, Clone, Default, PartialEq)]
struct Fields {
    enabled: bool,
    /// Text, cursor and anchor, in bytes as the client sent them.
    surrounding: Option<(String, i32, i32)>,
    hint: u32,
    purpose: u32,
    /// Surface-local, logical.
    rect: Option<[i32; 4]>,
}

struct Ti {
    res: zwp_text_input_v3::ZwpTextInputV3,
    pending: Fields,
    current: Fields,
    commits: u32,
    /// The surface it was sent `enter` for.
    entered: Option<ObjectId>,
}

#[derive(Default)]
pub(super) struct TextInputs {
    /// Oldest first; a text input moves to the end when it is enabled.
    inputs: Vec<Ti>,
    sink: Option<Box<dyn TextInputSink>>,
    /// What the sink last heard (`None` inside: it heard that nothing is active).
    reported: Option<Option<TextInputState>>,
}

/// The largest char boundary of `s` at or before `i`.
fn floor_boundary(s: &str, i: usize) -> usize {
    let mut i = i.min(s.len());
    while !s.is_char_boundary(i) {
        i -= 1;
    }
    i
}

/// UTF-16 length of `s` up to byte `i`.
pub fn utf16_offset(s: &str, i: usize) -> usize {
    s[..floor_boundary(s, i)].encode_utf16().count()
}

/// Bytes taken by the last `units` UTF-16 code units of `s` (fewer if `s` is shorter). A surrogate
/// pair counts whole once either half is asked for.
pub fn bytes_before(s: &str, units: usize) -> usize {
    let (mut u, mut b) = (0, 0);
    for c in s.chars().rev() {
        if u >= units {
            break;
        }
        u += c.len_utf16();
        b += c.len_utf8();
    }
    b
}

/// Bytes taken by the first `units` UTF-16 code units of `s`.
pub fn bytes_after(s: &str, units: usize) -> usize {
    let (mut u, mut b) = (0, 0);
    for c in s.chars() {
        if u >= units {
            break;
        }
        u += c.len_utf16();
        b += c.len_utf8();
    }
    b
}

/// The delete lengths in bytes for `u`, around the selection in `surrounding` (bytes); one byte per
/// unit without surrounding text.
pub fn delete_bytes(surrounding: Option<&(String, i32, i32)>, u: &TextInputUpdate) -> (u32, u32) {
    let Some((text, cursor, anchor)) = surrounding else {
        return (u.delete_before as u32, u.delete_after as u32);
    };
    let clamp = |i: i32| floor_boundary(text, i.max(0) as usize);
    let (start, end) = {
        let (c, a) = (clamp(*cursor), clamp(*anchor));
        (c.min(a), c.max(a))
    };
    (
        bytes_before(&text[..start], u.delete_before) as u32,
        bytes_after(&text[end..], u.delete_after) as u32,
    )
}

fn enum_value<E: Into<u32>>(v: WEnum<E>) -> u32 {
    match v {
        WEnum::Value(v) => v.into(),
        WEnum::Unknown(u) => u,
    }
}

impl State {
    /// The active text input: entered on the keyboard-focused surface and enabled.
    fn active_text_input(&self) -> Option<usize> {
        let focus = self.kb_surface()?.id();
        self.text_inputs
            .inputs
            .iter()
            .rposition(|t| t.entered.as_ref() == Some(&focus) && t.current.enabled)
    }

    fn text_input_state(&self, i: usize) -> TextInputState {
        let t = &self.text_inputs.inputs[i];
        let f = &t.current;
        let surrounding = f
            .surrounding
            .as_ref()
            .map(|(text, cursor, anchor)| Surrounding {
                text: text.clone(),
                cursor: utf16_offset(text, (*cursor).max(0) as usize),
                anchor: utf16_offset(text, (*anchor).max(0) as usize),
            });
        let cursor_rect = f
            .rect
            .zip(t.entered.as_ref())
            .map(|(r, surface)| self.rect_to_view(surface, r));
        TextInputState {
            surrounding,
            hint: f.hint,
            purpose: f.purpose,
            cursor_rect,
        }
    }

    /// A surface-local logical rectangle in view pixels.
    fn rect_to_view(&self, surface: &ObjectId, [x, y, w, h]: [i32; 4]) -> [i32; 4] {
        if let Some(scale) = self.app {
            let (ox, oy) = self.surface_origin(surface);
            let s = |v: i64| (v as f64 * scale).round() as i32;
            return [
                s(ox + i64::from(x)),
                s(oy + i64::from(y)),
                s(i64::from(w)),
                s(i64::from(h)),
            ];
        }
        match &self.frame {
            Some(f) if !crate::unscaled((f.width, f.height), (self.width, self.height)) => {
                let sx = self.width as f64 / f.width as f64;
                let sy = self.height as f64 / f.height as f64;
                let r = |v: i32, s: f64| (v as f64 * s).round() as i32;
                [r(x, sx), r(y, sy), r(w, sx), r(h, sy)]
            }
            _ => [x, y, w, h],
        }
    }

    /// Tells the sink about the active text input, if that changed since it last heard.
    fn report_text_input(&mut self) {
        let now = self.active_text_input().map(|i| self.text_input_state(i));
        if self.text_inputs.reported.as_ref() == Some(&now) {
            return;
        }
        if let Some(sink) = self.text_inputs.sink.as_mut() {
            sink.changed(now.clone());
            self.text_inputs.reported = Some(now);
        }
    }

    pub(super) fn set_text_input_sink(&mut self, sink: Option<Box<dyn TextInputSink>>) {
        self.text_inputs.sink = sink;
        self.text_inputs.reported = None;
        self.report_text_input();
    }

    /// Sends `enter`/`leave` to text inputs as keyboard focus moved.
    pub(super) fn text_input_focus(&mut self) {
        let focus = self.kb_surface();
        for i in 0..self.text_inputs.inputs.len() {
            let want = focus
                .as_ref()
                .filter(|s| State::same_client(&self.text_inputs.inputs[i].res, s))
                .map(|s| s.id());
            let t = &self.text_inputs.inputs[i];
            if t.entered == want {
                continue;
            }
            if let Some(old) = t.entered.as_ref().and_then(|o| self.surfaces.get(o)) {
                if let Some(old) = old.resource.as_ref() {
                    t.res.leave(old);
                }
            }
            if let Some(new) = focus.as_ref().filter(|_| want.is_some()) {
                t.res.enter(new);
            }
            let t = &mut self.text_inputs.inputs[i];
            t.entered = want;
            // A text input starts disabled after each enter (the client enables it again).
            t.current.enabled = false;
            t.pending.enabled = false;
        }
        self.report_text_input();
    }

    /// Sends the platform's input method update to the active text input.
    pub(super) fn text_input_update(&mut self, u: TextInputUpdate) {
        let Some(i) = self.active_text_input() else {
            return;
        };
        let t = &self.text_inputs.inputs[i];
        let (before, after) = delete_bytes(t.current.surrounding.as_ref(), &u);
        if before > 0 || after > 0 {
            t.res.delete_surrounding_text(before, after);
        }
        if let Some(c) = u.commit.filter(|c| !c.is_empty()) {
            t.res.commit_string(Some(c));
        }
        if let Some(p) = u.preedit.filter(|p| !p.is_empty()) {
            let end = p.len() as i32;
            t.res.preedit_string(Some(p), end, end);
        }
        t.res.done(t.commits);
    }
}

impl GlobalDispatch<zwp_text_input_manager_v3::ZwpTextInputManagerV3, ()> for State {
    fn bind(
        _: &mut Self,
        _: &DisplayHandle,
        _: &Client,
        r: New<zwp_text_input_manager_v3::ZwpTextInputManagerV3>,
        _: &(),
        di: &mut DataInit<'_, Self>,
    ) {
        di.init(r, ());
    }
}

impl Dispatch<zwp_text_input_manager_v3::ZwpTextInputManagerV3, ()> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        _: &zwp_text_input_manager_v3::ZwpTextInputManagerV3,
        req: zwp_text_input_manager_v3::Request,
        _: &(),
        _: &DisplayHandle,
        di: &mut DataInit<'_, Self>,
    ) {
        if let zwp_text_input_manager_v3::Request::GetTextInput { id, .. } = req {
            let res = di.init(id, ());
            st.text_inputs.inputs.push(Ti {
                res,
                pending: Fields::default(),
                current: Fields::default(),
                commits: 0,
                entered: None,
            });
            st.text_input_focus();
        }
    }
}

impl Dispatch<zwp_text_input_v3::ZwpTextInputV3, ()> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        r: &zwp_text_input_v3::ZwpTextInputV3,
        req: zwp_text_input_v3::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
        use zwp_text_input_v3::Request;
        let Some(i) = st.text_inputs.inputs.iter().position(|t| &t.res == r) else {
            return;
        };
        let t = &mut st.text_inputs.inputs[i];
        match req {
            Request::Enable => {
                t.pending = Fields {
                    enabled: true,
                    ..Fields::default()
                }
            }
            Request::Disable => t.pending.enabled = false,
            Request::SetSurroundingText {
                text,
                cursor,
                anchor,
            } => t.pending.surrounding = Some((text, cursor, anchor)),
            Request::SetContentType { hint, purpose } => {
                t.pending.hint = enum_value(hint);
                t.pending.purpose = enum_value(purpose);
            }
            Request::SetCursorRectangle {
                x,
                y,
                width,
                height,
            } => t.pending.rect = Some([x, y, width, height]),
            Request::Commit => {
                t.commits = t.commits.wrapping_add(1);
                // Requests between leave and the next enter are ignored.
                if t.entered.is_none() {
                    return;
                }
                let enabling = t.pending.enabled && !t.current.enabled;
                t.current = t.pending.clone();
                if enabling {
                    let t = st.text_inputs.inputs.remove(i);
                    st.text_inputs.inputs.push(t);
                }
                st.report_text_input();
            }
            _ => {}
        }
    }

    fn destroyed(st: &mut Self, _: ClientId, r: &zwp_text_input_v3::ZwpTextInputV3, _: &()) {
        st.text_inputs.inputs.retain(|t| &t.res != r);
        st.report_text_input();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn utf16_offsets_count_code_units() {
        let s = "a\u{e9}\u{1f600}b"; // a, é (2 bytes), 😀 (4 bytes, 2 units), b
        assert_eq!(utf16_offset(s, 0), 0);
        assert_eq!(utf16_offset(s, 1), 1);
        assert_eq!(utf16_offset(s, 3), 2);
        assert_eq!(utf16_offset(s, 7), 4);
        assert_eq!(utf16_offset(s, 8), 5);
        assert_eq!(utf16_offset(s, 5), 2, "inside a char rounds down");
        assert_eq!(utf16_offset(s, 99), 5);
    }

    #[test]
    fn unit_lengths_become_byte_lengths() {
        let s = "a\u{e9}\u{1f600}";
        assert_eq!(
            bytes_before(s, 1),
            4,
            "half a surrogate pair takes the emoji"
        );
        assert_eq!(bytes_before(s, 2), 4);
        assert_eq!(bytes_before(s, 3), 6);
        assert_eq!(bytes_before(s, 9), 7);
        assert_eq!(bytes_after(s, 2), 3);
        assert_eq!(bytes_after(s, 0), 0);
    }

    #[test]
    fn deletes_go_around_the_selection() {
        let u = TextInputUpdate {
            delete_before: 1,
            delete_after: 1,
            ..Default::default()
        };
        // "h\u{e9}llo w\u{f6}rld" with "llo" selected backwards (cursor before anchor).
        let s = ("h\u{e9}llo w\u{f6}rld".to_string(), 3, 6);
        assert_eq!(delete_bytes(Some(&s), &u), (2, 1));
        assert_eq!(delete_bytes(None, &u), (1, 1));
        let past = ("ab".to_string(), 9, -4);
        assert_eq!(delete_bytes(Some(&past), &u), (0, 0));
    }
}
