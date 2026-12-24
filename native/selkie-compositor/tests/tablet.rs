//! A stylus between the platform and a real Wayland client, over the compositor's socket.

use selkie_compositor::server;
use selkie_compositor::server::tablet::{Phase, Stylus};
use std::os::fd::AsFd;
use std::os::unix::net::UnixStream;
use std::time::{Duration, Instant};
use wayland_client::protocol::{
    wl_buffer, wl_callback, wl_compositor, wl_registry, wl_seat, wl_shm, wl_shm_pool, wl_surface,
    wl_touch,
};
use wayland_client::{event_created_child, Connection, Dispatch, EventQueue, QueueHandle};
use wayland_protocols::wp::tablet::zv2::client::{
    zwp_tablet_manager_v2, zwp_tablet_seat_v2, zwp_tablet_tool_v2, zwp_tablet_v2,
};
use wayland_protocols::xdg::shell::client::{xdg_surface, xdg_toplevel, xdg_wm_base};

#[derive(Default)]
struct Client {
    compositor: Option<wl_compositor::WlCompositor>,
    shm: Option<wl_shm::WlShm>,
    wm: Option<xdg_wm_base::XdgWmBase>,
    seat: Option<wl_seat::WlSeat>,
    tablets: Option<zwp_tablet_manager_v2::ZwpTabletManagerV2>,
    acked: u32,
    tools: u32,
    /// Tool and touch events, in order.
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
                "zwp_tablet_manager_v2" => c.tablets = Some(r.bind(name, 1, qh, ())),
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
        wm: &xdg_wm_base::XdgWmBase,
        e: xdg_wm_base::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        if let xdg_wm_base::Event::Ping { serial } = e {
            wm.pong(serial);
        }
    }
}

impl Dispatch<zwp_tablet_seat_v2::ZwpTabletSeatV2, ()> for Client {
    fn event(
        c: &mut Self,
        _: &zwp_tablet_seat_v2::ZwpTabletSeatV2,
        e: zwp_tablet_seat_v2::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        if let zwp_tablet_seat_v2::Event::ToolAdded { .. } = e {
            c.tools += 1;
        }
    }
    event_created_child!(Client, zwp_tablet_seat_v2::ZwpTabletSeatV2, [
        zwp_tablet_seat_v2::EVT_TABLET_ADDED_OPCODE => (zwp_tablet_v2::ZwpTabletV2, ()),
        zwp_tablet_seat_v2::EVT_TOOL_ADDED_OPCODE => (zwp_tablet_tool_v2::ZwpTabletToolV2, ()),
        zwp_tablet_seat_v2::EVT_PAD_ADDED_OPCODE => (wayland_protocols::wp::tablet::zv2::client::zwp_tablet_pad_v2::ZwpTabletPadV2, ()),
    ]);
}

impl Dispatch<zwp_tablet_tool_v2::ZwpTabletToolV2, ()> for Client {
    fn event(
        c: &mut Self,
        _: &zwp_tablet_tool_v2::ZwpTabletToolV2,
        e: zwp_tablet_tool_v2::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        use zwp_tablet_tool_v2::Event as E;
        c.events.push(match e {
            E::ProximityIn { .. } => "in".into(),
            E::ProximityOut => "out".into(),
            E::Down { .. } => "down".into(),
            E::Up => "up".into(),
            E::Motion { .. } => "motion".into(),
            E::Pressure { pressure } => format!("pressure {pressure}"),
            E::Tilt { tilt_x, tilt_y } => format!("tilt {tilt_x} {tilt_y}"),
            E::Frame { .. } => "frame".into(),
            _ => return,
        });
    }
}

impl Dispatch<wl_touch::WlTouch, ()> for Client {
    fn event(
        c: &mut Self,
        _: &wl_touch::WlTouch,
        e: wl_touch::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        match e {
            wl_touch::Event::Down { .. } => c.events.push("touch down".into()),
            wl_touch::Event::Up { .. } => c.events.push("touch up".into()),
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
wayland_client::delegate_noop!(Client: ignore wl_seat::WlSeat);
wayland_client::delegate_noop!(Client: ignore xdg_toplevel::XdgToplevel);
wayland_client::delegate_noop!(Client: ignore zwp_tablet_manager_v2::ZwpTabletManagerV2);
wayland_client::delegate_noop!(Client: ignore zwp_tablet_v2::ZwpTabletV2);
wayland_client::delegate_noop!(Client: ignore wayland_protocols::wp::tablet::zv2::client::zwp_tablet_pad_v2::ZwpTabletPadV2);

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

fn mapped(socket: &std::path::Path) -> (Connection, EventQueue<Client>, Client) {
    let conn = Connection::from_socket(UnixStream::connect(socket).unwrap()).unwrap();
    let mut q = conn.new_event_queue();
    conn.display().get_registry(&q.handle(), ());
    let mut c = Client::default();
    q.roundtrip(&mut c).unwrap();
    q.roundtrip(&mut c).unwrap();
    let qh = q.handle();
    let surface = c.compositor.as_ref().unwrap().create_surface(&qh, ());
    let xs = c.wm.as_ref().unwrap().get_xdg_surface(&surface, &qh, ());
    let _top = xs.get_toplevel(&qh, ());
    surface.commit();
    until(&mut q, &mut c, "configure", |c| c.acked > 0);
    let (w, h) = (16, 16);
    let fd = rustix::fs::memfd_create("test", rustix::fs::MemfdFlags::CLOEXEC).unwrap();
    rustix::io::write(&fd, &vec![0u8; w * h * 4]).unwrap();
    let pool = c
        .shm
        .as_ref()
        .unwrap()
        .create_pool(fd.as_fd(), (w * h * 4) as i32, &qh, ());
    let buf = pool.create_buffer(0, 16, 16, 64, wl_shm::Format::Xrgb8888, &qh, ());
    surface.attach(Some(&buf), 0, 0);
    surface.commit();
    q.roundtrip(&mut c).unwrap();
    q.roundtrip(&mut c).unwrap();
    (conn, q, c)
}

fn at(phase: Phase, pressure: f64) -> Stylus {
    Stylus {
        phase,
        eraser: false,
        x: 4.0,
        y: 4.0,
        pressure,
        tilt_x: 10.0,
        tilt_y: -5.0,
    }
}

#[test]
fn a_stylus_stroke_reaches_a_tablet_client_with_pressure_and_tilt() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();
    let (_conn, mut q, mut c) = mapped(&socket);
    let qh = q.handle();
    let _seat = c
        .tablets
        .as_ref()
        .expect("the tablet manager is offered")
        .get_tablet_seat(c.seat.as_ref().unwrap(), &qh, ());
    until(&mut q, &mut c, "a pen and an eraser", |c| c.tools == 2);

    for s in [
        at(Phase::Hover, 0.0),
        at(Phase::Down, 0.5),
        at(Phase::Move, 1.0),
        at(Phase::Up, 0.0),
        at(Phase::Out, 0.0),
    ] {
        h.send(server::Command::Stylus(s));
    }
    until(&mut q, &mut c, "the stroke", |c| {
        c.events.iter().any(|e| e == "out")
    });
    assert_eq!(
        c.events,
        [
            "in",
            "motion",
            "frame", // hover
            "motion",
            "down",
            "pressure 32768",
            "tilt 10 -5",
            "frame",
            "motion",
            "pressure 65535",
            "tilt 10 -5",
            "frame",
            "motion",
            "up",
            "frame",
            "out",
            "frame",
        ]
    );
    h.stop();
}

#[test]
fn a_client_without_tablets_gets_the_stroke_as_a_touch() {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let h = server::start(&socket, 64, 48, None).unwrap();
    let (_conn, mut q, mut c) = mapped(&socket);
    let qh = q.handle();
    let _touch = c.seat.as_ref().unwrap().get_touch(&qh, ());
    q.roundtrip(&mut c).unwrap();
    for s in [
        at(Phase::Hover, 0.0),
        at(Phase::Down, 0.5),
        at(Phase::Up, 0.0),
    ] {
        h.send(server::Command::Stylus(s));
    }
    until(&mut q, &mut c, "the touch", |c| c.events.len() == 2);
    assert_eq!(c.events, ["touch down", "touch up"]);
    h.stop();
}
