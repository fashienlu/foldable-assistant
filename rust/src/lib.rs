const READY: i32 = 1;
const AUTHORIZED: i32 = 2;
const SESSION: i32 = 4;
const BAD_ARGUMENT: i32 = -1;
const NEED_PERMISSION: i32 = -2;
const NEED_SESSION: i32 = -3;
const NOOP: i32 = 1 << 12;
const MIRROR_X: i32 = 1 << 9;
const MIRROR_Y: i32 = 1 << 10;

fn package_ok(name: &str) -> bool {
    name.len() <= 255
      && name.contains('.')
      && name.split('.').all(|part| !part.is_empty() && part.bytes().all(|ch| ch.is_ascii_alphanumeric() || ch == b'_'))
}

fn touch_path_ok(path: &str) -> bool {
    path.strip_prefix("/dev/input/event")
        .is_some_and(|id| (1..=4).contains(&id.len()) && id.bytes().all(|byte| byte.is_ascii_digit()))
}

fn plan(method: &str, flags: i32, value: i32, target: &str, x: bool, y: bool) -> i32 {
    match method {
      "startSession" => {
          if flags & AUTHORIZED == 0 { return NEED_PERMISSION; }
          return if flags & SESSION == 0 { 0 } else { NOOP };
      }
      "topology" | "autoIdle" | "foldStates" | "setFold" | "resetFold" | "apps"
      | "coverFullscreen" | "coverAllowlist" | "touchDevices" | "touchStart"
      | "touchStop" | "touchStatus" | "diagnostics" => {
          if flags & READY == 0 { return NEED_SESSION; }
      }
      _ => return BAD_ARGUMENT,
    }
    match method {
      "setFold" if (0..=1024).contains(&value) => value,
      "setFold" => BAD_ARGUMENT,
      "coverFullscreen" if package_ok(target) && (value == 0 || value == 1) => value,
      "coverFullscreen" => BAD_ARGUMENT,
      "touchStart" if touch_path_ok(target) && matches!(value, 0|90|180|270) =>
          value | if x { MIRROR_X } else { 0 } | if y { MIRROR_Y } else { 0 },
      "touchStart" => BAD_ARGUMENT,
      "diagnostics" => 40,
      "autoIdle" if value == 0 || value == 1 => value,
      "autoIdle" => BAD_ARGUMENT,
      _ => 0,
    }
}

#[no_mangle]
pub extern "C" fn flip_screen_core_version() -> i32 { 1 }

#[no_mangle]
pub unsafe extern "C" fn flip_screen_core_plan(
    method: *const std::ffi::c_char, flags: i32, value: i32,
    target: *const std::ffi::c_char, x: u8, y: u8,
) -> i32 {
    if method.is_null() || target.is_null() { return BAD_ARGUMENT; }
    // The JNI adapter passes borrowed, NUL-terminated strings and releases them on return.
    let Ok(method) = std::ffi::CStr::from_ptr(method).to_str() else { return BAD_ARGUMENT; };
    let Ok(target) = std::ffi::CStr::from_ptr(target).to_str() else { return BAD_ARGUMENT; };
    plan(method, flags, value, target, x != 0, y != 0)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn gate_session_and_retry_noop() {
        assert_eq!(plan("startSession", 0, 0, "", false, false), NEED_PERMISSION);
        assert_eq!(plan("startSession", AUTHORIZED, 0, "", false, false), 0);
        assert_eq!(plan("startSession", AUTHORIZED|SESSION, 0, "", false, false), NOOP);
        assert_eq!(plan("topology", AUTHORIZED, 0, "", false, false), NEED_SESSION);
    }
    #[test] fn allow_only_supported_methods() {
        assert_eq!(plan("shell", READY, 0, "", false, false), BAD_ARGUMENT);
        assert_eq!(plan("virtualScreen", READY, 0, "", false, false), BAD_ARGUMENT);
        assert_eq!(plan("diagnostics", READY, 8000, "", false, false), 40);
    }
    #[test] fn validate_fold() {
        for v in [0,1,5,1024] { assert_eq!(plan("setFold", READY, v, "", false, false),v); }
        for v in [1025,-1,i32::MAX] { assert_eq!(plan("setFold", READY, v, "", false, false),BAD_ARGUMENT); }
    }
    #[test] fn validate_package_and_enable() {
        assert_eq!(plan("coverFullscreen", READY, 1, "com.myscreen.tool_1", false, false),1);
        for name in ["com.myscreen;exit","x","dev..test",".com.test","com.test.","com.ß"] {
          assert_eq!(plan("coverFullscreen", READY, 1, name, false, false),BAD_ARGUMENT);
        }
    }
    #[test] fn normalize_touch_and_bound_devices() {
        assert_eq!(plan("touchStart", READY, 270, "/dev/input/event123", true, true),270|MIRROR_X|MIRROR_Y);
        for (angle,path) in [(45,"/dev/input/event1"),(90,"/dev/input/event12345"),(90,"/dev/input/event-1"),(90,"/dev/input/../event9"),(90,"/dev/input/event1\n")] {
          assert_eq!(plan("touchStart", READY, angle, path, false, false),BAD_ARGUMENT);
        }
    }
}

