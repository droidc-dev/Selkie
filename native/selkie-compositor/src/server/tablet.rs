//! A stylus as a tablet tool (`zwp_tablet_v2`), so drawing apps get pressure and tilt.
//!
//! Each client that asks for the seat's tablets is told of one tablet with two tools, a pen and an
//! eraser, both with pressure and tilt. The platform's stylus events ([`Stylus`]) go to the tool of
//! the client under the point: proximity, contact, position, pressure and tilt, one frame per event.
//! A client that never asked (or a nested session compositor, which takes no tablets from its host)
//! gets the same strokes as touches instead, so a stylus always at least draws.

use super::State;
use crate::Input;
use wayland_protocols::wp::tablet::zv2::server::{
    zwp_tablet_manager_v2, zwp_tablet_seat_v2, zwp_tablet_tool_v2, zwp_tablet_v2,
};
use wayland_server::backend::ClientId;
use wayland_server::protocol::wl_surface;
use wayland_server::{Client, DataInit, Dispatch, DisplayHandle, GlobalDispatch, New, Resource};

/// The touch id a stylus uses when its strokes go out as touches.
pub const TOUCH_ID: i32 = 0x5e1;

/// What the stylus is doing.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Phase {
    /// Near the screen, not touching.
    Hover,
    /// Touched down.
    Down,
    /// Moving while touching.
    Move,
    /// Lifted, still near.
    Up,
    /// Gone from the screen.
    Out,
}

/// One stylus event from the platform, at output pixel (x, y).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Stylus {
    pub phase: Phase,
    pub eraser: bool,
    pub x: f64,
    pub y: f64,
    /// 0 to 1.
    pub pressure: f64,
    /// Degrees from upright, along each axis.
    pub tilt_x: f64,
    pub tilt_y: f64,
}

/// Pressure as the protocol carries it: 0 to 65535.
pub fn pressure_units(pressure: f64) -> u32 {
    if pressure.is_finite() {
        (pressure.clamp(0.0, 1.0) * 65535.0).round() as u32
    } else {
        0
    }
}

struct Seat {
    seat: zwp_tablet_seat_v2::ZwpTabletSeatV2,
    tablet: zwp_tablet_v2::ZwpTabletV2,
    pen: zwp_tablet_tool_v2::ZwpTabletToolV2,
    eraser: zwp_tablet_tool_v2::ZwpTabletToolV2,
}

/// Where the stylus is now.
struct Near {
    tool: zwp_tablet_tool_v2::ZwpTabletToolV2,
    surface: wl_surface::WlSurface,
    down: bool,
}

#[derive(Default)]
pub(super) struct Tablets {
    seats: Vec<Seat>,
    near: Option<Near>,
    /// The stroke in progress is going out as touches.
    touching: bool,
}

impl State {
    pub(super) fn stylus(&mut self, s: Stylus) {
        let Some((surface, sx, sy)) = self.drop_target(s.x, s.y) else {
            return;
        };
        let tool = surface.client().and_then(|c| {
            self.tablets
                .seats
                .iter()
                .find(|t| t.seat.client().is_some_and(|o| o.id() == c.id()))
                .map(|t| {
                    (
                        t.tablet.clone(),
                        if s.eraser { &t.eraser } else { &t.pen }.clone(),
                    )
                })
        });
        let Some((tablet, tool)) = tool else {
            return self.stylus_as_touch(s);
        };
        let t = self.time();
        // A stroke stays with the surface it began on; hovering follows the point.
        let moved_on = self.tablets.near.as_ref().is_some_and(|n| {
            !n.down && (n.surface.id() != surface.id() || n.tool.id() != tool.id())
        });
        if moved_on {
            self.stylus_leave(t);
        }
        if s.phase == Phase::Out {
            return self.stylus_leave(t);
        }
        if self.tablets.near.is_none() {
            let serial = self.next_serial();
            tool.proximity_in(serial, &tablet, &surface);
            self.tablets.near = Some(Near {
                tool: tool.clone(),
                surface: surface.clone(),
                down: false,
            });
        }
        let serial = self.next_serial();
        let Some(near) = self.tablets.near.as_mut() else {
            return;
        };
        // Mid-stroke on another surface: keep the stroke's own tool, at this point all the same.
        let tool = near.tool.clone();
        match s.phase {
            Phase::Down if !near.down => {
                near.down = true;
                tool.motion(sx, sy);
                tool.down(serial);
            }
            Phase::Up if near.down => {
                near.down = false;
                tool.motion(sx, sy);
                tool.up();
            }
            _ => tool.motion(sx, sy),
        }
        if near.down {
            tool.pressure(pressure_units(s.pressure));
            tool.tilt(s.tilt_x.clamp(-90.0, 90.0), s.tilt_y.clamp(-90.0, 90.0));
        }
        tool.frame(t);
        self.inputs += 1;
    }

    fn stylus_leave(&mut self, t: u32) {
        if let Some(n) = self.tablets.near.take() {
            if n.tool.is_alive() {
                if n.down {
                    n.tool.up();
                }
                n.tool.proximity_out();
                n.tool.frame(t);
            }
        }
    }

    fn stylus_as_touch(&mut self, s: Stylus) {
        let (id, x, y) = (TOUCH_ID, s.x, s.y);
        match s.phase {
            Phase::Down => {
                self.tablets.touching = true;
                self.input(Input::TouchDown { id, x, y });
            }
            Phase::Move if self.tablets.touching => self.input(Input::TouchMotion { id, x, y }),
            Phase::Up | Phase::Out if self.tablets.touching => {
                self.tablets.touching = false;
                self.input(Input::TouchUp { id });
            }
            _ => {}
        }
    }

    fn tablet_seat_gone(&mut self, seat: &zwp_tablet_seat_v2::ZwpTabletSeatV2) {
        self.tablets.seats.retain(|s| s.seat.id() != seat.id());
        if self
            .tablets
            .near
            .as_ref()
            .is_some_and(|n| !n.tool.is_alive() || !n.surface.is_alive())
        {
            self.tablets.near = None;
        }
    }
}

impl GlobalDispatch<zwp_tablet_manager_v2::ZwpTabletManagerV2, ()> for State {
    fn bind(
        _: &mut Self,
        _: &DisplayHandle,
        _: &Client,
        r: New<zwp_tablet_manager_v2::ZwpTabletManagerV2>,
        _: &(),
        di: &mut DataInit<'_, Self>,
    ) {
        di.init(r, ());
    }
}

impl Dispatch<zwp_tablet_manager_v2::ZwpTabletManagerV2, ()> for State {
    fn request(
        st: &mut Self,
        client: &Client,
        _: &zwp_tablet_manager_v2::ZwpTabletManagerV2,
        req: zwp_tablet_manager_v2::Request,
        _: &(),
        dh: &DisplayHandle,
        di: &mut DataInit<'_, Self>,
    ) {
        let zwp_tablet_manager_v2::Request::GetTabletSeat { tablet_seat, .. } = req else {
            return;
        };
        let seat = di.init(tablet_seat, ());
        let v = seat.version();
        let (Ok(tablet), Ok(pen), Ok(eraser)) = (
            client.create_resource::<zwp_tablet_v2::ZwpTabletV2, (), State>(dh, v, ()),
            client.create_resource::<zwp_tablet_tool_v2::ZwpTabletToolV2, (), State>(dh, v, ()),
            client.create_resource::<zwp_tablet_tool_v2::ZwpTabletToolV2, (), State>(dh, v, ()),
        ) else {
            return;
        };
        seat.tablet_added(&tablet);
        tablet.name("Selkie stylus".into());
        tablet.done();
        for (tool, kind) in [
            (&pen, zwp_tablet_tool_v2::Type::Pen),
            (&eraser, zwp_tablet_tool_v2::Type::Eraser),
        ] {
            seat.tool_added(tool);
            tool._type(kind);
            tool.capability(zwp_tablet_tool_v2::Capability::Pressure);
            tool.capability(zwp_tablet_tool_v2::Capability::Tilt);
            tool.done();
        }
        st.tablets.seats.push(Seat {
            seat,
            tablet,
            pen,
            eraser,
        });
    }
}

impl Dispatch<zwp_tablet_seat_v2::ZwpTabletSeatV2, ()> for State {
    fn request(
        _: &mut Self,
        _: &Client,
        _: &zwp_tablet_seat_v2::ZwpTabletSeatV2,
        _: zwp_tablet_seat_v2::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
    }

    fn destroyed(st: &mut Self, _: ClientId, seat: &zwp_tablet_seat_v2::ZwpTabletSeatV2, _: &()) {
        st.tablet_seat_gone(seat);
    }
}

impl Dispatch<zwp_tablet_v2::ZwpTabletV2, ()> for State {
    fn request(
        _: &mut Self,
        _: &Client,
        _: &zwp_tablet_v2::ZwpTabletV2,
        _: zwp_tablet_v2::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
    }
}

impl Dispatch<zwp_tablet_tool_v2::ZwpTabletToolV2, ()> for State {
    // set_cursor: the platform draws no cursor for a stylus.
    fn request(
        _: &mut Self,
        _: &Client,
        _: &zwp_tablet_tool_v2::ZwpTabletToolV2,
        _: zwp_tablet_tool_v2::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
    }

    fn destroyed(st: &mut Self, _: ClientId, tool: &zwp_tablet_tool_v2::ZwpTabletToolV2, _: &()) {
        if st
            .tablets
            .near
            .as_ref()
            .is_some_and(|n| n.tool.id() == tool.id())
        {
            st.tablets.near = None;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pressure_is_scaled_and_clamped() {
        assert_eq!(pressure_units(0.0), 0);
        assert_eq!(pressure_units(1.0), 65535);
        assert_eq!(pressure_units(0.5), 32768);
        assert_eq!(pressure_units(7.0), 65535);
        assert_eq!(pressure_units(-1.0), 0);
        assert_eq!(pressure_units(f64::NAN), 0);
    }
}
