//! The clipboard: `wl_data_device` selection between clients, and between clients and the platform
//! (Android's clipboard, through [`ClipboardSink`] and [`Command::Clipboard`](super::Command)).
//!
//! A client's `set_selection` becomes the selection and is offered to the client with keyboard
//! focus, right before its `wl_keyboard.enter` and whenever the selection changes while it has
//! focus. When the new selection has text and the platform listens, its text is read (off the
//! compositor thread, capped at [`MAX_TEXT`] and [`TIMEOUT`]) and handed to the sink. Text the
//! platform sets becomes a selection served by the compositor itself.
//!
//! Text and PNG or JPEG images are carried. The platform can drop either onto a surface
//! ([`State::platform_drop`]), and a drag a client starts is handed to the platform to carry
//! (`start_drag`). Files come later.

use super::State;
use crate::ClipboardSink;
use std::collections::HashMap;
use std::os::fd::{AsFd, OwnedFd};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use wayland_server::backend::{ClientId, ObjectId};
use wayland_server::protocol::{
    wl_data_device, wl_data_device_manager, wl_data_offer, wl_data_source, wl_surface,
};
use wayland_server::{Client, DataInit, Dispatch, DisplayHandle, GlobalDispatch, New, Resource};

/// Text MIME types, best first: what the compositor offers for platform text, and what it looks
/// for in a client's selection.
pub const TEXT_MIMES: [&str; 5] = [
    "text/plain;charset=utf-8",
    "UTF8_STRING",
    "text/plain",
    "TEXT",
    "STRING",
];

/// Image types carried to and from the platform, best first. PNG is what Android apps paste.
pub const IMAGE_MIMES: [&str; 2] = ["image/png", "image/jpeg"];

/// Largest image carried either way.
pub const MAX_IMAGE: usize = 16 << 20;

/// The best image MIME type among `mimes`.
pub fn image_mime(mimes: &[String]) -> Option<&'static str> {
    IMAGE_MIMES
        .iter()
        .copied()
        .find(|t| mimes.iter().any(|m| m.eq_ignore_ascii_case(t)))
}

/// Largest selection text handed to the platform (Android's clipboard goes through binder).
pub const MAX_TEXT: usize = 1 << 20;

/// How long a client may take to write its selection, or to read the platform's.
pub const TIMEOUT: Duration = Duration::from_secs(5);

/// What the selection is.
#[derive(Default)]
pub(super) enum Selection {
    #[default]
    None,
    /// A client's data source.
    Client(wl_data_source::WlDataSource),
    /// Text from the platform, served by the compositor.
    Platform(Arc<str>),
    /// An image from the platform, served by the compositor under its one MIME type.
    PlatformImage(Arc<str>, Arc<[u8]>),
}

/// Shared with the reader threads.
#[derive(Default)]
struct Shared {
    sink: Option<Box<dyn ClipboardSink>>,
    /// The last text handed to the sink, so the platform echoing it back changes nothing.
    last_copied: Option<String>,
}

#[derive(Default)]
pub(super) struct Clipboard {
    devices: Vec<wl_data_device::WlDataDevice>,
    /// MIME types each live data source offers.
    sources: HashMap<ObjectId, Vec<String>>,
    selection: Selection,
    shared: Arc<Mutex<Shared>>,
}

/// What a `wl_data_offer` hands out.
pub(super) enum OfferData {
    Client(wl_data_source::WlDataSource),
    Platform(Arc<str>),
    PlatformImage(Arc<[u8]>),
    /// Something dropped from the platform: served whatever type is asked of those offered.
    Drop(Arc<[u8]>),
}

/// The best text MIME type among `mimes`.
pub fn text_mime(mimes: &[String]) -> Option<&str> {
    TEXT_MIMES
        .iter()
        .find(|t| mimes.iter().any(|m| m.eq_ignore_ascii_case(t)))
        .copied()
}

/// Reads `fd` to the end, giving up past `max` bytes or `timeout`. `None` when it gave up.
pub fn read_all(fd: OwnedFd, max: usize, timeout: Duration) -> Option<Vec<u8>> {
    let deadline = Instant::now() + timeout;
    let mut out = Vec::new();
    let mut buf = [0u8; 8192];
    loop {
        let left = deadline.checked_duration_since(Instant::now())?;
        let mut fds = [rustix::event::PollFd::new(
            &fd,
            rustix::event::PollFlags::IN,
        )];
        let t = rustix::event::Timespec {
            tv_sec: left.as_secs() as _,
            tv_nsec: left.subsec_nanos() as _,
        };
        match rustix::event::poll(&mut fds, Some(&t)) {
            Ok(0) => return None,
            Ok(_) | Err(rustix::io::Errno::INTR) => {}
            Err(_) => return None,
        }
        match rustix::io::read(&fd, &mut buf) {
            Ok(0) => return Some(out),
            Ok(n) => {
                if out.len() + n > max {
                    return None;
                }
                out.extend_from_slice(&buf[..n]);
            }
            Err(rustix::io::Errno::INTR | rustix::io::Errno::AGAIN) => {}
            Err(_) => return None,
        }
    }
}

/// Writes all of `data` to `fd` (blocking or not), giving up after `timeout`.
pub fn write_all(fd: &OwnedFd, mut data: &[u8], timeout: Duration) -> bool {
    let deadline = Instant::now() + timeout;
    while !data.is_empty() {
        match rustix::io::write(fd, data) {
            Ok(n) => data = &data[n..],
            Err(rustix::io::Errno::INTR) => {}
            Err(rustix::io::Errno::AGAIN) => {
                let Some(left) = deadline.checked_duration_since(Instant::now()) else {
                    return false;
                };
                let mut fds = [rustix::event::PollFd::new(
                    fd,
                    rustix::event::PollFlags::OUT,
                )];
                let t = rustix::event::Timespec {
                    tv_sec: left.as_secs() as _,
                    tv_nsec: left.subsec_nanos() as _,
                };
                if !matches!(rustix::event::poll(&mut fds, Some(&t)), Ok(n) if n > 0) {
                    return false;
                }
            }
            Err(_) => return false,
        }
    }
    true
}

fn spawn(name: &str, f: impl FnOnce() + Send + 'static) {
    if let Err(e) = std::thread::Builder::new().name(name.into()).spawn(f) {
        eprintln!("selkie-compositor: {name}: {e}");
    }
}

impl State {
    /// The surface with keyboard focus (the shown toplevel, or in app mode a grabbing popup).
    pub(super) fn kb_surface(&self) -> Option<wl_surface::WlSurface> {
        let id = if self.app.is_some() {
            self.kb_focus.as_ref()
        } else {
            self.focus.as_ref()
        };
        id.and_then(|i| self.surfaces.get(i))
            .and_then(|s| s.resource.clone())
    }

    /// Sends the selection to the data devices of the client with keyboard focus.
    pub(super) fn offer_selection(&mut self) {
        let Some(surface) = self.kb_surface() else {
            return;
        };
        let Some(client) = surface.client() else {
            return;
        };
        let devices: Vec<_> = self
            .clipboard
            .devices
            .iter()
            .filter(|d| d.client().is_some_and(|c| c.id() == client.id()))
            .cloned()
            .collect();
        for d in devices {
            self.offer_to(&client, &d);
        }
    }

    fn offer_to(&self, client: &Client, device: &wl_data_device::WlDataDevice) {
        let (data, mimes): (OfferData, Vec<String>) = match &self.clipboard.selection {
            Selection::None => return device.selection(None),
            Selection::Client(src) => (
                OfferData::Client(src.clone()),
                self.clipboard
                    .sources
                    .get(&src.id())
                    .cloned()
                    .unwrap_or_default(),
            ),
            Selection::Platform(text) => (
                OfferData::Platform(text.clone()),
                TEXT_MIMES.iter().map(|m| (*m).to_string()).collect(),
            ),
            Selection::PlatformImage(mime, bytes) => (
                OfferData::PlatformImage(bytes.clone()),
                vec![mime.to_string()],
            ),
        };
        let Some(dh) = self.dh.as_ref() else { return };
        let Ok(offer) = client.create_resource::<wl_data_offer::WlDataOffer, OfferData, State>(
            dh,
            device.version(),
            data,
        ) else {
            return;
        };
        device.data_offer(&offer);
        for m in mimes {
            offer.offer(m);
        }
        device.selection(Some(&offer));
    }

    fn set_selection(&mut self, sel: Selection) {
        if let Selection::Client(old) = &self.clipboard.selection {
            let replaced = match &sel {
                Selection::Client(new) => new.id() != old.id(),
                _ => true,
            };
            if replaced {
                old.cancelled();
            }
        }
        self.clipboard.selection = sel;
        self.copy_to_platform();
        self.offer_selection();
    }

    /// Reads a client selection's text for the platform sink, if there is one.
    fn copy_to_platform(&self) {
        let Selection::Client(src) = &self.clipboard.selection else {
            return;
        };
        if self.clipboard.shared.lock().unwrap().sink.is_none() {
            return;
        }
        let mimes = self
            .clipboard
            .sources
            .get(&src.id())
            .map(Vec::as_slice)
            .unwrap_or_default();
        let Some(mime) = text_mime(mimes) else {
            // No text: an image, if it offers one.
            let Some(mime) = image_mime(mimes) else {
                return;
            };
            let Ok((r, w)) = rustix::pipe::pipe_with(rustix::pipe::PipeFlags::CLOEXEC) else {
                return;
            };
            src.send(mime.to_string(), w.as_fd());
            drop(w);
            let shared = self.clipboard.shared.clone();
            spawn("selkie-clipboard-image", move || {
                let Some(bytes) = read_all(r, MAX_IMAGE, TIMEOUT) else {
                    return;
                };
                if bytes.is_empty() {
                    return;
                }
                let mut s = shared.lock().unwrap();
                if let Some(sink) = s.sink.as_mut() {
                    sink.copied_image(mime, bytes);
                    s.last_copied = None;
                }
            });
            return;
        };
        let Ok((r, w)) = rustix::pipe::pipe_with(rustix::pipe::PipeFlags::CLOEXEC) else {
            return;
        };
        src.send(mime.to_string(), w.as_fd());
        drop(w);
        let shared = self.clipboard.shared.clone();
        spawn("selkie-clipboard-read", move || {
            let Some(bytes) = read_all(r, MAX_TEXT, TIMEOUT) else {
                return;
            };
            let text = String::from_utf8_lossy(&bytes).into_owned();
            let mut s = shared.lock().unwrap();
            if let Some(sink) = s.sink.as_mut() {
                sink.copied(text.clone());
                s.last_copied = Some(text);
            }
        });
    }

    pub(super) fn set_clipboard_sink(&mut self, sink: Option<Box<dyn ClipboardSink>>) {
        let had = {
            let mut s = self.clipboard.shared.lock().unwrap();
            let had = s.sink.is_some();
            s.sink = sink;
            s.last_copied = None;
            had
        };
        // A sink that just arrived gets the client selection already there.
        if !had {
            self.copy_to_platform();
        }
    }

    /// A client started a drag. The compositor doesn't run drags itself: text or an image is read
    /// whole and handed to the platform, which carries it as its own drag (and may drop it back
    /// here, see [`State::platform_drop`]). Either way the client's drag ends at once, so it never
    /// waits; one with nothing the platform carries, or with no platform listening, just ends.
    fn start_drag(&mut self, src: wl_data_source::WlDataSource) {
        let mimes = self
            .clipboard
            .sources
            .get(&src.id())
            .cloned()
            .unwrap_or_default();
        let listening = self.clipboard.shared.lock().unwrap().sink.is_some();
        let pick = text_mime(&mimes)
            .map(|m| (m.to_string(), "text/plain", MAX_TEXT))
            .or_else(|| image_mime(&mimes).map(|m| (m.to_string(), m, MAX_IMAGE)));
        let (Some((ask, kind, max)), true) = (pick, listening) else {
            return src.cancelled();
        };
        let Ok((r, w)) = rustix::pipe::pipe_with(rustix::pipe::PipeFlags::CLOEXEC) else {
            return src.cancelled();
        };
        src.send(ask, w.as_fd());
        drop(w);
        // Sent after the request to write, so the client still has its data when it hears.
        src.cancelled();
        let shared = self.clipboard.shared.clone();
        spawn("selkie-drag-read", move || {
            let Some(bytes) = read_all(r, max, TIMEOUT) else {
                return;
            };
            if bytes.is_empty() {
                return;
            }
            if let Some(sink) = shared.lock().unwrap().sink.as_mut() {
                sink.dragged(kind, bytes);
            }
        });
    }

    /// A drop from the platform at output pixel (x, y), onto the surface there: the whole drag in
    /// one go (offer, enter, motion, drop), since the platform only hands the data over when it is
    /// dropped. Text is offered under every text type, an image under its own. The client reads it
    /// through the offer like any drop. A nested session compositor ignores drags from its host, so
    /// this reaches apps shown on their own.
    pub(super) fn platform_drop(&mut self, x: f64, y: f64, mime: String, bytes: Vec<u8>) {
        if bytes.is_empty() || bytes.len() > MAX_IMAGE {
            return;
        }
        let mimes: Vec<String> = if mime.eq_ignore_ascii_case("text/plain") {
            TEXT_MIMES.iter().map(|m| (*m).to_string()).collect()
        } else if let Some(m) = image_mime(std::slice::from_ref(&mime)) {
            vec![m.to_string()]
        } else {
            return;
        };
        let Some((surface, sx, sy)) = self.drop_target(x, y) else {
            return;
        };
        let Some(client) = surface.client() else {
            return;
        };
        let Some(dh) = self.dh.clone() else { return };
        let devices: Vec<_> = self
            .clipboard
            .devices
            .iter()
            .filter(|d| d.client().is_some_and(|c| c.id() == client.id()))
            .cloned()
            .collect();
        let data: Arc<[u8]> = bytes.into();
        let t = self.time();
        for d in devices {
            let Ok(offer) = client.create_resource::<wl_data_offer::WlDataOffer, OfferData, State>(
                &dh,
                d.version(),
                OfferData::Drop(data.clone()),
            ) else {
                continue;
            };
            d.data_offer(&offer);
            for m in &mimes {
                offer.offer(m.clone());
            }
            if offer.version() >= 3 {
                offer.source_actions(wl_data_device_manager::DndAction::Copy);
            }
            let serial = self.next_serial();
            d.enter(serial, &surface, sx, sy, Some(&offer));
            d.motion(t, sx, sy);
            if offer.version() >= 3 {
                offer.action(wl_data_device_manager::DndAction::Copy);
            }
            d.drop();
        }
    }

    /// An image from the platform's clipboard. One of a type clients aren't offered, an empty one
    /// or one over [`MAX_IMAGE`] is dropped.
    pub(super) fn platform_image(&mut self, mime: String, bytes: Vec<u8>) {
        let Some(mime) = image_mime(std::slice::from_ref(&mime)) else {
            return;
        };
        if bytes.is_empty() || bytes.len() > MAX_IMAGE {
            return;
        }
        self.set_selection(Selection::PlatformImage(mime.into(), bytes.into()));
    }

    /// Text from the platform's clipboard (`None`: it has no text, which leaves a client's
    /// selection alone).
    pub(super) fn platform_clipboard(&mut self, text: Option<String>) {
        match text {
            None => {
                if matches!(
                    self.clipboard.selection,
                    Selection::Platform(_) | Selection::PlatformImage(..)
                ) {
                    self.set_selection(Selection::None);
                }
            }
            Some(t) => {
                let unchanged = match &self.clipboard.selection {
                    Selection::Platform(cur) => **cur == *t,
                    // The platform echoing back what a client copied.
                    Selection::Client(_) => {
                        self.clipboard.shared.lock().unwrap().last_copied.as_deref()
                            == Some(t.as_str())
                    }
                    Selection::None | Selection::PlatformImage(..) => false,
                };
                if !unchanged {
                    self.set_selection(Selection::Platform(t.into()));
                }
            }
        }
    }

    fn data_device_gone(&mut self, id: &ObjectId) {
        self.clipboard.devices.retain(|d| d.id() != *id);
    }

    fn source_gone(&mut self, id: &ObjectId) {
        self.clipboard.sources.remove(id);
        if matches!(&self.clipboard.selection, Selection::Client(s) if s.id() == *id) {
            self.clipboard.selection = Selection::None;
            self.offer_selection();
        }
    }
}

impl GlobalDispatch<wl_data_device_manager::WlDataDeviceManager, ()> for State {
    fn bind(
        _: &mut Self,
        _: &DisplayHandle,
        _: &Client,
        r: New<wl_data_device_manager::WlDataDeviceManager>,
        _: &(),
        di: &mut DataInit<'_, Self>,
    ) {
        di.init(r, ());
    }
}

impl Dispatch<wl_data_device_manager::WlDataDeviceManager, ()> for State {
    fn request(
        st: &mut Self,
        client: &Client,
        _: &wl_data_device_manager::WlDataDeviceManager,
        req: wl_data_device_manager::Request,
        _: &(),
        _: &DisplayHandle,
        di: &mut DataInit<'_, Self>,
    ) {
        match req {
            wl_data_device_manager::Request::CreateDataSource { id } => {
                let s = di.init(id, ());
                st.clipboard.sources.insert(s.id(), Vec::new());
            }
            wl_data_device_manager::Request::GetDataDevice { id, .. } => {
                let d = di.init(id, ());
                st.clipboard.devices.push(d.clone());
                let focused = st
                    .kb_surface()
                    .and_then(|s| s.client())
                    .is_some_and(|c| c.id() == client.id());
                if focused {
                    st.offer_to(client, &d);
                }
            }
            _ => {}
        }
    }
}

impl Dispatch<wl_data_source::WlDataSource, ()> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        s: &wl_data_source::WlDataSource,
        req: wl_data_source::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
        if let wl_data_source::Request::Offer { mime_type } = req {
            let mimes = st.clipboard.sources.entry(s.id()).or_default();
            if !mimes.contains(&mime_type) {
                mimes.push(mime_type);
            }
        }
    }

    fn destroyed(st: &mut Self, _: ClientId, s: &wl_data_source::WlDataSource, _: &()) {
        st.source_gone(&s.id());
    }
}

impl Dispatch<wl_data_device::WlDataDevice, ()> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        _: &wl_data_device::WlDataDevice,
        req: wl_data_device::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
        match req {
            wl_data_device::Request::SetSelection { source, .. } => {
                st.set_selection(source.map_or(Selection::None, Selection::Client));
            }
            wl_data_device::Request::StartDrag {
                source: Some(source),
                ..
            } => st.start_drag(source),
            _ => {}
        }
    }

    fn destroyed(st: &mut Self, _: ClientId, d: &wl_data_device::WlDataDevice, _: &()) {
        st.data_device_gone(&d.id());
    }
}

impl Dispatch<wl_data_offer::WlDataOffer, OfferData> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        _: &wl_data_offer::WlDataOffer,
        req: wl_data_offer::Request,
        data: &OfferData,
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
        let wl_data_offer::Request::Receive { mime_type, fd } = req else {
            return;
        };
        match data {
            // Only while it is still the selection: a stale offer gets nothing.
            OfferData::Client(src) => {
                if matches!(&st.clipboard.selection, Selection::Client(s) if s.id() == src.id())
                    && src.is_alive()
                {
                    src.send(mime_type, fd.as_fd());
                }
            }
            OfferData::Platform(text) => {
                let text = text.clone();
                spawn("selkie-clipboard-write", move || {
                    write_all(&fd, text.as_bytes(), TIMEOUT);
                });
            }
            OfferData::PlatformImage(bytes) | OfferData::Drop(bytes) => {
                let bytes = bytes.clone();
                spawn("selkie-clipboard-write", move || {
                    write_all(&fd, &bytes, TIMEOUT);
                });
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn picks_an_image_mime_only_from_the_carried_ones() {
        let m = |v: &[&str]| v.iter().map(|s| s.to_string()).collect::<Vec<_>>();
        assert_eq!(
            image_mime(&m(&["image/jpeg", "IMAGE/PNG"])),
            Some("image/png")
        );
        assert_eq!(image_mime(&m(&["image/jpeg"])), Some("image/jpeg"));
        assert_eq!(image_mime(&m(&["image/svg+xml", "text/plain"])), None);
    }

    #[test]
    fn picks_the_best_text_mime() {
        let m = |v: &[&str]| v.iter().map(|s| (*s).to_string()).collect::<Vec<_>>();
        assert_eq!(
            text_mime(&m(&["text/plain", "text/plain;charset=utf-8"])),
            Some("text/plain;charset=utf-8")
        );
        assert_eq!(text_mime(&m(&["TEXT", "UTF8_STRING"])), Some("UTF8_STRING"));
        assert_eq!(
            text_mime(&m(&["TEXT/PLAIN;CHARSET=UTF-8"])),
            Some("text/plain;charset=utf-8")
        );
        assert_eq!(text_mime(&m(&["image/png", "text/uri-list"])), None);
        assert_eq!(text_mime(&[]), None);
    }

    #[test]
    fn reads_to_the_end_within_the_cap() {
        let (r, w) = rustix::pipe::pipe().unwrap();
        rustix::io::write(&w, b"hello").unwrap();
        drop(w);
        assert_eq!(
            read_all(r, 16, Duration::from_secs(1)).as_deref(),
            Some(&b"hello"[..])
        );
    }

    #[test]
    fn gives_up_past_the_cap() {
        let (r, w) = rustix::pipe::pipe().unwrap();
        rustix::io::write(&w, b"0123456789").unwrap();
        drop(w);
        assert_eq!(read_all(r, 4, Duration::from_secs(1)), None);
    }

    #[test]
    fn gives_up_when_the_writer_never_closes() {
        let (r, w) = rustix::pipe::pipe().unwrap();
        rustix::io::write(&w, b"partial").unwrap();
        assert_eq!(read_all(r, 64, Duration::from_millis(50)), None);
        drop(w);
    }

    #[test]
    fn writes_everything() {
        let (r, w) = rustix::pipe::pipe().unwrap();
        assert!(write_all(&w, b"abc", Duration::from_secs(1)));
        drop(w);
        assert_eq!(
            read_all(r, 16, Duration::from_secs(1)).as_deref(),
            Some(&b"abc"[..])
        );
    }
}
