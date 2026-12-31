//! SUSFS (KernelPatch module) deployment, stepping-aside and status reporting.
//!
//! Layered per the fork plan: the manager writes a next-boot config file, apd
//! deploys the module into the KPM auto-load directory before the kernel
//! scans it, the load state is read back at boot-completed into a status file
//! for the M3 settings page, and user-installed SUSFS modules make the
//! built-in deployment step aside.

use std::ffi::CString;
use std::fs;
use std::path::Path;

use anyhow::{Context, Result};
use libc::{c_long, syscall};
use serde::Serialize;

use crate::supercall::{sc_kpm_control, sc_kpm_list};

const CONFIG: &str = "/data/adb/ap/susfs_enabled";
const KPM_ROOT: &str = "/data/adb/ap/kpm";
const SELF_DIR: &str = "/data/adb/ap/kpm/susfs";
const SELF_KPM: &str = "/data/adb/ap/kpm/susfs/susfs.kpm";
const DISABLE_MARKER: &str = "/data/adb/ap/kpm/susfs/disable";
const STAGED_KPM: &str = "/data/adb/ap/bin/susfs.kpm";
const RULES_MARKER: &str = "/data/adb/ap/.susfs_rules_applied";
const STATE: &str = "/data/adb/ap/susfs_state.json";

/// Paths hidden through SUSFS on the first successful load. The manager may
/// grow this later; the marker keeps boot-completed from re-applying.
const DEFAULT_RULES: [&str; 3] = ["/data/adb/ap", "/data/adb/modules", "/data/adb/ap/kpm"];

fn config_enabled() -> bool {
    Path::new(CONFIG).exists()
}

/// A user-installed SUSFS module outside our own deployment directory.
fn find_external() -> Option<String> {
    let entries = fs::read_dir(KPM_ROOT).ok()?;
    for entry in entries.flatten() {
        let name = entry.file_name();
        let name = name.to_string_lossy().to_lowercase();
        // Another module directory that carries a SUSFS module.
        if name.contains("susfs") && name != "susfs" {
            let has_kpm = fs::read_dir(entry.path())
                .map(|files| {
                    files.flatten().any(|f| {
                        f.path().extension().map(|e| e == "kpm").unwrap_or(false)
                    })
                })
                .unwrap_or(false);
            if has_kpm {
                return Some(entry.file_name().to_string_lossy().into_owned());
            }
        }
    }
    // Or user-placed files inside our own directory that we did not deploy.
    if let Ok(files) = fs::read_dir(SELF_DIR) {
        for file in files.flatten() {
            let name = file.file_name();
            let name = name.to_string_lossy();
            if name != "susfs.kpm" && name != "disable" && name.ends_with(".kpm") {
                return Some(name.into_owned());
            }
        }
    }
    None
}

fn deployed() -> bool {
    Path::new(SELF_KPM).exists() || Path::new(DISABLE_MARKER).exists()
}

/// Creates or removes the deployment so the next kernel KPM scan sees the
/// module (or its disable marker). Never touches user-installed modules.
pub fn deploy() -> Result<()> {
    let enabled = config_enabled();
    if !enabled {
        // Only block the directory load; the running instance stays alive
        // until the next reboot either way.
        if Path::new(SELF_DIR).exists() || Path::new(SELF_KPM).exists() {
            fs::create_dir_all(SELF_DIR).context("create kpm/susfs")?;
            fs::write(DISABLE_MARKER, "").context("write susfs disable marker")?;
        }
        return Ok(());
    }
    if find_external().is_some() {
        // A user-installed SUSFS module wins; never overwrite or disable it.
        return Ok(());
    }
    if !Path::new(STAGED_KPM).exists() && !Path::new(SELF_KPM).exists() {
        // Nothing to deploy yet (no module binary shipped/found).
        return Ok(());
    }
    fs::create_dir_all(SELF_DIR).context("create kpm/susfs")?;
    let _ = fs::remove_file(DISABLE_MARKER);
    if Path::new(STAGED_KPM).exists() {
        let staged = fs::read(STAGED_KPM).context("read staged susfs.kpm")?;
        let current = fs::read(SELF_KPM).unwrap_or_default();
        if current != staged {
            fs::write(SELF_KPM, &staged).context("write kpm/susfs/susfs.kpm")?;
        }
        // Kernel-side auto-load reads it; 0644 per the plan.
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(SELF_KPM, fs::Permissions::from_mode(0o644));
        }
    }
    Ok(())
}

/// Manager-facing enable/disable: flip the next-boot config and apply the
/// deployment directory changes right away.
pub fn set_enabled(enabled: bool) -> Result<()> {
    if enabled {
        fs::write(CONFIG, "").context("write susfs_enabled")?;
    } else {
        let _ = fs::remove_file(CONFIG);
    }
    deploy()
}

/// Boot-completed readback: query the loaded KPM list with the superkey and
/// persist the status for the settings page.
pub fn refresh_status(superkey: &Option<String>) -> Result<()> {
    let enabled = config_enabled();
    let external = find_external();
    let mut loaded = false;
    let mut error = String::new();

    if let Some(key) = superkey {
        let ckey = CString::new(key.clone()).unwrap_or_default();
        let mut buf = vec![0u8; 4096];
        let rc = sc_kpm_list(&ckey, &mut buf);
        if rc >= 0 {
            let len = rc as usize;
            let list = String::from_utf8_lossy(&buf[..len.min(buf.len())]);
            loaded = list
                .split(|c| c == ',' || c == '\n' || c == ' ')
                .any(|m| m.trim().eq_ignore_ascii_case("susfs"));
        } else {
            error = format!("kpm list rc={}", rc);
        }
    } else {
        error = "no superkey".to_string();
    }

    // Default hide rules once, after a confirmed successful load.
    if enabled && loaded && !Path::new(RULES_MARKER).exists() {
        if let Some(key) = superkey {
            let ckey = CString::new(key.clone()).unwrap_or_default();
            for path in DEFAULT_RULES {
                let args = CString::new(format!("add {}", path)).unwrap_or_default();
                let mut out = [0u8; 256];
                let rc = sc_kpm_control(&ckey, &CString::new("susfs").unwrap_or_default(), &args, &mut out);
                if rc < 0 {
                    error = format!("susfs add {} rc={}", path, rc).to_string();
                }
            }
            let _ = fs::write(RULES_MARKER, "");
        }
    }

    let state = SusfsState {
        enabled,
        deployed: deployed(),
        external: external.is_some(),
        loaded,
        error,
    };
    let json = serde_json::to_string(&state).context("serialize susfs state")?;
    fs::write(STATE, json).context("write susfs_state.json")
}

#[derive(Serialize)]
struct SusfsState {
    enabled: bool,
    deployed: bool,
    external: bool,
    loaded: bool,
    error: String,
}

/// Manager-facing status: merges the boot-time readback with the live config.
pub fn status_json() -> Result<String> {
    let enabled = config_enabled();
    let external = find_external();
    let mut loaded = false;
    let mut deployed = false;
    let mut error = String::new();
    match fs::read_to_string(STATE) {
        Ok(raw) => {
            let state: serde_json::Value = serde_json::from_str(&raw).context("Invalid SUSFS state")?;
            loaded = state.get("loaded").and_then(|v| v.as_bool()).unwrap_or(false);
            deployed = state.get("deployed").and_then(|v| v.as_bool()).unwrap_or(false);
            error = state
                .get("error")
                .and_then(|v| v.as_str())
                .unwrap_or_default()
                .to_string();
        }
        Err(_) => {
            error = "not reported this boot".to_string();
        }
    }
    let state = serde_json::json!({
        "enabled": enabled,
        "deployed": deployed,
        "external": external.is_some(),
        "loaded": loaded,
        "error": if error.is_empty() { serde_json::Value::Null } else { serde_json::json!(error) },
    });
    Ok(serde_json::to_string(&state)?)
}

/// CLI entry point.
#[derive(clap::Subcommand, Debug)]
pub enum Command {
    /// Enable SUSFS for the next boot
    Enable,
    /// Disable SUSFS for the next boot
    Disable,
    /// Report the deployment and load state
    Status {
        /// Emit the status as JSON
        #[arg(long)]
        json: bool,
    },
}

pub fn run(command: &Command) -> Result<()> {
    match command {
        Command::Enable => {
            set_enabled(true)?;
            println!("SUSFS enabled for the next boot");
        }
        Command::Disable => {
            set_enabled(false)?;
            println!("SUSFS disabled for the next boot");
        }
        Command::Status { json } => {
            let out = status_json()?;
            if *json {
                println!("{}", out);
            } else {
                let state: serde_json::Value = serde_json::from_str(&out)?;
                println!(
                    "SUSFS enabled={} deployed={} external={} loaded={} error={}",
                    state["enabled"],
                    state["deployed"],
                    state["external"],
                    state["loaded"],
                    state["error"]
                );
            }
        }
    }
    Ok(())
}
