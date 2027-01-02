//! What a nested session compositor asks of its host beyond the core protocol: gamescope and KWin
//! refuse to start without `wp_presentation`, `wp_single_pixel_buffer_manager_v1`,
//! `zwp_pointer_constraints_v1` and `zwp_relative_pointer_manager_v1`, and both hand over their
//! frames as `zwp_linux_dmabuf_v1` buffers only (KWin 6.8 wants version 4, with feedback).
//!
//! dma-bufs are read through `mmap`, like `wl_shm` pools: that works for any buffer whose memory
//! the exporter lets be mapped (Android hardware buffers, udmabuf, memfds in tests), and costs one
//! copy per frame. Only single-plane 32-bit formats with a linear layout are offered.

use super::{BufferInfo, State};
use std::collections::HashMap;
use std::os::fd::{AsFd, OwnedFd};
use std::sync::Arc;
use std::time::Duration;
use wayland_protocols::wp::linux_dmabuf::zv1::server::{
    zwp_linux_buffer_params_v1, zwp_linux_dmabuf_feedback_v1, zwp_linux_dmabuf_v1,
};
use wayland_protocols::wp::pointer_constraints::zv1::server::{
    zwp_confined_pointer_v1, zwp_locked_pointer_v1, zwp_pointer_constraints_v1,
};
use wayland_protocols::wp::presentation_time::server::{wp_presentation, wp_presentation_feedback};
use wayland_protocols::wp::relative_pointer::zv1::server::{
    zwp_relative_pointer_manager_v1, zwp_relative_pointer_v1,
};
use wayland_protocols::wp::single_pixel_buffer::v1::server::wp_single_pixel_buffer_manager_v1;
use wayland_protocols::xdg::decoration::zv1::server::{
    zxdg_decoration_manager_v1, zxdg_toplevel_decoration_v1,
};
use wayland_server::backend::{ClientId, ObjectId};
use wayland_server::protocol::{wl_buffer, wl_surface};
use wayland_server::{
    Client, DataInit, Dispatch, DisplayHandle, GlobalDispatch, New, Resource, WEnum,
};

/// DRM fourcc codes (`drm_fourcc.h`), little-endian byte order in memory.
pub const DRM_FORMAT_ARGB8888: u32 = u32::from_le_bytes(*b"AR24");
pub const DRM_FORMAT_XRGB8888: u32 = u32::from_le_bytes(*b"XR24");
pub const DRM_FORMAT_ABGR8888: u32 = u32::from_le_bytes(*b"AB24");
pub const DRM_FORMAT_XBGR8888: u32 = u32::from_le_bytes(*b"XB24");
pub const DRM_FORMAT_MOD_LINEAR: u64 = 0;
pub const DRM_FORMAT_MOD_INVALID: u64 = 0x00ff_ffff_ffff_ffff;

const FORMATS: [u32; 4] = [
    DRM_FORMAT_ARGB8888,
    DRM_FORMAT_XRGB8888,
    DRM_FORMAT_ABGR8888,
    DRM_FORMAT_XBGR8888,
];

/// Linear, and the implicit modifier for drivers without modifier support: such a buffer is read
/// as linear.
const MODIFIERS: [u64; 2] = [DRM_FORMAT_MOD_INVALID, DRM_FORMAT_MOD_LINEAR];

/// What `wp_presentation_feedback.presented` reports as the time to the next refresh: 60 Hz, as
/// `wl_output.mode` says.
const REFRESH_NS: u32 = 16_666_667;
pub(super) const REFRESH: Duration = Duration::from_nanos(REFRESH_NS as u64);
/// `CLOCK_MONOTONIC`, the clock presentation times are on.
const CLOCK_MONOTONIC: u32 = 1;

/// A read-only mapping of a client's dma-buf.
pub struct Mapping {
    ptr: *mut u8,
    pub len: usize,
    _fd: OwnedFd,
}
// SAFETY: the mapping is only touched from the compositor thread.
unsafe impl Send for Mapping {}
unsafe impl Sync for Mapping {}

impl Mapping {
    fn new(fd: OwnedFd, len: usize) -> Option<Mapping> {
        // A mapping past the end of the file faults on access; dma-bufs and memfds both report
        // their size to a seek.
        if let Ok(size) = rustix::fs::seek(&fd, rustix::fs::SeekFrom::End(0)) {
            if size > 0 && (size as u128) < len as u128 {
                return None;
            }
        }
        // SAFETY: read-only shared mapping of a client-provided fd; contents may change under us,
        // which only affects pixels.
        let ptr = unsafe {
            rustix::mm::mmap(
                std::ptr::null_mut(),
                len,
                rustix::mm::ProtFlags::READ,
                rustix::mm::MapFlags::SHARED,
                &fd,
                0,
            )
        }
        .ok()? as *mut u8;
        Some(Mapping { ptr, len, _fd: fd })
    }

    pub fn row(&self, offset: usize, len: usize) -> Option<&[u8]> {
        if offset.checked_add(len)? > self.len {
            return None;
        }
        // SAFETY: bounds checked against the mapping length.
        Some(unsafe { std::slice::from_raw_parts(self.ptr.add(offset), len) })
    }
}

impl Drop for Mapping {
    fn drop(&mut self) {
        // SAFETY: unmapping our own mapping.
        unsafe {
            let _ = rustix::mm::munmap(self.ptr as *mut _, self.len);
        }
    }
}

/// A `zwp_linux_dmabuf_v1` buffer: one plane of 32-bit pixels.
pub struct Dmabuf {
    pub map: Arc<Mapping>,
    pub offset: usize,
    pub stride: usize,
    pub width: u32,
    pub height: u32,
    pub format: u32,
    pub y_invert: bool,
}

/// Planes added to a `zwp_linux_buffer_params_v1` so far.
#[derive(Default)]
pub struct Params {
    planes: Vec<(u32, OwnedFd, u32, u32, u64)>,
    used: bool,
}

/// An active or waiting `zwp_locked_pointer_v1`.
pub struct Lock {
    resource: zwp_locked_pointer_v1::ZwpLockedPointerV1,
    surface: ObjectId,
    oneshot: bool,
    active: bool,
    /// A one-shot lock that was released once: it never activates again.
    spent: bool,
}

#[derive(Default)]
pub struct Nested {
    pub feedback_waiting: Vec<wp_presentation_feedback::WpPresentationFeedback>,
    relative_pointers: Vec<zwp_relative_pointer_v1::ZwpRelativePointerV1>,
    locks: Vec<Lock>,
    params: HashMap<ObjectId, Params>,
}

fn monotonic() -> (u64, u32) {
    let t = rustix::time::clock_gettime(rustix::time::ClockId::Monotonic);
    (t.tv_sec as u64, t.tv_nsec as u32)
}

impl State {
    /// Tells the waiting `wp_presentation_feedback`s that their frame is on screen.
    pub(super) fn feedback_presented(&mut self) {
        if self.nested.feedback_waiting.is_empty() {
            return;
        }
        let (sec, nsec) = monotonic();
        let seq = self.presented;
        for fb in std::mem::take(&mut self.nested.feedback_waiting) {
            for o in self
                .outputs
                .iter()
                .filter(|o| o.id().same_client_as(&fb.id()))
            {
                fb.sync_output(o);
            }
            fb.presented(
                (sec >> 32) as u32,
                sec as u32,
                nsec,
                REFRESH_NS,
                (seq >> 32) as u32,
                seq as u32,
                wp_presentation_feedback::Kind::empty(),
            );
        }
    }

    /// Tells the waiting `wp_presentation_feedback`s that their frame was never shown.
    pub(super) fn feedback_discarded(&mut self) {
        for fb in std::mem::take(&mut self.nested.feedback_waiting) {
            fb.discarded();
        }
    }

    /// Whether the pointer is locked to the shown surface (it gets relative motion only).
    pub(super) fn pointer_locked(&self) -> bool {
        self.nested.locks.iter().any(|l| l.active)
    }

    /// Activates the locks waiting for the surface the pointer is on, and releases the others.
    pub(super) fn update_locks(&mut self) {
        let target = if self.app.is_none() && self.pointer_inside {
            self.focus.clone()
        } else {
            None
        };
        for l in &mut self.nested.locks {
            let want = target.as_ref() == Some(&l.surface) && !l.spent;
            if want && !l.active {
                l.active = true;
                l.resource.locked();
            } else if !want && l.active {
                l.active = false;
                l.spent = l.oneshot;
                l.resource.unlocked();
            }
        }
    }

    /// Relative pointer motion for the shown client, in surface units.
    pub(super) fn relative_motion(&mut self, surface: &wl_surface::WlSurface, dx: f64, dy: f64) {
        if dx == 0.0 && dy == 0.0 {
            return;
        }
        let usec = self.started.elapsed().as_micros() as u64;
        for r in self
            .nested
            .relative_pointers
            .iter()
            .filter(|r| Self::same_client(*r, surface))
        {
            r.relative_motion((usec >> 32) as u32, usec as u32, dx, dy, dx, dy);
        }
    }
}

// ---- wp_presentation ----

impl GlobalDispatch<wp_presentation::WpPresentation, ()> for State {
    fn bind(
        _: &mut Self,
        _: &DisplayHandle,
        _: &Client,
        r: New<wp_presentation::WpPresentation>,
        _: &(),
        di: &mut DataInit<'_, Self>,
    ) {
        di.init(r, ()).clock_id(CLOCK_MONOTONIC);
    }
}

impl Dispatch<wp_presentation::WpPresentation, ()> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        _: &wp_presentation::WpPresentation,
        req: wp_presentation::Request,
        _: &(),
        _: &DisplayHandle,
        di: &mut DataInit<'_, Self>,
    ) {
        if let wp_presentation::Request::Feedback { surface, callback } = req {
            let fb = di.init(callback, ());
            match st.surfaces.get_mut(&surface.id()) {
                Some(s) => s.pending_feedback.push(fb),
                None => fb.discarded(),
            }
        }
    }
}

impl Dispatch<wp_presentation_feedback::WpPresentationFeedback, ()> for State {
    fn request(
        _: &mut Self,
        _: &Client,
        _: &wp_presentation_feedback::WpPresentationFeedback,
        _: wp_presentation_feedback::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
    }
}

// ---- wp_single_pixel_buffer_manager_v1 ----

impl GlobalDispatch<wp_single_pixel_buffer_manager_v1::WpSinglePixelBufferManagerV1, ()> for State {
    fn bind(
        _: &mut Self,
        _: &DisplayHandle,
        _: &Client,
        r: New<wp_single_pixel_buffer_manager_v1::WpSinglePixelBufferManagerV1>,
        _: &(),
        di: &mut DataInit<'_, Self>,
    ) {
        di.init(r, ());
    }
}

impl Dispatch<wp_single_pixel_buffer_manager_v1::WpSinglePixelBufferManagerV1, ()> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        _: &wp_single_pixel_buffer_manager_v1::WpSinglePixelBufferManagerV1,
        req: wp_single_pixel_buffer_manager_v1::Request,
        _: &(),
        _: &DisplayHandle,
        di: &mut DataInit<'_, Self>,
    ) {
        if let wp_single_pixel_buffer_manager_v1::Request::CreateU32RgbaBuffer { id, r, g, b, a } =
            req
        {
            // Premultiplied 32-bit channels; the frame keeps their top 8 bits.
            let argb = (a >> 24) << 24 | (r >> 24) << 16 | (g >> 24) << 8 | (b >> 24);
            let buffer = di.init(id, ());
            st.buffers.insert(buffer.id(), BufferInfo::Pixel(argb));
        }
    }
}

// ---- zwp_linux_dmabuf_v1 ----

impl GlobalDispatch<zwp_linux_dmabuf_v1::ZwpLinuxDmabufV1, ()> for State {
    fn bind(
        _: &mut Self,
        _: &DisplayHandle,
        _: &Client,
        r: New<zwp_linux_dmabuf_v1::ZwpLinuxDmabufV1>,
        _: &(),
        di: &mut DataInit<'_, Self>,
    ) {
        let d = di.init(r, ());
        if d.version() >= 4 {
            // Such a client asks for a feedback object instead.
            return;
        }
        for f in FORMATS {
            if d.version() >= 3 {
                for m in MODIFIERS {
                    d.modifier(f, (m >> 32) as u32, m as u32);
                }
            } else {
                d.format(f);
            }
        }
    }
}

impl Dispatch<zwp_linux_dmabuf_v1::ZwpLinuxDmabufV1, ()> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        _: &zwp_linux_dmabuf_v1::ZwpLinuxDmabufV1,
        req: zwp_linux_dmabuf_v1::Request,
        _: &(),
        _: &DisplayHandle,
        di: &mut DataInit<'_, Self>,
    ) {
        match req {
            zwp_linux_dmabuf_v1::Request::CreateParams { params_id } => {
                let p = di.init(params_id, ());
                st.nested.params.insert(p.id(), Params::default());
            }
            // Every surface is read the same way.
            zwp_linux_dmabuf_v1::Request::GetDefaultFeedback { id }
            | zwp_linux_dmabuf_v1::Request::GetSurfaceFeedback { id, .. } => {
                send_feedback(&di.init(id, ()));
            }
            _ => {}
        }
    }
}

/// The formats as `zwp_linux_dmabuf_feedback_v1.format_table` lays them out.
fn format_table() -> Vec<u8> {
    let mut table = Vec::new();
    for f in FORMATS {
        for m in MODIFIERS {
            table.extend(f.to_ne_bytes());
            table.extend([0; 4]);
            table.extend(m.to_ne_bytes());
        }
    }
    table
}

/// Says which buffers can be read, from which device: none (`dev_t` 0), as they are read by the
/// CPU. KWin takes that for its software renderer, whose `/dev/udmabuf` droidc's bufshim replaces
/// with a plain file; Mesa takes it for "not known".
fn send_feedback(f: &zwp_linux_dmabuf_feedback_v1::ZwpLinuxDmabufFeedbackV1) {
    let table = format_table();
    // A `dev_t` is 64 bits wide on every platform the guests have.
    let no_device = 0u64.to_ne_bytes().to_vec();
    let Some(fd) = super::memfd("selkie-dmabuf-formats", &table) else {
        f.done();
        return;
    };
    f.format_table(fd.as_fd(), table.len() as u32);
    f.main_device(no_device.clone());
    f.tranche_target_device(no_device);
    f.tranche_flags(zwp_linux_dmabuf_feedback_v1::TrancheFlags::empty());
    let entries = (table.len() / 16) as u16;
    f.tranche_formats((0..entries).flat_map(u16::to_ne_bytes).collect());
    f.tranche_done();
    f.done();
}

impl Dispatch<zwp_linux_dmabuf_feedback_v1::ZwpLinuxDmabufFeedbackV1, ()> for State {
    fn request(
        _: &mut Self,
        _: &Client,
        _: &zwp_linux_dmabuf_feedback_v1::ZwpLinuxDmabufFeedbackV1,
        _: zwp_linux_dmabuf_feedback_v1::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
    }
}

/// Checks a finished set of planes and maps it.
fn import(
    planes: Vec<(u32, OwnedFd, u32, u32, u64)>,
    width: i32,
    height: i32,
    format: u32,
    flags: u32,
) -> Option<Dmabuf> {
    let [(0, fd, offset, stride, modifier)]: [(u32, OwnedFd, u32, u32, u64); 1] =
        planes.try_into().ok()?
    else {
        return None;
    };
    if !FORMATS.contains(&format)
        || !matches!(modifier, DRM_FORMAT_MOD_LINEAR | DRM_FORMAT_MOD_INVALID)
        || width <= 0
        || height <= 0
        // Interlaced and bottom-first buffers (flags 2 and 4) aren't supported.
        || flags & !1 != 0
    {
        return None;
    }
    let (width, height) = (width as u32, height as u32);
    let (offset, stride) = (offset as usize, stride as usize);
    let row = (width as usize).checked_mul(4)?;
    if stride < row {
        return None;
    }
    let len = stride
        .checked_mul(height as usize - 1)?
        .checked_add(offset)?
        .checked_add(row)?;
    Some(Dmabuf {
        map: Arc::new(Mapping::new(fd, len)?),
        offset,
        stride,
        width,
        height,
        format,
        y_invert: flags & 1 != 0,
    })
}

impl Dispatch<zwp_linux_buffer_params_v1::ZwpLinuxBufferParamsV1, ()> for State {
    fn request(
        st: &mut Self,
        client: &Client,
        params: &zwp_linux_buffer_params_v1::ZwpLinuxBufferParamsV1,
        req: zwp_linux_buffer_params_v1::Request,
        _: &(),
        dh: &DisplayHandle,
        di: &mut DataInit<'_, Self>,
    ) {
        use zwp_linux_buffer_params_v1::{Error, Request as R};
        let Some(p) = st.nested.params.get_mut(&params.id()) else {
            return;
        };
        let flag_bits = |f: WEnum<zwp_linux_buffer_params_v1::Flags>| match f {
            WEnum::Value(v) => v.bits(),
            WEnum::Unknown(u) => u,
        };
        match req {
            R::Add {
                fd,
                plane_idx,
                offset,
                stride,
                modifier_hi,
                modifier_lo,
            } => {
                if p.used {
                    params.post_error(Error::AlreadyUsed, "the params were already used");
                } else if p.planes.iter().any(|x| x.0 == plane_idx) {
                    params.post_error(Error::PlaneSet, "the plane was already set");
                } else {
                    let modifier = u64::from(modifier_hi) << 32 | u64::from(modifier_lo);
                    p.planes.push((plane_idx, fd, offset, stride, modifier));
                }
            }
            R::Create {
                width,
                height,
                format,
                flags,
            } => {
                if std::mem::replace(&mut p.used, true) {
                    params.post_error(Error::AlreadyUsed, "the params were already used");
                    return;
                }
                let planes = std::mem::take(&mut p.planes);
                let buffer =
                    import(planes, width, height, format, flag_bits(flags)).and_then(|d| {
                        let b = client
                            .create_resource::<wl_buffer::WlBuffer, (), State>(dh, 1, ())
                            .ok()?;
                        st.buffers.insert(b.id(), BufferInfo::Dmabuf(d));
                        Some(b)
                    });
                match buffer {
                    Some(b) => params.created(&b),
                    None => params.failed(),
                }
            }
            R::CreateImmed {
                buffer_id,
                width,
                height,
                format,
                flags,
            } => {
                if std::mem::replace(&mut p.used, true) {
                    params.post_error(Error::AlreadyUsed, "the params were already used");
                    return;
                }
                let planes = std::mem::take(&mut p.planes);
                match import(planes, width, height, format, flag_bits(flags)) {
                    Some(d) => {
                        let b = di.init(buffer_id, ());
                        st.buffers.insert(b.id(), BufferInfo::Dmabuf(d));
                    }
                    None => {
                        // The protocol lets a failed immediate import end the client.
                        di.init(buffer_id, ());
                        params.post_error(
                            Error::InvalidWlBuffer,
                            "only one linear plane of argb8888, xrgb8888, abgr8888 or xbgr8888 that can be mapped",
                        );
                    }
                }
            }
            _ => {}
        }
    }

    fn destroyed(
        st: &mut Self,
        _: ClientId,
        r: &zwp_linux_buffer_params_v1::ZwpLinuxBufferParamsV1,
        _: &(),
    ) {
        st.nested.params.remove(&r.id());
    }
}

// ---- zwp_relative_pointer_manager_v1 ----

impl GlobalDispatch<zwp_relative_pointer_manager_v1::ZwpRelativePointerManagerV1, ()> for State {
    fn bind(
        _: &mut Self,
        _: &DisplayHandle,
        _: &Client,
        r: New<zwp_relative_pointer_manager_v1::ZwpRelativePointerManagerV1>,
        _: &(),
        di: &mut DataInit<'_, Self>,
    ) {
        di.init(r, ());
    }
}

impl Dispatch<zwp_relative_pointer_manager_v1::ZwpRelativePointerManagerV1, ()> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        _: &zwp_relative_pointer_manager_v1::ZwpRelativePointerManagerV1,
        req: zwp_relative_pointer_manager_v1::Request,
        _: &(),
        _: &DisplayHandle,
        di: &mut DataInit<'_, Self>,
    ) {
        if let zwp_relative_pointer_manager_v1::Request::GetRelativePointer { id, .. } = req {
            st.nested.relative_pointers.push(di.init(id, ()));
        }
    }
}

impl Dispatch<zwp_relative_pointer_v1::ZwpRelativePointerV1, ()> for State {
    fn request(
        _: &mut Self,
        _: &Client,
        _: &zwp_relative_pointer_v1::ZwpRelativePointerV1,
        _: zwp_relative_pointer_v1::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
    }

    fn destroyed(
        st: &mut Self,
        _: ClientId,
        r: &zwp_relative_pointer_v1::ZwpRelativePointerV1,
        _: &(),
    ) {
        st.nested.relative_pointers.retain(|x| x != r);
    }
}

// ---- zwp_pointer_constraints_v1 ----

impl GlobalDispatch<zwp_pointer_constraints_v1::ZwpPointerConstraintsV1, ()> for State {
    fn bind(
        _: &mut Self,
        _: &DisplayHandle,
        _: &Client,
        r: New<zwp_pointer_constraints_v1::ZwpPointerConstraintsV1>,
        _: &(),
        di: &mut DataInit<'_, Self>,
    ) {
        di.init(r, ());
    }
}

impl Dispatch<zwp_pointer_constraints_v1::ZwpPointerConstraintsV1, ()> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        _: &zwp_pointer_constraints_v1::ZwpPointerConstraintsV1,
        req: zwp_pointer_constraints_v1::Request,
        _: &(),
        _: &DisplayHandle,
        di: &mut DataInit<'_, Self>,
    ) {
        use zwp_pointer_constraints_v1::{Lifetime, Request as R};
        match req {
            R::LockPointer {
                id,
                surface,
                lifetime,
                ..
            } => {
                st.nested.locks.push(Lock {
                    resource: di.init(id, ()),
                    surface: surface.id(),
                    oneshot: lifetime == WEnum::Value(Lifetime::Oneshot),
                    active: false,
                    spent: false,
                });
                st.update_locks();
            }
            R::ConfinePointer { id, .. } => {
                // The pointer never leaves the one full-screen surface: every confinement holds.
                di.init(id, ()).confined();
            }
            _ => {}
        }
    }
}

impl Dispatch<zwp_locked_pointer_v1::ZwpLockedPointerV1, ()> for State {
    fn request(
        _: &mut Self,
        _: &Client,
        _: &zwp_locked_pointer_v1::ZwpLockedPointerV1,
        _: zwp_locked_pointer_v1::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
    }

    fn destroyed(
        st: &mut Self,
        _: ClientId,
        r: &zwp_locked_pointer_v1::ZwpLockedPointerV1,
        _: &(),
    ) {
        st.nested.locks.retain(|l| &l.resource != r);
    }
}

impl Dispatch<zwp_confined_pointer_v1::ZwpConfinedPointerV1, ()> for State {
    fn request(
        _: &mut Self,
        _: &Client,
        _: &zwp_confined_pointer_v1::ZwpConfinedPointerV1,
        _: zwp_confined_pointer_v1::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
    }
}

// ---- zxdg_decoration_manager_v1 ----

impl GlobalDispatch<zxdg_decoration_manager_v1::ZxdgDecorationManagerV1, ()> for State {
    fn bind(
        _: &mut Self,
        _: &DisplayHandle,
        _: &Client,
        r: New<zxdg_decoration_manager_v1::ZxdgDecorationManagerV1>,
        _: &(),
        di: &mut DataInit<'_, Self>,
    ) {
        di.init(r, ());
    }
}

impl Dispatch<zxdg_decoration_manager_v1::ZxdgDecorationManagerV1, ()> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        _: &zxdg_decoration_manager_v1::ZxdgDecorationManagerV1,
        req: zxdg_decoration_manager_v1::Request,
        _: &(),
        _: &DisplayHandle,
        di: &mut DataInit<'_, Self>,
    ) {
        if let zxdg_decoration_manager_v1::Request::GetToplevelDecoration { id, toplevel } = req {
            let d = di.init(id, toplevel.id());
            st.decorate(&d, &toplevel.id());
        }
    }
}

impl State {
    /// Full-screen and maximized windows have no frame, so the client is told not to draw one
    /// (libdecor would otherwise put a title bar on a nested compositor's window).
    fn decorate(
        &mut self,
        d: &zxdg_toplevel_decoration_v1::ZxdgToplevelDecorationV1,
        toplevel: &ObjectId,
    ) {
        d.configure(zxdg_toplevel_decoration_v1::Mode::ServerSide);
        if let Some(i) = self
            .toplevels
            .iter()
            .position(|t| &t.toplevel.id() == toplevel)
        {
            self.configure(i);
        }
    }
}

impl Dispatch<zxdg_toplevel_decoration_v1::ZxdgToplevelDecorationV1, ObjectId> for State {
    fn request(
        st: &mut Self,
        _: &Client,
        d: &zxdg_toplevel_decoration_v1::ZxdgToplevelDecorationV1,
        req: zxdg_toplevel_decoration_v1::Request,
        toplevel: &ObjectId,
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
        use zxdg_toplevel_decoration_v1::Request as R;
        if matches!(req, R::SetMode { .. } | R::UnsetMode) {
            st.decorate(d, toplevel);
        }
    }
}
