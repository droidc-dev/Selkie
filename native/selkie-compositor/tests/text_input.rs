//! Text input (zwp_text_input_v3) between a real Wayland client and the platform's input method.

use selkie_compositor::{server, MemoryTextInput, Surrounding, TextInputState, TextInputUpdate};
use std::os::fd::AsFd;
use std::os::unix::net::UnixStream;
use std::time::{Duration, Instant};
use wayland_client::protocol::{
    wl_buffer, wl_callback, wl_compositor, wl_keyboard, wl_registry, wl_seat, wl_shm, wl_shm_pool,
    wl_surface,
};
use wayland_client::{Connection, Dispatch, EventQueue, QueueHandle, WEnum};
use wayland_protocols::wp::text_input::zv3::client::{
    zwp_text_input_manager_v3, zwp_text_input_v3,
};
use wayland_protocols::xdg::shell::client::{xdg_surface, xdg_toplevel, xdg_wm_base};

#[derive(Default)]
struct Client {
    compositor: Option<wl_compositor::WlCompositor>,
    shm: Option<wl_shm::WlShm>,
    wm: Option<xdg_wm_base::XdgWmBase>,
    seat: Option<wl_seat::WlSeat>,
    tim: Option<zwp_text_input_manager_v3::ZwpTextInputManagerV3>,
    acked: u32,
    focused: bool,
    /// Text input events, in order, as short strings.
    events: Vec<String>,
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
                "zwp_text_input_manager_v3" => c.tim = Some(r.bind(name, 1, qh, ())),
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
            c.focused = true;
        }
    }
}

impl Dispatch<zwp_text_input_v3::ZwpTextInputV3, ()> for Client {
    fn event(
        c: &mut Self,
        _: &zwp_text_input_v3::ZwpTextInputV3,
        e: zwp_text_input_v3::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        use zwp_text_input_v3::Event;
        c.events.push(match e {
            Event::Enter { .. } => "enter".into(),
            Event::Leave { .. } => "leave".into(),
            Event::PreeditString {
                text,
                cursor_begin,
                cursor_end,
            } => format!(
                "preedit {} {cursor_begin} {cursor_end}",
                text.unwrap_or_default()
            ),
            Event::CommitString { text } => format!("commit {}", text.unwrap_or_default()),
            Event::DeleteSurroundingText {
                before_length,
                after_length,
            } => format!("delete {before_length} {after_length}"),
            Event::Done { serial } => format!("done {serial}"),
            _ => "other".into(),
        });
    }
}

wayland_client::delegate_noop!(Client: ignore wl_compositor::WlCompositor);
wayland_client::delegate_noop!(Client: ignore wl_shm::WlShm);
wayland_client::delegate_noop!(Client: ignore wl_shm_pool::WlShmPool);
wayland_client::delegate_noop!(Client: ignore wl_surface::WlSurface);
wayland_client::delegate_noop!(Client: ignore wl_buffer::WlBuffer);
wayland_client::delegate_noop!(Client: ignore wl_callback::WlCallback);
wayland_client::delegate_noop!(Client: ignore xdg_toplevel::XdgToplevel);
wayland_client::delegate_noop!(Client: ignore zwp_text_input_manager_v3::ZwpTextInputManagerV3);

fn until(q: &mut EventQueue<Client>, c: &mut Client, what: &str, f: impl Fn(&Client) -> bool) {
    let deadline = Instant::now() + Duration::from_secs(5);
    while !f(c) {
        assert!(
            Instant::now() < deadline,
            "timed out waiting for {what}: {:?}",
            c.events
        );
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

/// Maps a toplevel with one buffer, which gives it keyboard focus.
fn map(q: &mut EventQueue<Client>, c: &mut Client) -> wl_surface::WlSurface {
    map_with_geometry(q, c, None)
}

fn map_with_geometry(
    q: &mut EventQueue<Client>,
    c: &mut Client,
    geometry: Option<(i32, i32)>,
) -> wl_surface::WlSurface {
    let qh = q.handle();
    let surface = c.compositor.as_ref().unwrap().create_surface(&qh, ());
    let xs = c.wm.as_ref().unwrap().get_xdg_surface(&surface, &qh, ());
    let _top = xs.get_toplevel(&qh, ());
    if let Some((x, y)) = geometry {
        xs.set_window_geometry(x, y, 16, 16);
    }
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
    until(q, c, "keyboard focus", |c| c.focused);
    surface
}

fn text_input(q: &mut EventQueue<Client>, c: &mut Client) -> zwp_text_input_v3::ZwpTextInputV3 {
    let ti = c
        .tim
        .as_ref()
        .unwrap()
        .get_text_input(c.seat.as_ref().unwrap(), &q.handle(), ());
    q.roundtrip(c).unwrap();
    ti
}

/// Waits for the sink's latest state to be `want`.
fn wait_state(sink: &MemoryTextInput, want: &Option<TextInputState>) {
    let deadline = Instant::now() + Duration::from_secs(5);
    while sink.0.lock().unwrap().last() != Some(want) {
        assert!(
            Instant::now() < deadline,
            "timed out waiting for {want:?}, have {:?}",
            sink.0.lock().unwrap()
        );
        std::thread::sleep(Duration::from_millis(10));
    }
}

#[test]
fn a_focused_field_talks_to_the_input_method() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();
    let sink = MemoryTextInput::default();
    h.send(server::Command::TextInputSink(Some(Box::new(sink.clone()))));
    wait_state(&sink, &None);

    let (_conn, mut q, mut c) = connect(&socket);
    // Made before the surface has focus: enter comes with focus.
    let ti = text_input(&mut q, &mut c);
    assert!(c.events.is_empty(), "{:?}", c.events);
    let _surface = map(&mut q, &mut c);
    until(&mut q, &mut c, "enter", |c| c.events == ["enter"]);

    ti.enable();
    // "héllo" with the cursor after "hé" (3 bytes), nothing selected.
    ti.set_surrounding_text("héllo".into(), 3, 3);
    ti.set_content_type(
        zwp_text_input_v3::ContentHint::Spellcheck | zwp_text_input_v3::ContentHint::Completion,
        zwp_text_input_v3::ContentPurpose::Email,
    );
    ti.set_cursor_rectangle(4, 5, 1, 10);
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(
        &sink,
        &Some(TextInputState {
            surrounding: Some(Surrounding {
                text: "héllo".into(),
                cursor: 2,
                anchor: 2,
            }),
            hint: 0x3,
            purpose: 6,
            // The 16x16 frame is stretched over the 64x48 view.
            cursor_rect: Some([16, 15, 4, 30]),
            enables: 1,
        }),
    );

    // Android replaces "é" (one UTF-16 unit, two bytes) and composes after it.
    c.events.clear();
    h.send(server::Command::TextInput(TextInputUpdate {
        delete_before: 1,
        delete_after: 0,
        commit: Some("e".into()),
        preedit: Some("ll".into()),
    }));
    until(&mut q, &mut c, "done", |c| c.events.len() == 4);
    assert_eq!(
        c.events,
        ["delete 2 0", "commit e", "preedit ll 2 2", "done 1"]
    );

    // done counts the client's commits.
    ti.set_surrounding_text("hello".into(), 2, 2);
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    c.events.clear();
    h.send(server::Command::TextInput(TextInputUpdate {
        commit: Some("✓".into()),
        ..Default::default()
    }));
    until(&mut q, &mut c, "done", |c| c.events.len() == 2);
    assert_eq!(c.events, ["commit ✓", "done 2"]);

    ti.disable();
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(&sink, &None);

    // Nothing reaches a disabled field.
    c.events.clear();
    h.send(server::Command::TextInput(TextInputUpdate {
        commit: Some("x".into()),
        ..Default::default()
    }));
    q.roundtrip(&mut c).unwrap();
    std::thread::sleep(Duration::from_millis(50));
    q.roundtrip(&mut c).unwrap();
    assert!(c.events.is_empty(), "{:?}", c.events);
    h.stop();
}

#[test]
fn losing_focus_ends_the_field() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();
    let sink = MemoryTextInput::default();
    h.send(server::Command::TextInputSink(Some(Box::new(sink.clone()))));

    let (_conn, mut q, mut c) = connect(&socket);
    let surface = map(&mut q, &mut c);
    let ti = text_input(&mut q, &mut c);
    until(&mut q, &mut c, "enter", |c| c.events == ["enter"]);
    ti.enable();
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(
        &sink,
        &Some(TextInputState {
            enables: 1,
            ..Default::default()
        }),
    );

    surface.destroy();
    q.roundtrip(&mut c).unwrap();
    wait_state(&sink, &None);

    // A new surface gets focus: the text input is entered again but stays off until enabled.
    let _surface = map(&mut q, &mut c);
    until(&mut q, &mut c, "enter again", |c| {
        c.events.last().map(String::as_str) == Some("enter")
    });
    std::thread::sleep(Duration::from_millis(50));
    assert_eq!(sink.0.lock().unwrap().last(), Some(&None));
    h.stop();
}

#[test]
fn app_mode_reports_the_cursor_in_view_pixels() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start_app(&socket, 200, 100, 2.0, None).unwrap();
    let sink = MemoryTextInput::default();
    h.send(server::Command::TextInputSink(Some(Box::new(sink.clone()))));

    let (_conn, mut q, mut c) = connect(&socket);
    let _surface = map(&mut q, &mut c);
    let ti = text_input(&mut q, &mut c);
    until(&mut q, &mut c, "enter", |c| c.events == ["enter"]);
    ti.enable();
    ti.set_cursor_rectangle(10, 20, 2, 15);
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(
        &sink,
        &Some(TextInputState {
            cursor_rect: Some([20, 40, 4, 30]),
            enables: 1,
            ..Default::default()
        }),
    );
    h.stop();
}

#[test]
fn extreme_window_geometry_and_cursor_do_not_overflow() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start_app(&socket, 200, 100, 1.0, None).unwrap();
    let sink = MemoryTextInput::default();
    h.send(server::Command::TextInputSink(Some(Box::new(sink.clone()))));

    let (_conn, mut q, mut c) = connect(&socket);
    let _surface = map_with_geometry(&mut q, &mut c, Some((i32::MIN, i32::MAX)));
    let ti = text_input(&mut q, &mut c);
    until(&mut q, &mut c, "enter", |c| c.events == ["enter"]);
    ti.enable();
    ti.set_cursor_rectangle(1, i32::MIN, 2, 15);
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(
        &sink,
        &Some(TextInputState {
            cursor_rect: Some([i32::MAX, i32::MIN, 2, 15]),
            enables: 1,
            ..Default::default()
        }),
    );
    h.stop();
}

fn surrounding(text: &str, cursor: usize) -> TextInputState {
    TextInputState {
        surrounding: Some(Surrounding {
            text: text.into(),
            cursor,
            anchor: cursor,
        }),
        enables: 1,
        ..Default::default()
    }
}

#[test]
fn updates_count_against_the_text_they_leave() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();
    let sink = MemoryTextInput::default();
    h.send(server::Command::TextInputSink(Some(Box::new(sink.clone()))));

    let (_conn, mut q, mut c) = connect(&socket);
    let _surface = map(&mut q, &mut c);
    let ti = text_input(&mut q, &mut c);
    until(&mut q, &mut c, "enter", |c| c.events == ["enter"]);
    ti.enable();
    ti.set_surrounding_text("ab".into(), 2, 2);
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(&sink, &Some(surrounding("ab", 2)));

    // The keyboard commits "é", then takes it back before the client has said what it holds now:
    // the delete is the two bytes of "é", not the one of "b".
    c.events.clear();
    h.send(server::Command::TextInput(TextInputUpdate {
        commit: Some("\u{e9}".into()),
        ..Default::default()
    }));
    wait_state(&sink, &Some(surrounding("ab\u{e9}", 3)));
    h.send(server::Command::TextInput(TextInputUpdate {
        delete_before: 1,
        ..Default::default()
    }));
    until(&mut q, &mut c, "two updates", |c| c.events.len() == 4);
    assert_eq!(
        c.events,
        ["commit \u{e9}", "done 1", "delete 2 0", "done 1"]
    );
    wait_state(&sink, &Some(surrounding("ab", 2)));

    // A commit that leaves surrounding text alone keeps what the updates made of it.
    h.send(server::Command::TextInput(TextInputUpdate {
        commit: Some("\u{1f600}".into()),
        ..Default::default()
    }));
    wait_state(&sink, &Some(surrounding("ab\u{1f600}", 4)));
    ti.set_cursor_rectangle(0, 0, 1, 1);
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(
        &sink,
        &Some(TextInputState {
            cursor_rect: Some([0, 0, 4, 3]),
            ..surrounding("ab\u{1f600}", 4)
        }),
    );

    // The client's own surrounding text replaces it.
    ti.set_surrounding_text("xyz".into(), 1, 1);
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(
        &sink,
        &Some(TextInputState {
            cursor_rect: Some([0, 0, 4, 3]),
            ..surrounding("xyz", 1)
        }),
    );
    h.stop();
}

#[test]
fn enabling_again_asks_for_the_keyboard_again() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();
    let sink = MemoryTextInput::default();
    h.send(server::Command::TextInputSink(Some(Box::new(sink.clone()))));

    let (_conn, mut q, mut c) = connect(&socket);
    let _surface = map(&mut q, &mut c);
    let ti = text_input(&mut q, &mut c);
    until(&mut q, &mut c, "enter", |c| c.events == ["enter"]);
    let enabled = |n| {
        Some(TextInputState {
            enables: n,
            ..Default::default()
        })
    };
    ti.enable();
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(&sink, &enabled(1));

    // GTK sends enable again when the user taps the field that has focus (after hiding the
    // keyboard): the same state, but a new request.
    ti.enable();
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(&sink, &enabled(2));

    // Other commits don't ask again, nor does an enable that a disable takes back.
    ti.set_content_type(
        zwp_text_input_v3::ContentHint::None,
        zwp_text_input_v3::ContentPurpose::Normal,
    );
    ti.commit();
    ti.enable();
    ti.disable();
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(&sink, &None);
    ti.enable();
    ti.commit();
    q.roundtrip(&mut c).unwrap();
    wait_state(&sink, &enabled(3));
    let seen: Vec<_> = sink.0.lock().unwrap().clone();
    assert_eq!(seen, [None, enabled(1), enabled(2), None, enabled(3)]);
    h.stop();
}
