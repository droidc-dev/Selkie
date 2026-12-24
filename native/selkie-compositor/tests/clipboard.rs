//! The clipboard between a real Wayland client and the platform, over the compositor's socket.

use selkie_compositor::{server, MemoryClipboard};
use std::io::Read;
use std::os::fd::{AsFd, OwnedFd};
use std::os::unix::net::UnixStream;
use std::time::{Duration, Instant};
use wayland_client::protocol::{
    wl_buffer, wl_callback, wl_compositor, wl_data_device, wl_data_device_manager, wl_data_offer,
    wl_data_source, wl_keyboard, wl_registry, wl_seat, wl_shm, wl_shm_pool, wl_surface,
};
use wayland_client::{event_created_child, Connection, Dispatch, EventQueue, QueueHandle, WEnum};
use wayland_protocols::xdg::shell::client::{xdg_surface, xdg_toplevel, xdg_wm_base};

#[derive(Default)]
struct Client {
    compositor: Option<wl_compositor::WlCompositor>,
    shm: Option<wl_shm::WlShm>,
    wm: Option<xdg_wm_base::XdgWmBase>,
    seat: Option<wl_seat::WlSeat>,
    ddm: Option<wl_data_device_manager::WlDataDeviceManager>,
    acked: u32,
    /// Selection and keyboard events, in order.
    events: Vec<&'static str>,
    /// MIME types of the offer being announced.
    offering: Vec<String>,
    /// The current selection and its MIME types.
    selection: Option<(wl_data_offer::WlDataOffer, Vec<String>)>,
    selections: u32,
    /// What the client's own data source serves.
    copied: String,
    sends: u32,
    cancelled: u32,
    /// Drag events, in order, and the offer the last enter carried with its MIME types.
    drags: Vec<String>,
    dragged: Option<(wl_data_offer::WlDataOffer, Vec<String>)>,
}

impl Dispatch<wl_registry::WlRegistry, ()> for Client {
    fn event(
        c: &mut Self,
        r: &wl_registry::WlRegistry,
        e: wl_registry::Event,
        _: &(),
        _: &Connection,
        qh: &QueueHandle<Self>,
    ) {
        if let wl_registry::Event::Global {
            name, interface, ..
        } = e
        {
            match interface.as_str() {
                "wl_compositor" => c.compositor = Some(r.bind(name, 4, qh, ())),
                "wl_shm" => c.shm = Some(r.bind(name, 1, qh, ())),
                "xdg_wm_base" => c.wm = Some(r.bind(name, 2, qh, ())),
                "wl_seat" => c.seat = Some(r.bind(name, 5, qh, ())),
                "wl_data_device_manager" => c.ddm = Some(r.bind(name, 3, qh, ())),
                _ => {}
            }
        }
    }
}

impl Dispatch<xdg_surface::XdgSurface, ()> for Client {
    fn event(
        c: &mut Self,
        s: &xdg_surface::XdgSurface,
        e: xdg_surface::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        if let xdg_surface::Event::Configure { serial } = e {
            s.ack_configure(serial);
            c.acked += 1;
        }
    }
}

impl Dispatch<xdg_wm_base::XdgWmBase, ()> for Client {
    fn event(
        _: &mut Self,
        w: &xdg_wm_base::XdgWmBase,
        e: xdg_wm_base::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        if let xdg_wm_base::Event::Ping { serial } = e {
            w.pong(serial);
        }
    }
}

impl Dispatch<wl_seat::WlSeat, ()> for Client {
    fn event(
        _: &mut Self,
        s: &wl_seat::WlSeat,
        e: wl_seat::Event,
        _: &(),
        _: &Connection,
        qh: &QueueHandle<Self>,
    ) {
        if let wl_seat::Event::Capabilities {
            capabilities: WEnum::Value(caps),
        } = e
        {
            if caps.contains(wl_seat::Capability::Keyboard) {
                s.get_keyboard(qh, ());
            }
        }
    }
}

impl Dispatch<wl_keyboard::WlKeyboard, ()> for Client {
    fn event(
        c: &mut Self,
        _: &wl_keyboard::WlKeyboard,
        e: wl_keyboard::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        if let wl_keyboard::Event::Enter { .. } = e {
            c.events.push("enter");
        }
    }
}

impl Dispatch<wl_data_device::WlDataDevice, ()> for Client {
    fn event(
        c: &mut Self,
        _: &wl_data_device::WlDataDevice,
        e: wl_data_device::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        match e {
            wl_data_device::Event::DataOffer { .. } => c.offering.clear(),
            wl_data_device::Event::Enter { x, y, id, .. } => {
                c.drags.push(format!("enter {x} {y}"));
                c.dragged = id.map(|o| (o, std::mem::take(&mut c.offering)));
            }
            wl_data_device::Event::Motion { .. } => c.drags.push("motion".into()),
            wl_data_device::Event::Drop => c.drags.push("drop".into()),
            wl_data_device::Event::Leave => c.drags.push("leave".into()),
            wl_data_device::Event::Selection { id } => {
                c.selections += 1;
                c.events.push(if id.is_some() {
                    "selection"
                } else {
                    "no selection"
                });
                c.selection = id.map(|o| (o, std::mem::take(&mut c.offering)));
            }
            _ => {}
        }
    }

    event_created_child!(Client, wl_data_device::WlDataDevice, [
        wl_data_device::EVT_DATA_OFFER_OPCODE => (wl_data_offer::WlDataOffer, ()),
    ]);
}

impl Dispatch<wl_data_offer::WlDataOffer, ()> for Client {
    fn event(
        c: &mut Self,
        _: &wl_data_offer::WlDataOffer,
        e: wl_data_offer::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        match e {
            wl_data_offer::Event::Offer { mime_type } => c.offering.push(mime_type),
            wl_data_offer::Event::SourceActions { .. } => c.drags.push("source_actions".into()),
            wl_data_offer::Event::Action { .. } => c.drags.push("action".into()),
            _ => {}
        }
    }
}

impl Dispatch<wl_data_source::WlDataSource, ()> for Client {
    fn event(
        c: &mut Self,
        _: &wl_data_source::WlDataSource,
        e: wl_data_source::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        match e {
            wl_data_source::Event::Send { fd, .. } => {
                c.sends += 1;
                rustix::io::write(&fd, c.copied.as_bytes()).unwrap();
            }
            wl_data_source::Event::Cancelled => c.cancelled += 1,
            _ => {}
        }
    }
}

wayland_client::delegate_noop!(Client: ignore wl_compositor::WlCompositor);
wayland_client::delegate_noop!(Client: ignore wl_shm::WlShm);
wayland_client::delegate_noop!(Client: ignore wl_shm_pool::WlShmPool);
wayland_client::delegate_noop!(Client: ignore wl_surface::WlSurface);
wayland_client::delegate_noop!(Client: ignore wl_buffer::WlBuffer);
wayland_client::delegate_noop!(Client: ignore wl_callback::WlCallback);
wayland_client::delegate_noop!(Client: ignore xdg_toplevel::XdgToplevel);
wayland_client::delegate_noop!(Client: ignore wl_data_device_manager::WlDataDeviceManager);

fn until(q: &mut EventQueue<Client>, c: &mut Client, what: &str, f: impl Fn(&Client) -> bool) {
    let deadline = Instant::now() + Duration::from_secs(5);
    while !f(c) {
        assert!(Instant::now() < deadline, "timed out waiting for {what}");
        q.roundtrip(c).unwrap();
        std::thread::sleep(Duration::from_millis(10));
    }
}

fn connect(socket: &std::path::Path) -> (Connection, EventQueue<Client>, Client) {
    let conn = Connection::from_socket(UnixStream::connect(socket).unwrap()).unwrap();
    let mut q = conn.new_event_queue();
    conn.display().get_registry(&q.handle(), ());
    let mut c = Client::default();
    q.roundtrip(&mut c).unwrap();
    q.roundtrip(&mut c).unwrap();
    (conn, q, c)
}

/// Maps a full-screen toplevel with one buffer, which gives it keyboard focus.
fn map(q: &mut EventQueue<Client>, c: &mut Client) -> wl_surface::WlSurface {
    let qh = q.handle();
    let surface = c.compositor.as_ref().unwrap().create_surface(&qh, ());
    let xs = c.wm.as_ref().unwrap().get_xdg_surface(&surface, &qh, ());
    let _top = xs.get_toplevel(&qh, ());
    surface.commit();
    until(q, c, "configure", |c| c.acked > 0);
    let (w, h) = (16, 16);
    let fd = rustix::fs::memfd_create("test", rustix::fs::MemfdFlags::CLOEXEC).unwrap();
    rustix::io::write(&fd, &vec![0u8; w * h * 4]).unwrap();
    let pool = c
        .shm
        .as_ref()
        .unwrap()
        .create_pool(fd.as_fd(), (w * h * 4) as i32, &qh, ());
    let buf = pool.create_buffer(
        0,
        w as i32,
        h as i32,
        (w * 4) as i32,
        wl_shm::Format::Xrgb8888,
        &qh,
        (),
    );
    surface.attach(Some(&buf), 0, 0);
    surface.commit();
    until(q, c, "keyboard focus", |c| c.events.contains(&"enter"));
    surface
}

fn device(q: &mut EventQueue<Client>, c: &mut Client) -> wl_data_device::WlDataDevice {
    let d = c
        .ddm
        .as_ref()
        .unwrap()
        .get_data_device(c.seat.as_ref().unwrap(), &q.handle(), ());
    q.roundtrip(c).unwrap();
    d
}

/// Reads the selection as `mime` the way a client pastes: a pipe handed to wl_data_offer.receive.
fn paste(conn: &Connection, offer: &wl_data_offer::WlDataOffer, mime: &str) -> String {
    let (r, w): (OwnedFd, OwnedFd) =
        rustix::pipe::pipe_with(rustix::pipe::PipeFlags::CLOEXEC).unwrap();
    offer.receive(mime.into(), w.as_fd());
    conn.flush().unwrap();
    drop(w);
    let mut out = String::new();
    std::fs::File::from(r).read_to_string(&mut out).unwrap();
    out
}

fn wait_copied(clip: &MemoryClipboard, want: &str) {
    let deadline = Instant::now() + Duration::from_secs(5);
    while clip.0.lock().unwrap().as_deref() != Some(want) {
        assert!(
            Instant::now() < deadline,
            "timed out waiting for {want:?}, have {:?}",
            clip.0.lock().unwrap()
        );
        std::thread::sleep(Duration::from_millis(10));
    }
}

#[test]
fn guest_copy_reaches_the_platform() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();
    let clip = MemoryClipboard::default();
    h.send(server::Command::ClipboardSink(Some(Box::new(clip.clone()))));

    let (_conn, mut q, mut c) = connect(&socket);
    let _surface = map(&mut q, &mut c);
    let dev = device(&mut q, &mut c);
    let qh = q.handle();

    c.copied = "hello from the guest".into();
    let src = c.ddm.as_ref().unwrap().create_data_source(&qh, ());
    src.offer("text/html".into());
    src.offer("text/plain;charset=utf-8".into());
    dev.set_selection(Some(&src), 1);
    until(&mut q, &mut c, "the compositor reads the selection", |c| {
        c.sends == 1
    });
    wait_copied(&clip, "hello from the guest");

    // The client is offered its own selection back, with its MIME types.
    until(&mut q, &mut c, "selection", |c| c.selection.is_some());
    let mimes = &c.selection.as_ref().unwrap().1;
    assert!(mimes.contains(&"text/html".to_string()), "{mimes:?}");

    // Android echoing the copied text back changes nothing.
    h.send(server::Command::Clipboard(Some(
        "hello from the guest".into(),
    )));
    q.roundtrip(&mut c).unwrap();
    std::thread::sleep(Duration::from_millis(50));
    q.roundtrip(&mut c).unwrap();
    assert_eq!(c.cancelled, 0, "the echo replaced the guest's selection");

    // Copying something else on Android takes over the selection.
    h.send(server::Command::Clipboard(Some("from android".into())));
    until(&mut q, &mut c, "cancelled", |c| c.cancelled == 1);
    until(&mut q, &mut c, "platform selection", |c| {
        c.selection
            .as_ref()
            .is_some_and(|(_, m)| m.contains(&"UTF8_STRING".to_string()))
    });
    h.stop();
}

#[test]
fn platform_text_is_pasted_and_offered_before_enter() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();
    h.send(server::Command::Clipboard(Some("héllo ✓".into())));

    // The data device exists before the client has focus: the selection arrives with focus,
    // before wl_keyboard.enter.
    let (conn, mut q, mut c) = connect(&socket);
    let _dev = device(&mut q, &mut c);
    assert_eq!(c.selections, 0, "no selection before focus");
    let _surface = map(&mut q, &mut c);
    assert_eq!(c.events, ["selection", "enter"]);

    let (offer, mimes) = c.selection.clone().unwrap();
    for m in [
        "text/plain;charset=utf-8",
        "text/plain",
        "UTF8_STRING",
        "TEXT",
        "STRING",
    ] {
        assert!(mimes.contains(&m.to_string()), "{m} offered: {mimes:?}");
    }
    assert_eq!(paste(&conn, &offer, "text/plain;charset=utf-8"), "héllo ✓");

    // The platform's clipboard no longer has text: the selection is cleared.
    h.send(server::Command::Clipboard(None));
    until(&mut q, &mut c, "cleared", |c| c.selection.is_none());
    assert_eq!(c.events.last(), Some(&"no selection"));
    h.stop();
}

#[test]
fn copy_between_guest_clients_without_a_platform_sink() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();

    let (conn, mut q, mut c) = connect(&socket);
    let _surface = map(&mut q, &mut c);
    let dev = device(&mut q, &mut c);
    c.copied = "in the guest".into();
    let src = c.ddm.as_ref().unwrap().create_data_source(&q.handle(), ());
    src.offer("UTF8_STRING".into());
    dev.set_selection(Some(&src), 1);
    until(&mut q, &mut c, "selection", |c| c.selection.is_some());
    assert_eq!(c.sends, 0, "nothing is read with no platform sink");

    // Pasting reaches the source through the compositor. The source answers on the client's
    // own queue, so the paste reads on another thread while this one dispatches.
    let offer = c.selection.clone().unwrap().0;
    let conn2 = conn.clone();
    let reader = std::thread::spawn(move || paste(&conn2, &offer, "UTF8_STRING"));
    until(&mut q, &mut c, "send", |c| c.sends == 1);
    // The source wrote and dropped its end; the compositor forwarded the same pipe.
    assert_eq!(reader.join().unwrap(), "in the guest");

    // The source goes away: so does the selection.
    src.destroy();
    until(&mut q, &mut c, "cleared", |c| c.selection.is_none());
    h.stop();
}

#[test]
fn a_copied_image_reaches_the_platform_and_a_platform_image_is_pasted() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();
    let clip = MemoryClipboard::default();
    h.send(server::Command::ClipboardSink(Some(Box::new(clip.clone()))));

    let (conn, mut q, mut c) = connect(&socket);
    let _surface = map(&mut q, &mut c);
    let dev = device(&mut q, &mut c);
    let qh = q.handle();

    // A selection with no text and a PNG: the image is what the platform gets.
    c.copied = "PNG, not really".into();
    let src = c.ddm.as_ref().unwrap().create_data_source(&qh, ());
    src.offer("image/bmp".into());
    src.offer("image/png".into());
    dev.set_selection(Some(&src), 1);
    until(&mut q, &mut c, "the compositor reads the image", |c| {
        c.sends == 1
    });
    let deadline = Instant::now() + Duration::from_secs(5);
    while clip.1.lock().unwrap().is_none() {
        assert!(Instant::now() < deadline, "timed out waiting for the image");
        std::thread::sleep(Duration::from_millis(10));
    }
    let (mime, bytes) = clip.1.lock().unwrap().clone().unwrap();
    assert_eq!(mime, "image/png");
    assert_eq!(bytes, c.copied.as_bytes());
    assert!(clip.0.lock().unwrap().is_none(), "no text was copied");

    // An image copied on Android takes over, offered under its own type only.
    h.send(server::Command::ClipboardImage(
        "image/png".into(),
        b"png bytes".to_vec(),
    ));
    until(&mut q, &mut c, "cancelled", |c| c.cancelled == 1);
    until(&mut q, &mut c, "platform image", |c| {
        c.selection
            .as_ref()
            .is_some_and(|(_, m)| m == &["image/png".to_string()])
    });
    let offer = c.selection.clone().unwrap().0;
    assert_eq!(paste(&conn, &offer, "image/png"), "png bytes");

    // A type clients aren't offered is dropped, and the selection stays.
    let before = c.selections;
    h.send(server::Command::ClipboardImage(
        "image/svg+xml".into(),
        b"<svg/>".to_vec(),
    ));
    q.roundtrip(&mut c).unwrap();
    std::thread::sleep(Duration::from_millis(50));
    q.roundtrip(&mut c).unwrap();
    assert_eq!(c.selections, before);

    // Android's clipboard emptied: the image goes too.
    h.send(server::Command::Clipboard(None));
    until(&mut q, &mut c, "cleared", |c| c.selection.is_none());
    h.stop();
}

#[test]
fn a_platform_drop_arrives_as_one_whole_drag_the_client_can_read() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();

    let (conn, mut q, mut c) = connect(&socket);
    let _surface = map(&mut q, &mut c);
    let _dev = device(&mut q, &mut c);

    h.send(server::Command::Drop {
        x: 10.0,
        y: 20.0,
        mime: "text/plain".into(),
        bytes: "dropped from Android".into(),
    });
    until(&mut q, &mut c, "drop", |c| {
        c.drags.last().is_some_and(|d| d == "drop")
    });
    // The point is in the surface's own coordinates (the test surface is smaller than the output).
    assert!(c.drags[1].starts_with("enter "), "{:?}", c.drags);
    c.drags[1] = "enter".into();
    assert_eq!(
        c.drags,
        ["source_actions", "enter", "motion", "action", "drop"]
    );
    let (offer, mimes) = c.dragged.clone().unwrap();
    assert!(
        mimes.contains(&"text/plain;charset=utf-8".to_string()),
        "{mimes:?}"
    );
    assert_eq!(
        paste(&conn, &offer, "text/plain;charset=utf-8"),
        "dropped from Android"
    );
    offer.finish();
    offer.destroy();

    // The selection is untouched by a drop, and a type that isn't carried does nothing.
    assert!(c.selection.is_none());
    c.drags.clear();
    h.send(server::Command::Drop {
        x: 1.0,
        y: 1.0,
        mime: "application/x-thing".into(),
        bytes: vec![1],
    });
    q.roundtrip(&mut c).unwrap();
    std::thread::sleep(Duration::from_millis(50));
    q.roundtrip(&mut c).unwrap();
    assert!(c.drags.is_empty(), "{:?}", c.drags);
    h.stop();
}

#[test]
fn a_drag_a_client_starts_is_handed_to_the_platform_and_ends() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();
    let clip = MemoryClipboard::default();
    h.send(server::Command::ClipboardSink(Some(Box::new(clip.clone()))));

    let (_conn, mut q, mut c) = connect(&socket);
    let surface = map(&mut q, &mut c);
    let dev = device(&mut q, &mut c);
    let qh = q.handle();

    c.copied = "dragged out of Linux".into();
    let src = c.ddm.as_ref().unwrap().create_data_source(&qh, ());
    src.offer("text/plain;charset=utf-8".into());
    dev.start_drag(Some(&src), &surface, None, 1);
    until(&mut q, &mut c, "the drag is read and ended", |c| {
        c.sends == 1 && c.cancelled == 1
    });
    let deadline = Instant::now() + Duration::from_secs(5);
    while clip.2.lock().unwrap().is_none() {
        assert!(Instant::now() < deadline, "timed out waiting for the drag");
        std::thread::sleep(Duration::from_millis(10));
    }
    let (mime, bytes) = clip.2.lock().unwrap().clone().unwrap();
    assert_eq!(mime, "text/plain");
    assert_eq!(bytes, c.copied.as_bytes());
    assert!(clip.0.lock().unwrap().is_none(), "a drag is not a copy");

    // Something the platform doesn't carry just ends, unread.
    let other = c.ddm.as_ref().unwrap().create_data_source(&qh, ());
    other.offer("application/x-thing".into());
    dev.start_drag(Some(&other), &surface, None, 2);
    until(&mut q, &mut c, "cancelled", |c| c.cancelled == 2);
    assert_eq!(c.sends, 1);
    h.stop();
}
