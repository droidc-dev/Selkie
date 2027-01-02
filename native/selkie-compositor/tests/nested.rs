//! What a nested compositor needs of its host, driven the way gamescope does it: a toplevel holding
//! a single-pixel buffer, its planes as synchronized subsurfaces with dma-buf buffers and viewports,
//! presentation feedback for pacing, and a locked pointer for relative motion.

use selkie_compositor::{server, Frame, Input, MemorySink};
use std::io::Write;
use std::os::fd::{AsFd, OwnedFd};
use std::os::unix::net::UnixStream;
use std::time::{Duration, Instant};
use wayland_client::protocol::{
    wl_buffer, wl_callback, wl_compositor, wl_pointer, wl_registry, wl_seat, wl_subcompositor,
    wl_subsurface, wl_surface,
};
use wayland_client::{Connection, Dispatch, EventQueue, QueueHandle};
use wayland_protocols::wp::linux_dmabuf::zv1::client::{
    zwp_linux_buffer_params_v1, zwp_linux_dmabuf_feedback_v1, zwp_linux_dmabuf_v1,
};
use wayland_protocols::wp::pointer_constraints::zv1::client::{
    zwp_locked_pointer_v1, zwp_pointer_constraints_v1,
};
use wayland_protocols::wp::presentation_time::client::{wp_presentation, wp_presentation_feedback};
use wayland_protocols::wp::relative_pointer::zv1::client::{
    zwp_relative_pointer_manager_v1, zwp_relative_pointer_v1,
};
use wayland_protocols::wp::single_pixel_buffer::v1::client::wp_single_pixel_buffer_manager_v1;
use wayland_protocols::wp::viewporter::client::{wp_viewport, wp_viewporter};
use wayland_protocols::xdg::shell::client::{xdg_surface, xdg_toplevel, xdg_wm_base};

#[derive(Default)]
struct Client {
    compositor: Option<wl_compositor::WlCompositor>,
    subcompositor: Option<wl_subcompositor::WlSubcompositor>,
    wm: Option<xdg_wm_base::XdgWmBase>,
    seat: Option<wl_seat::WlSeat>,
    seat_version: u32,
    pointer: Option<wl_pointer::WlPointer>,
    viewporter: Option<wp_viewporter::WpViewporter>,
    presentation: Option<wp_presentation::WpPresentation>,
    pixels: Option<wp_single_pixel_buffer_manager_v1::WpSinglePixelBufferManagerV1>,
    dmabuf: Option<zwp_linux_dmabuf_v1::ZwpLinuxDmabufV1>,
    dmabuf_name: u32,
    feedback: Feedback,
    constraints: Option<zwp_pointer_constraints_v1::ZwpPointerConstraintsV1>,
    relative: Option<zwp_relative_pointer_manager_v1::ZwpRelativePointerManagerV1>,
    acked: u32,
    clock: Option<u32>,
    modifiers: Vec<(u32, u64)>,
    /// `presented` events: (seconds, refresh in nanoseconds).
    presented: Vec<(u64, u32)>,
    discarded: u32,
    /// Frame callbacks completed.
    frames_done: u32,
    /// Buffers released, by the name each was created with.
    released: Vec<&'static str>,
    created: u32,
    failed: u32,
    entered: u32,
    motions: Vec<(f64, f64)>,
    relative_motions: Vec<(f64, f64)>,
    locked: u32,
    unlocked: u32,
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
            name,
            interface,
            version,
        } = e
        {
            // The versions gamescope binds.
            match interface.as_str() {
                "wl_compositor" => c.compositor = Some(r.bind(name, 4, qh, ())),
                "wl_subcompositor" => c.subcompositor = Some(r.bind(name, 1, qh, ())),
                "xdg_wm_base" => c.wm = Some(r.bind(name, 1, qh, ())),
                "wl_seat" => {
                    c.seat_version = version;
                    c.seat = Some(r.bind(name, 8, qh, ()));
                }
                "wp_viewporter" => c.viewporter = Some(r.bind(name, 1, qh, ())),
                "wp_presentation" => c.presentation = Some(r.bind(name, 1, qh, ())),
                "wp_single_pixel_buffer_manager_v1" => c.pixels = Some(r.bind(name, 1, qh, ())),
                "zwp_linux_dmabuf_v1" => {
                    c.dmabuf = Some(r.bind(name, 3, qh, ()));
                    c.dmabuf_name = name;
                }
                "zwp_pointer_constraints_v1" => c.constraints = Some(r.bind(name, 1, qh, ())),
                "zwp_relative_pointer_manager_v1" => c.relative = Some(r.bind(name, 1, qh, ())),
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

impl Dispatch<wp_presentation::WpPresentation, ()> for Client {
    fn event(
        c: &mut Self,
        _: &wp_presentation::WpPresentation,
        e: wp_presentation::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        if let wp_presentation::Event::ClockId { clk_id } = e {
            c.clock = Some(clk_id);
        }
    }
}

impl Dispatch<wp_presentation_feedback::WpPresentationFeedback, ()> for Client {
    fn event(
        c: &mut Self,
        _: &wp_presentation_feedback::WpPresentationFeedback,
        e: wp_presentation_feedback::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        match e {
            wp_presentation_feedback::Event::Presented {
                tv_sec_hi,
                tv_sec_lo,
                refresh,
                ..
            } => c
                .presented
                .push((u64::from(tv_sec_hi) << 32 | u64::from(tv_sec_lo), refresh)),
            wp_presentation_feedback::Event::Discarded => c.discarded += 1,
            _ => {}
        }
    }
}

impl Dispatch<zwp_linux_dmabuf_v1::ZwpLinuxDmabufV1, ()> for Client {
    fn event(
        c: &mut Self,
        _: &zwp_linux_dmabuf_v1::ZwpLinuxDmabufV1,
        e: zwp_linux_dmabuf_v1::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        if let zwp_linux_dmabuf_v1::Event::Modifier {
            format,
            modifier_hi,
            modifier_lo,
        } = e
        {
            c.modifiers.push((
                format,
                u64::from(modifier_hi) << 32 | u64::from(modifier_lo),
            ));
        }
    }
}

/// What a `zwp_linux_dmabuf_feedback_v1` said.
#[derive(Default)]
struct Feedback {
    table: Vec<(u32, u64)>,
    main_device: Vec<u8>,
    target_device: Vec<u8>,
    formats: Vec<u16>,
    tranches: u32,
    done: u32,
}

impl Dispatch<zwp_linux_dmabuf_feedback_v1::ZwpLinuxDmabufFeedbackV1, ()> for Client {
    fn event(
        c: &mut Self,
        _: &zwp_linux_dmabuf_feedback_v1::ZwpLinuxDmabufFeedbackV1,
        e: zwp_linux_dmabuf_feedback_v1::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        use zwp_linux_dmabuf_feedback_v1::Event as E;
        let f = &mut c.feedback;
        match e {
            E::FormatTable { fd, size } => {
                let mut bytes = vec![0; size as usize];
                std::os::unix::fs::FileExt::read_exact_at(&std::fs::File::from(fd), &mut bytes, 0)
                    .unwrap();
                f.table = bytes
                    .chunks_exact(16)
                    .map(|e| {
                        (
                            u32::from_ne_bytes(e[..4].try_into().unwrap()),
                            u64::from_ne_bytes(e[8..].try_into().unwrap()),
                        )
                    })
                    .collect();
            }
            E::MainDevice { device } => f.main_device = device,
            E::TrancheTargetDevice { device } => f.target_device = device,
            E::TrancheFormats { indices } => {
                f.formats = indices
                    .chunks_exact(2)
                    .map(|i| u16::from_ne_bytes(i.try_into().unwrap()))
                    .collect()
            }
            E::TrancheDone => f.tranches += 1,
            E::Done => f.done += 1,
            _ => {}
        }
    }
}

impl Dispatch<zwp_linux_buffer_params_v1::ZwpLinuxBufferParamsV1, ()> for Client {
    fn event(
        c: &mut Self,
        _: &zwp_linux_buffer_params_v1::ZwpLinuxBufferParamsV1,
        e: zwp_linux_buffer_params_v1::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        match e {
            zwp_linux_buffer_params_v1::Event::Created { .. } => c.created += 1,
            zwp_linux_buffer_params_v1::Event::Failed => c.failed += 1,
            _ => {}
        }
    }

    wayland_client::event_created_child!(Client, zwp_linux_buffer_params_v1::ZwpLinuxBufferParamsV1, [
        zwp_linux_buffer_params_v1::EVT_CREATED_OPCODE => (wl_buffer::WlBuffer, "created"),
    ]);
}

impl Dispatch<wl_buffer::WlBuffer, &'static str> for Client {
    fn event(
        c: &mut Self,
        _: &wl_buffer::WlBuffer,
        e: wl_buffer::Event,
        name: &&'static str,
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        if let wl_buffer::Event::Release = e {
            c.released.push(name);
        }
    }
}

impl Dispatch<wl_callback::WlCallback, ()> for Client {
    fn event(
        c: &mut Self,
        _: &wl_callback::WlCallback,
        _: wl_callback::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        c.frames_done += 1;
    }
}

impl Dispatch<wl_pointer::WlPointer, ()> for Client {
    fn event(
        c: &mut Self,
        _: &wl_pointer::WlPointer,
        e: wl_pointer::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        match e {
            wl_pointer::Event::Enter { .. } => c.entered += 1,
            wl_pointer::Event::Motion {
                surface_x,
                surface_y,
                ..
            } => c.motions.push((surface_x, surface_y)),
            _ => {}
        }
    }
}

impl Dispatch<zwp_relative_pointer_v1::ZwpRelativePointerV1, ()> for Client {
    fn event(
        c: &mut Self,
        _: &zwp_relative_pointer_v1::ZwpRelativePointerV1,
        e: zwp_relative_pointer_v1::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        if let zwp_relative_pointer_v1::Event::RelativeMotion { dx, dy, .. } = e {
            c.relative_motions.push((dx, dy));
        }
    }
}

impl Dispatch<zwp_locked_pointer_v1::ZwpLockedPointerV1, ()> for Client {
    fn event(
        c: &mut Self,
        _: &zwp_locked_pointer_v1::ZwpLockedPointerV1,
        e: zwp_locked_pointer_v1::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        match e {
            zwp_locked_pointer_v1::Event::Locked => c.locked += 1,
            zwp_locked_pointer_v1::Event::Unlocked => c.unlocked += 1,
            _ => {}
        }
    }
}

wayland_client::delegate_noop!(Client: ignore wl_compositor::WlCompositor);
wayland_client::delegate_noop!(Client: ignore wl_subcompositor::WlSubcompositor);
wayland_client::delegate_noop!(Client: ignore wl_subsurface::WlSubsurface);
wayland_client::delegate_noop!(Client: ignore wl_surface::WlSurface);
wayland_client::delegate_noop!(Client: ignore wl_seat::WlSeat);
wayland_client::delegate_noop!(Client: ignore xdg_toplevel::XdgToplevel);
wayland_client::delegate_noop!(Client: ignore wp_viewporter::WpViewporter);
wayland_client::delegate_noop!(Client: ignore wp_viewport::WpViewport);
wayland_client::delegate_noop!(Client: ignore wp_single_pixel_buffer_manager_v1::WpSinglePixelBufferManagerV1);
wayland_client::delegate_noop!(Client: ignore zwp_pointer_constraints_v1::ZwpPointerConstraintsV1);
wayland_client::delegate_noop!(Client: ignore zwp_relative_pointer_manager_v1::ZwpRelativePointerManagerV1);

fn until(q: &mut EventQueue<Client>, c: &mut Client, what: &str, f: impl Fn(&Client) -> bool) {
    let end = Instant::now() + Duration::from_secs(10);
    loop {
        q.roundtrip(c).unwrap();
        if f(c) {
            return;
        }
        assert!(Instant::now() < end, "timed out waiting for {what}");
        std::thread::sleep(Duration::from_millis(5));
    }
}

fn wait_frame(s: &mut Session, what: &str, f: impl Fn(&Frame) -> bool) -> Frame {
    let end = Instant::now() + Duration::from_secs(10);
    loop {
        s.q.roundtrip(&mut s.c).unwrap();
        if let Some(frame) = s.sink.0.lock().unwrap().as_ref().filter(|x| f(x)) {
            return frame.clone();
        }
        assert!(Instant::now() < end, "timed out waiting for {what}");
        std::thread::sleep(Duration::from_millis(5));
    }
}

struct Session {
    h: server::Handle,
    sink: MemorySink,
    q: EventQueue<Client>,
    qh: QueueHandle<Client>,
    c: Client,
    registry: wl_registry::WlRegistry,
    _dir: tempfile::TempDir,
}

fn connect(width: u32, height: u32) -> Session {
    let dir = tempfile::tempdir().unwrap();
    let socket = dir.path().join("wayland-0");
    let sink = MemorySink::default();
    let h = server::start(&socket, width, height, Some(Box::new(sink.clone()))).unwrap();
    let conn = Connection::from_socket(UnixStream::connect(&socket).unwrap()).unwrap();
    let mut q = conn.new_event_queue();
    let qh = q.handle();
    let registry = conn.display().get_registry(&qh, ());
    let mut c = Client::default();
    q.roundtrip(&mut c).unwrap();
    q.roundtrip(&mut c).unwrap();
    Session {
        h,
        sink,
        q,
        qh,
        c,
        registry,
        _dir: dir,
    }
}

/// A stand-in for a dma-buf: the compositor only maps it, which a memfd allows too.
fn memory(bytes: &[u8]) -> OwnedFd {
    let fd = rustix_memfd();
    let mut f = std::fs::File::from(fd);
    f.write_all(bytes).unwrap();
    f.into()
}

fn rustix_memfd() -> OwnedFd {
    // tempfile gives an unlinked file, which maps like a memfd.
    tempfile::tempfile().unwrap().into()
}

/// A `width`x`height` buffer of one colour, given as the bytes of one pixel.
fn dmabuf(
    s: &Session,
    name: &'static str,
    width: i32,
    height: i32,
    format: u32,
    pixel: [u8; 4],
) -> wl_buffer::WlBuffer {
    let bytes: Vec<u8> = pixel
        .iter()
        .copied()
        .cycle()
        .take((width * height * 4) as usize)
        .collect();
    let fd = memory(&bytes);
    let params = s.c.dmabuf.as_ref().unwrap().create_params(&s.qh, ());
    params.add(fd.as_fd(), 0, 0, (width * 4) as u32, 0, 0);
    let b = params.create_immed(
        width,
        height,
        format,
        zwp_linux_buffer_params_v1::Flags::empty(),
        &s.qh,
        name,
    );
    params.destroy();
    b
}

/// A mapped toplevel holding a black single-pixel buffer stretched over the output, as gamescope's
/// base plane is.
fn toplevel(
    s: &mut Session,
    width: i32,
    height: i32,
) -> (wl_surface::WlSurface, wp_viewport::WpViewport) {
    let surface = s.c.compositor.as_ref().unwrap().create_surface(&s.qh, ());
    let xs =
        s.c.wm
            .as_ref()
            .unwrap()
            .get_xdg_surface(&surface, &s.qh, ());
    let _top = xs.get_toplevel(&s.qh, ());
    surface.commit();
    until(&mut s.q, &mut s.c, "the first configure", |c| c.acked > 0);
    let viewport =
        s.c.viewporter
            .as_ref()
            .unwrap()
            .get_viewport(&surface, &s.qh, ());
    viewport.set_destination(width, height);
    let black =
        s.c.pixels
            .as_ref()
            .unwrap()
            .create_u32_rgba_buffer(0, 0, 0, u32::MAX, &s.qh, "black");
    surface.attach(Some(&black), 0, 0);
    (surface, viewport)
}

#[test]
fn a_nested_compositor_finds_the_globals_it_requires() {
    let s = connect(64, 48);
    let c = &s.c;
    assert!(c.compositor.is_some() && c.subcompositor.is_some() && c.wm.is_some());
    assert!(c.viewporter.is_some(), "wp_viewporter");
    assert!(c.presentation.is_some(), "wp_presentation");
    assert!(c.pixels.is_some(), "wp_single_pixel_buffer_manager_v1");
    assert!(c.dmabuf.is_some(), "zwp_linux_dmabuf_v1");
    assert!(c.constraints.is_some(), "zwp_pointer_constraints_v1");
    assert!(c.relative.is_some(), "zwp_relative_pointer_manager_v1");
    // gamescope ignores a seat below version 8.
    assert!(c.seat_version >= 8);
    // CLOCK_MONOTONIC.
    assert_eq!(c.clock, Some(1));
    // Linear and implicit layouts of the formats that can be read.
    for format in [
        server::DRM_FORMAT_ARGB8888,
        server::DRM_FORMAT_XRGB8888,
        server::DRM_FORMAT_ABGR8888,
        server::DRM_FORMAT_XBGR8888,
    ] {
        for modifier in [
            server::DRM_FORMAT_MOD_LINEAR,
            server::DRM_FORMAT_MOD_INVALID,
        ] {
            assert!(c.modifiers.contains(&(format, modifier)));
        }
    }
    s.h.stop();
}

#[test]
fn dmabuf_feedback_offers_the_same_formats_and_no_device() {
    let mut s = connect(64, 48);
    s.c.modifiers.clear();
    let name = s.c.dmabuf_name;
    let dmabuf: zwp_linux_dmabuf_v1::ZwpLinuxDmabufV1 = s.registry.bind(name, 4, &s.qh, ());
    dmabuf.get_default_feedback(&s.qh, ());
    until(&mut s.q, &mut s.c, "the default feedback", |c| {
        c.feedback.done == 1
    });
    let f = std::mem::take(&mut s.c.feedback);
    assert_eq!(f.table.len(), 8);
    for format in [
        server::DRM_FORMAT_ARGB8888,
        server::DRM_FORMAT_XRGB8888,
        server::DRM_FORMAT_ABGR8888,
        server::DRM_FORMAT_XBGR8888,
    ] {
        assert!(f.table.contains(&(format, server::DRM_FORMAT_MOD_LINEAR)));
        assert!(f.table.contains(&(format, server::DRM_FORMAT_MOD_INVALID)));
    }
    assert_eq!(f.formats, (0..8).collect::<Vec<u16>>());
    assert_eq!(f.tranches, 1);
    // KWin looks this up among its render devices; its software one has a `dev_t` of 0 there.
    assert_eq!(f.main_device, [0; 8]);
    assert_eq!(f.target_device, [0; 8]);
    assert!(
        s.c.modifiers.is_empty(),
        "no modifier events from version 4"
    );

    let surface = s.c.compositor.clone().unwrap().create_surface(&s.qh, ());
    dmabuf.get_surface_feedback(&surface, &s.qh, ());
    until(&mut s.q, &mut s.c, "a surface's feedback", |c| {
        c.feedback.done == 1
    });
    assert_eq!(s.c.feedback.table, f.table);
    s.h.stop();
}

#[test]
fn planes_are_drawn_with_their_toplevel_and_change_with_its_commit() {
    let mut s = connect(64, 48);
    let (surface, _viewport) = toplevel(&mut s, 64, 48);

    // One plane: a 4x2 abgr8888 buffer (R, G, B, A in memory) shown 32x24 at (16, 12).
    let plane = s.c.compositor.as_ref().unwrap().create_surface(&s.qh, ());
    let sub =
        s.c.subcompositor
            .as_ref()
            .unwrap()
            .get_subsurface(&plane, &surface, &s.qh, ());
    sub.place_above(&surface);
    sub.set_sync();
    let plane_viewport =
        s.c.viewporter
            .as_ref()
            .unwrap()
            .get_viewport(&plane, &s.qh, ());
    plane_viewport.set_source(0.0, 0.0, 4.0, 2.0);
    plane_viewport.set_destination(32, 24);
    sub.set_position(16, 12);
    let red = dmabuf(
        &s,
        "red",
        4,
        2,
        server::DRM_FORMAT_ABGR8888,
        [0xff, 0x10, 0x20, 0xff],
    );
    plane.attach(Some(&red), 0, 0);
    plane.commit();
    let presentation = s.c.presentation.clone().unwrap();
    presentation.feedback(&surface, &s.qh, ());
    surface.commit();

    let frame = wait_frame(&mut s, "the first frame", |f| f.width == 64);
    assert_eq!((frame.width, frame.height), (64, 48));
    let at = |f: &Frame, x: usize, y: usize| f.pixels[y * 64 + x];
    assert_eq!(at(&frame, 0, 0), 0xff00_0000, "the base plane is black");
    assert_eq!(at(&frame, 15, 12), 0xff00_0000);
    assert_eq!(
        at(&frame, 16, 12),
        0xffff_1020,
        "the plane starts at (16, 12)"
    );
    assert_eq!(at(&frame, 47, 35), 0xffff_1020);
    assert_eq!(at(&frame, 48, 36), 0xff00_0000, "and is 32x24");
    until(&mut s.q, &mut s.c, "presentation feedback", |c| {
        !c.presented.is_empty()
    });
    let (seconds, refresh) = s.c.presented[0];
    assert!(seconds > 0 && refresh > 0);

    // A synchronized plane's commit waits for the toplevel's.
    let blue = dmabuf(
        &s,
        "blue",
        4,
        2,
        server::DRM_FORMAT_XRGB8888,
        [0xf0, 0x20, 0x10, 0x00],
    );
    plane.attach(Some(&blue), 0, 0);
    sub.set_position(0, 0);
    plane.commit();
    s.q.roundtrip(&mut s.c).unwrap();
    s.q.roundtrip(&mut s.c).unwrap();
    let frame = s.sink.0.lock().unwrap().clone().unwrap();
    assert_eq!(
        at(&frame, 16, 12),
        0xffff_1020,
        "nothing changes before the toplevel commits"
    );
    // Its pixels were copied when it was committed, so the buffer it replaced is free again.
    assert!(
        !s.c.released.contains(&"blue"),
        "the attached dma-buf is kept"
    );

    presentation.feedback(&surface, &s.qh, ());
    surface.commit();
    let frame = wait_frame(&mut s, "the second frame", |f| f.pixels[0] == 0xff10_20f0);
    assert_eq!(
        at(&frame, 31, 23),
        0xff10_20f0,
        "xrgb8888 is opaque B, G, R in memory"
    );
    assert_eq!(at(&frame, 32, 24), 0xff00_0000);
    until(&mut s.q, &mut s.c, "the second feedback", |c| {
        c.presented.len() == 2
    });
    // The replaced dma-buf is released once; the single-pixel buffer went back at once.
    assert_eq!(s.c.released.iter().filter(|n| **n == "red").count(), 1);
    assert!(s.c.released.contains(&"black"));
    assert!(!s.c.released.contains(&"blue"));

    // A plane with nothing attached is no longer drawn.
    plane.attach(None, 0, 0);
    plane.commit();
    surface.commit();
    wait_frame(&mut s, "the plane to go", |f| f.pixels[0] == 0xff00_0000);
    until(&mut s.q, &mut s.c, "blue released", |c| {
        c.released.contains(&"blue")
    });
    s.h.stop();
}

#[test]
fn feedback_for_a_frame_never_shown_is_discarded() {
    let mut s = connect(64, 48);
    let surface = s.c.compositor.as_ref().unwrap().create_surface(&s.qh, ());
    // No role: nothing of this surface is ever shown.
    s.c.presentation
        .as_ref()
        .unwrap()
        .feedback(&surface, &s.qh, ());
    surface.commit();
    until(&mut s.q, &mut s.c, "discarded", |c| c.discarded == 1);
    assert!(s.c.presented.is_empty());
    s.h.stop();
}

/// wlroots commits without a buffer when only its output's settings change (a scale set with
/// wlr-randr), and draws nothing more until that commit's frame callback is done.
#[test]
fn a_commit_without_a_buffer_gets_its_frame_callback_at_the_display_s_pace() {
    let mut s = connect(64, 48);
    let (surface, _viewport) = toplevel(&mut s, 64, 48);
    surface.frame(&s.qh, ());
    surface.commit();
    until(&mut s.q, &mut s.c, "the first frame", |c| {
        c.frames_done == 1
    });

    s.c.presentation
        .clone()
        .unwrap()
        .feedback(&surface, &s.qh, ());
    surface.frame(&s.qh, ());
    surface.commit();
    until(&mut s.q, &mut s.c, "a callback with no buffer", |c| {
        c.frames_done == 2 && c.presented.len() == 1
    });

    // A client that goes on like that is held to 60 Hz, and its unchanged picture isn't copied.
    let start = Instant::now();
    for n in 3..=32 {
        surface.frame(&s.qh, ());
        surface.commit();
        while s.c.frames_done < n {
            s.q.blocking_dispatch(&mut s.c).unwrap();
        }
    }
    let took = start.elapsed();
    assert!(took >= Duration::from_millis(480), "30 frames in {took:?}");
    assert_eq!(s.h.stats.lock().unwrap().presented, 1);

    // With nowhere to draw, the client waits as it does for a frame.
    s.h.send(server::Command::Sink(None));
    s.q.roundtrip(&mut s.c).unwrap();
    surface.frame(&s.qh, ());
    surface.commit();
    let end = Instant::now() + Duration::from_millis(100);
    while Instant::now() < end {
        s.q.roundtrip(&mut s.c).unwrap();
        std::thread::sleep(Duration::from_millis(5));
    }
    assert_eq!(s.c.frames_done, 32);
    s.h.send(server::Command::Sink(Some(Box::new(s.sink.clone()))));
    until(&mut s.q, &mut s.c, "the sink's return", |c| {
        c.frames_done == 33
    });
    s.h.stop();
}

#[test]
fn buffers_that_cannot_be_read_are_refused() {
    let mut s = connect(64, 48);
    let dmabuf = s.c.dmabuf.clone().unwrap();
    let fd = memory(&[0u8; 64]);
    // nv12 (two planes of YUV).
    let nv12 = u32::from_le_bytes(*b"NV12");
    let p = dmabuf.create_params(&s.qh, ());
    p.add(fd.as_fd(), 0, 0, 16, 0, 0);
    p.create(4, 4, nv12, zwp_linux_buffer_params_v1::Flags::empty());
    // A modifier other than linear: the layout is the driver's own.
    let p = dmabuf.create_params(&s.qh, ());
    p.add(fd.as_fd(), 0, 0, 16, 0x0800_0000, 1);
    p.create(
        4,
        4,
        server::DRM_FORMAT_ARGB8888,
        zwp_linux_buffer_params_v1::Flags::empty(),
    );
    // More pixels than the file holds.
    let p = dmabuf.create_params(&s.qh, ());
    p.add(fd.as_fd(), 0, 0, 4096, 0, 0);
    p.create(
        1024,
        1024,
        server::DRM_FORMAT_ARGB8888,
        zwp_linux_buffer_params_v1::Flags::empty(),
    );
    until(&mut s.q, &mut s.c, "three refusals", |c| c.failed == 3);
    // One that fits is made.
    let p = dmabuf.create_params(&s.qh, ());
    p.add(fd.as_fd(), 0, 0, 16, 0, 0);
    p.create(
        4,
        4,
        server::DRM_FORMAT_ARGB8888,
        zwp_linux_buffer_params_v1::Flags::empty(),
    );
    until(&mut s.q, &mut s.c, "one buffer", |c| c.created == 1);
    assert_eq!(s.c.failed, 3);
    s.h.stop();
}

#[test]
fn a_locked_pointer_gets_relative_motion_only() {
    let mut s = connect(64, 48);
    let (surface, _viewport) = toplevel(&mut s, 64, 48);
    surface.commit();
    wait_frame(&mut s, "the toplevel", |f| f.pixels[0] == 0xff00_0000);
    let pointer = s.c.seat.as_ref().unwrap().get_pointer(&s.qh, ());
    s.c.pointer = Some(pointer.clone());
    let _relative =
        s.c.relative
            .as_ref()
            .unwrap()
            .get_relative_pointer(&pointer, &s.qh, ());
    s.q.roundtrip(&mut s.c).unwrap();

    s.h.send(server::Command::Input(Input::PointerMotion {
        x: 10.0,
        y: 10.0,
    }));
    until(&mut s.q, &mut s.c, "pointer enter", |c| c.entered == 1);
    s.h.send(server::Command::Input(Input::PointerMotion {
        x: 14.0,
        y: 9.0,
    }));
    until(&mut s.q, &mut s.c, "motion", |c| c.motions == [(14.0, 9.0)]);
    // An unlocked pointer reports both.
    assert_eq!(s.c.relative_motions, [(4.0, -1.0)]);

    let lock = s.c.constraints.as_ref().unwrap().lock_pointer(
        &surface,
        &pointer,
        None,
        zwp_pointer_constraints_v1::Lifetime::Persistent,
        &s.qh,
        (),
    );
    until(&mut s.q, &mut s.c, "locked", |c| c.locked == 1);
    assert!(s.h.stats.lock().unwrap().pointer_locked);
    s.h.send(server::Command::Input(Input::PointerMotion {
        x: 20.0,
        y: 19.0,
    }));
    // A captured pointer (Android's pointer capture) has no position at all.
    s.h.send(server::Command::Input(Input::PointerRelative {
        dx: -3.0,
        dy: 2.5,
    }));
    until(&mut s.q, &mut s.c, "relative motion", |c| {
        c.relative_motions.len() == 3
    });
    assert_eq!(s.c.relative_motions[1..], [(6.0, 10.0), (-3.0, 2.5)]);
    assert_eq!(s.c.motions, [(14.0, 9.0)], "a locked pointer does not move");

    lock.destroy();
    s.q.roundtrip(&mut s.c).unwrap();
    s.h.send(server::Command::Input(Input::PointerMotion {
        x: 21.0,
        y: 19.0,
    }));
    until(&mut s.q, &mut s.c, "motion after the lock", |c| {
        c.motions.len() == 2
    });
    assert!(!s.h.stats.lock().unwrap().pointer_locked);
    s.h.stop();
}
