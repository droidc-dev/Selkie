//! JNI entry points for `io.github.keplersj.selkie.display.NativeCompositor` and the
//! `ANativeWindow` frame sink.

use crate::{
    server, ClipboardSink, Frame, FrameSink, Input, TextInputSink, TextInputState, TextInputUpdate,
};
use jni::objects::{GlobalRef, JClass, JIntArray, JObject, JString, JValue};
use jni::sys::{jboolean, jfloat, jint, jlong, jstring, JNI_TRUE};
use jni::JNIEnv;
use std::ffi::c_void;

#[repr(C)]
struct ANativeWindow {
    _private: [u8; 0],
}

#[repr(C)]
struct ANativeWindowBuffer {
    width: i32,
    height: i32,
    stride: i32,
    format: i32,
    bits: *mut c_void,
    reserved: [u32; 6],
}

/// `WINDOW_FORMAT_RGBX_8888`: bytes R, G, B, X.
const RGBX_8888: i32 = 2;

#[link(name = "android")]
extern "C" {
    fn ANativeWindow_fromSurface(
        env: *mut jni::sys::JNIEnv,
        surface: jni::sys::jobject,
    ) -> *mut ANativeWindow;
    fn ANativeWindow_release(window: *mut ANativeWindow);
    fn ANativeWindow_setBuffersGeometry(
        window: *mut ANativeWindow,
        w: i32,
        h: i32,
        format: i32,
    ) -> i32;
    fn ANativeWindow_lock(
        window: *mut ANativeWindow,
        out: *mut ANativeWindowBuffer,
        dirty: *mut c_void,
    ) -> i32;
    fn ANativeWindow_unlockAndPost(window: *mut ANativeWindow) -> i32;
}

/// Draws frames into a SurfaceView's window. The buffer has the frame's size and the system
/// compositor scales it to the view, except for a frame a few pixels short of the view
/// ([`crate::unscaled`]): that one is drawn at its own size in the top-left corner of a view-sized
/// buffer, the rest black.
struct WindowSink {
    window: *mut ANativeWindow,
    geometry: (u32, u32),
    view: (u32, u32),
}

// SAFETY: ANativeWindow is reference counted and usable from any thread; only the compositor
// thread uses it after creation.
unsafe impl Send for WindowSink {}

impl Drop for WindowSink {
    fn drop(&mut self) {
        // SAFETY: we hold the reference acquired by ANativeWindow_fromSurface.
        unsafe { ANativeWindow_release(self.window) };
    }
}

impl FrameSink for WindowSink {
    fn present(&mut self, frame: &Frame) {
        // SAFETY: valid window; the locked buffer is written within its stride and height.
        unsafe {
            let target = if crate::unscaled((frame.width, frame.height), self.view) {
                self.view
            } else {
                (frame.width, frame.height)
            };
            if self.geometry != target {
                if ANativeWindow_setBuffersGeometry(
                    self.window,
                    target.0 as i32,
                    target.1 as i32,
                    RGBX_8888,
                ) != 0
                {
                    return;
                }
                self.geometry = target;
            }
            let mut b: ANativeWindowBuffer = std::mem::zeroed();
            if ANativeWindow_lock(self.window, &mut b, std::ptr::null_mut()) != 0 {
                return;
            }
            let w = (b.width.max(0) as usize).min(frame.width as usize);
            let h = (b.height.max(0) as usize).min(frame.height as usize);
            let dst = b.bits as *mut u32;
            for y in 0..h {
                let src = &frame.pixels[y * frame.width as usize..][..w];
                let row = std::slice::from_raw_parts_mut(dst.add(y * b.stride as usize), w);
                for (d, s) in row.iter_mut().zip(src) {
                    // 0xAARRGGBB -> little-endian R, G, B, X
                    *d = 0xff00_0000 | ((s >> 16) & 0xff) | (s & 0xff00) | ((s & 0xff) << 16);
                }
            }
            // A frame smaller than the buffer: black to the right of it and below it.
            let (bw, bh) = (b.width.max(0) as usize, b.height.max(0) as usize);
            if w < bw || h < bh {
                for y in 0..bh {
                    let from = if y < h { w } else { 0 };
                    let row = std::slice::from_raw_parts_mut(dst.add(y * b.stride as usize), bw);
                    row[from..].fill(0xff00_0000);
                }
            }
            ANativeWindow_unlockAndPost(self.window);
        }
    }
}

fn handle<'a>(h: jlong) -> Option<&'a server::Handle> {
    // SAFETY: `h` is a pointer returned by nativeStart and not yet passed to nativeStop.
    (h != 0).then(|| unsafe { &*(h as *const server::Handle) })
}

#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeStart<'l>(
    env: JNIEnv<'l>,
    _: JClass<'l>,
    socket: JString<'l>,
    width: jint,
    height: jint,
) -> jlong {
    start(env, socket, width, height, None, None)
}

#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeStartPhone<
    'l,
>(
    env: JNIEnv<'l>,
    _: JClass<'l>,
    socket: JString<'l>,
    width: jint,
    height: jint,
    scale: jfloat,
    xdpi: jfloat,
    ydpi: jfloat,
) -> jlong {
    start(
        env,
        socket,
        width,
        height,
        None,
        Some(server::Panel {
            scale: scale as f64,
            xdpi: xdpi as f64,
            ydpi: ydpi as f64,
        }),
    )
}

/// App mode: one app on its own at `scale` (Android's density).
#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeStartApp<
    'l,
>(
    env: JNIEnv<'l>,
    _: JClass<'l>,
    socket: JString<'l>,
    width: jint,
    height: jint,
    scale: jfloat,
) -> jlong {
    start(env, socket, width, height, Some(scale as f64), None)
}

fn start(
    mut env: JNIEnv<'_>,
    socket: JString<'_>,
    width: jint,
    height: jint,
    scale: Option<f64>,
    phone: Option<server::Panel>,
) -> jlong {
    let path: String = match env.get_string(&socket) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    let (path, w, h) = (
        std::path::Path::new(&path),
        width.max(1) as u32,
        height.max(1) as u32,
    );
    let started = match (scale, phone) {
        (_, Some(p)) => server::start_phone(path, w, h, p, None),
        (Some(s), None) => server::start_app(path, w, h, s, None),
        (None, None) => server::start(path, w, h, None),
    };
    match started {
        Ok(h) => Box::into_raw(Box::new(h)) as jlong,
        Err(e) => {
            let _ = env.throw_new("java/io/IOException", e.to_string());
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeSetPanel(
    _: JNIEnv<'_>,
    _: JClass<'_>,
    h: jlong,
    scale: jfloat,
    xdpi: jfloat,
    ydpi: jfloat,
) {
    if let Some(h) = handle(h) {
        h.send(server::Command::Panel(server::Panel {
            scale: scale as f64,
            xdpi: xdpi as f64,
            ydpi: ydpi as f64,
        }));
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeSetSurface<
    'l,
>(
    env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    surface: JObject<'l>,
    width: jint,
    height: jint,
) {
    let Some(h) = handle(h) else { return };
    if surface.is_null() {
        h.send(server::Command::Sink(None));
        return;
    }
    // SAFETY: a live Surface from the caller; the returned window carries its own reference.
    let window = unsafe { ANativeWindow_fromSurface(env.get_raw(), surface.as_raw()) };
    if window.is_null() {
        h.send(server::Command::Sink(None));
        return;
    }
    h.send(server::Command::Output {
        width: width.max(1) as u32,
        height: height.max(1) as u32,
    });
    h.send(server::Command::Sink(Some(Box::new(WindowSink {
        window,
        geometry: (0, 0),
        view: (width.max(1) as u32, height.max(1) as u32),
    }))));
}

/// `kind`: 0 touch down, 1 touch motion, 2 touch up, 3 touch cancel, 4 pointer motion,
/// 5 pointer button (`code` = BTN_*), 6 pointer axis (`x`, `y` = scroll deltas), 7 key (`code` = evdev).
#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeInput<'l>(
    _: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    kind: jint,
    code: jint,
    pressed: jboolean,
    x: jfloat,
    y: jfloat,
) {
    let Some(h) = handle(h) else { return };
    let (x, y, pressed) = (x as f64, y as f64, pressed == JNI_TRUE);
    let input = match kind {
        0 => Input::TouchDown { id: code, x, y },
        1 => Input::TouchMotion { id: code, x, y },
        2 => Input::TouchUp { id: code },
        3 => Input::TouchCancel,
        4 => Input::PointerMotion { x, y },
        5 => Input::PointerButton {
            button: code as u32,
            pressed,
        },
        6 => Input::PointerAxis { dx: x, dy: y },
        7 => Input::Key {
            code: code as u32,
            pressed,
        },
        _ => return,
    };
    h.send(server::Command::Input(input));
}

/// Hands text a guest client copied to a Kotlin `NativeCompositor.ClipboardListener`.
struct JavaClipboard {
    vm: jni::JavaVM,
    listener: GlobalRef,
}

impl ClipboardSink for JavaClipboard {
    fn copied(&mut self, text: String) {
        // A reader thread of the compositor's: attached for the call, detached after it.
        let Ok(mut env) = self.vm.attach_current_thread() else {
            return;
        };
        let Ok(s) = env.new_string(text) else {
            return;
        };
        let r = env.call_method(
            self.listener.as_obj(),
            "copied",
            "(Ljava/lang/String;)V",
            &[JValue::Object(&s)],
        );
        if r.is_err() && env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
    }

    fn dragged(&mut self, mime: &str, bytes: Vec<u8>) {
        let Ok(mut env) = self.vm.attach_current_thread() else {
            return;
        };
        let (Ok(m), Ok(b)) = (env.new_string(mime), env.byte_array_from_slice(&bytes)) else {
            return;
        };
        let r = env.call_method(
            self.listener.as_obj(),
            "dragged",
            "(Ljava/lang/String;[B)V",
            &[JValue::Object(&m), JValue::Object(&b)],
        );
        if r.is_err() && env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
    }

    fn copied_image(&mut self, mime: &str, bytes: Vec<u8>) {
        let Ok(mut env) = self.vm.attach_current_thread() else {
            return;
        };
        let (Ok(m), Ok(b)) = (env.new_string(mime), env.byte_array_from_slice(&bytes)) else {
            return;
        };
        let r = env.call_method(
            self.listener.as_obj(),
            "copiedImage",
            "(Ljava/lang/String;[B)V",
            &[JValue::Object(&m), JValue::Object(&b)],
        );
        if r.is_err() && env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
    }
}

/// An image on Android's clipboard, offered to guest clients under `mime`.
#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeSetClipboardImage<
    'l,
>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    mime: JString<'l>,
    bytes: jni::objects::JByteArray<'l>,
) {
    let Some(h) = handle(h) else { return };
    if mime.is_null() || bytes.is_null() {
        return;
    }
    let Ok(mime) = env.get_string(&mime).map(String::from) else {
        return;
    };
    let Ok(bytes) = env.convert_byte_array(&bytes) else {
        return;
    };
    h.send(server::Command::ClipboardImage(mime, bytes));
}

/// A stylus event at view pixel (x, y). `phase`: 0 hover, 1 down, 2 move, 3 up, 4 out.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeStylus<'l>(
    _: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    phase: jint,
    eraser: jboolean,
    x: jfloat,
    y: jfloat,
    pressure: jfloat,
    tilt_x: jfloat,
    tilt_y: jfloat,
) {
    use server::tablet::Phase;
    let Some(h) = handle(h) else { return };
    let phase = match phase {
        0 => Phase::Hover,
        1 => Phase::Down,
        2 => Phase::Move,
        3 => Phase::Up,
        4 => Phase::Out,
        _ => return,
    };
    h.send(server::Command::Stylus(server::tablet::Stylus {
        phase,
        eraser: eraser == JNI_TRUE,
        x: f64::from(x),
        y: f64::from(y),
        pressure: f64::from(pressure),
        tilt_x: f64::from(tilt_x),
        tilt_y: f64::from(tilt_y),
    }));
}

/// Something dragged from an Android app and dropped on the view at pixel (x, y): UTF-8 text as
/// `text/plain`, or an image.
#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeDrop<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    x: jfloat,
    y: jfloat,
    mime: JString<'l>,
    bytes: jni::objects::JByteArray<'l>,
) {
    let Some(h) = handle(h) else { return };
    if mime.is_null() || bytes.is_null() {
        return;
    }
    let Ok(mime) = env.get_string(&mime).map(String::from) else {
        return;
    };
    let Ok(bytes) = env.convert_byte_array(&bytes) else {
        return;
    };
    h.send(server::Command::Drop {
        x: f64::from(x),
        y: f64::from(y),
        mime,
        bytes,
    });
}

/// `listener` (a `NativeCompositor.ClipboardListener`, or null to stop) receives the text guest
/// clients copy.
#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeSetClipboardListener<
    'l,
>(
    env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    listener: JObject<'l>,
) {
    let Some(h) = handle(h) else { return };
    if listener.is_null() {
        h.send(server::Command::ClipboardSink(None));
        return;
    }
    let (Ok(vm), Ok(listener)) = (env.get_java_vm(), env.new_global_ref(&listener)) else {
        return;
    };
    h.send(server::Command::ClipboardSink(Some(Box::new(
        JavaClipboard { vm, listener },
    ))));
}

/// The Android clipboard's text (null: it has none), offered to guest clients.
#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeSetClipboard<
    'l,
>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    text: JString<'l>,
) {
    let Some(h) = handle(h) else { return };
    let text = if text.is_null() {
        None
    } else {
        match env.get_string(&text) {
            Ok(s) => Some(s.into()),
            Err(_) => return,
        }
    };
    h.send(server::Command::Clipboard(text));
}

struct JavaTextInput {
    vm: jni::JavaVM,
    listener: GlobalRef,
}

impl TextInputSink for JavaTextInput {
    fn changed(&mut self, state: Option<TextInputState>) {
        // The compositor thread: attached once, for its lifetime.
        let Ok(mut env) = self.vm.attach_current_thread_permanently() else {
            return;
        };
        let st = state.as_ref();
        let surrounding = st.and_then(|s| s.surrounding.as_ref());
        let text = match surrounding {
            Some(s) => match env.new_string(&s.text) {
                Ok(t) => JObject::from(t),
                Err(_) => return,
            },
            None => JObject::null(),
        };
        let rect = match st.and_then(|s| s.cursor_rect) {
            Some(r) => match env.new_int_array(4) {
                Ok(a) => {
                    if env.set_int_array_region(&a, 0, &r).is_err() {
                        return;
                    }
                    JObject::from(a)
                }
                Err(_) => return,
            },
            None => JObject::null(),
        };
        let int = |v: usize| v.min(i32::MAX as usize) as jint;
        let r = env.call_method(
            self.listener.as_obj(),
            "changed",
            "(ZLjava/lang/String;IIII[II)V",
            &[
                JValue::Bool(st.is_some() as jboolean),
                JValue::Object(&text),
                JValue::Int(surrounding.map_or(0, |s| int(s.cursor))),
                JValue::Int(surrounding.map_or(0, |s| int(s.anchor))),
                JValue::Int(st.map_or(0, |s| s.hint as jint)),
                JValue::Int(st.map_or(0, |s| s.purpose as jint)),
                JValue::Object(&rect),
                JValue::Int(st.map_or(0, |s| s.enables as jint)),
            ],
        );
        if r.is_err() && env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
        let _ = env.delete_local_ref(text);
        let _ = env.delete_local_ref(rect);
    }
}

/// `listener` (a `NativeCompositor.TextInputListener`, or null to stop) hears the focused guest
/// text field's state, on the compositor thread.
#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeSetTextInputListener<
    'l,
>(
    env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    listener: JObject<'l>,
) {
    let Some(h) = handle(h) else { return };
    if listener.is_null() {
        h.send(server::Command::TextInputSink(None));
        return;
    }
    let (Ok(vm), Ok(listener)) = (env.get_java_vm(), env.new_global_ref(&listener)) else {
        return;
    };
    h.send(server::Command::TextInputSink(Some(Box::new(
        JavaTextInput { vm, listener },
    ))));
}

/// An input method update for the focused guest text field (lengths in UTF-16 code units; null
/// strings: none).
#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeTextInput<
    'l,
>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    delete_before: jint,
    delete_after: jint,
    commit: JString<'l>,
    preedit: JString<'l>,
) {
    let Some(h) = handle(h) else { return };
    let mut get = |s: &JString<'l>| -> Option<String> {
        if s.is_null() {
            None
        } else {
            env.get_string(s).ok().map(Into::into)
        }
    };
    let commit = get(&commit);
    let preedit = get(&preedit);
    h.send(server::Command::TextInput(TextInputUpdate {
        delete_before: delete_before.max(0) as usize,
        delete_after: delete_after.max(0) as usize,
        commit,
        preedit,
    }));
}

/// The hardware keyboard's layout for guest keyboards (see `crate::keymap::Layout::from_android`;
/// null keys: the bundled US layout).
#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeSetKeymap<
    'l,
>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    name: JString<'l>,
    keys: JIntArray<'l>,
) {
    let Some(h) = handle(h) else { return };
    if keys.is_null() {
        h.send(server::Command::Keymap(None));
        return;
    }
    let name: String = if name.is_null() {
        String::new()
    } else {
        env.get_string(&name).map(Into::into).unwrap_or_default()
    };
    let Ok(len) = env.get_array_length(&keys) else {
        return;
    };
    let mut buf = vec![0; len.max(0) as usize];
    if env.get_int_array_region(&keys, 0, &mut buf).is_err() {
        return;
    }
    h.send(server::Command::Keymap(Some(
        crate::keymap::Layout::from_android(name, &buf),
    )));
}

#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeStats<'l>(
    env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
) -> jstring {
    let json = handle(h)
        .map(|h| h.stats.lock().unwrap().to_json())
        .unwrap_or_else(|| "null".into());
    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_io_github_keplersj_selkie_display_NativeCompositor_nativeStop<'l>(
    _: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
) {
    if h != 0 {
        // SAFETY: the pointer from nativeStart; the Kotlin side zeroes its copy before calling.
        let h = unsafe { Box::from_raw(h as *mut server::Handle) };
        h.stop();
    }
}
