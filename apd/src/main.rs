mod apd;
mod assets;
mod cli;
mod defs;
mod event;
mod insmod;
mod late_load;
mod lua;
mod magica;
mod metamodule;
mod module;
mod module_config;
mod package;
#[cfg(any(target_os = "linux", target_os = "android"))]
mod pty;
mod resetprop;
mod restorecon;
mod sepolicy;
mod startup_epoch;
mod susfs;
mod supercall;
mod utils;
mod nekozygisk;
mod nekozygisk_assets;
fn main() -> anyhow::Result<()> {
    cli::run()
}
