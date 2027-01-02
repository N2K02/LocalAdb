//! Original narrowly scoped LocalADB launch supervisor. This module does not
//! implement a Shizuku server, Binder, authentication, cgroups, namespace entry,
//! SELinux changes, other process lookup/termination or arbitrary commands.
//! Linux host tests use only made-up files and a harmless child process.
use std::fs::{self, File, Metadata, OpenOptions};
use std::io;
use std::os::fd::AsRawFd;
use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, ExitStatus, Stdio};
use std::thread;
use std::time::{Duration, Instant};

pub const SHELL_UID: u32 = 2000;
pub const BASE_SHA: &str = "f75b8b74727d281f3d7fd242298f676bfb4ee81d2feb5298aa719b05284fa149";
const MAX_APK_BYTES: u64 = 128 * 1024 * 1024;
const MAX_JNI_BYTES: u64 = 16 * 1024 * 1024;
const HASH_DEADLINE: Duration = Duration::from_secs(15);
const START_DEADLINE: Duration = Duration::from_secs(20);
const CANCEL_DEADLINE: Duration = Duration::from_secs(3);
const ROOT: &str = "/data/local/tmp/dev.n2k02.localadb-shizuku";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Failure {
    Unsupported,
    Ownership,
    OwnershipAt(&'static str),
    Integrity,
    Busy,
    Io,
    TimedOut,
    ChildFailed,
    Stale,
    Cancelled,
}
impl Failure {
    pub fn label(self) -> &'static str {
        match self {
            Self::Unsupported => "unsupported",
            Self::Ownership => "ownership",
            Self::OwnershipAt(stage) => stage,
            Self::Integrity => "integrity",
            Self::Busy => "busy",
            Self::Io => "io",
            Self::TimedOut => "timeout",
            Self::ChildFailed => "child_failed",
            Self::Stale => "stale",
            Self::Cancelled => "cancelled",
        }
    }
}
impl From<io::Error> for Failure {
    fn from(_: io::Error) -> Self {
        Self::Io
    }
}
type Result<T> = std::result::Result<T, Failure>;

// Report only fixed internal stages, not arbitrary paths or OS error text.
fn ownership_at<T>(result: Result<T>, stage: &'static str) -> Result<T> {
    result.map_err(|failure| match failure {
        Failure::Ownership => Failure::OwnershipAt(stage),
        other => other,
    })
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CancelProof {
    NoStarterSpawn,
    MayHaveSpawned,
}

/// Only ABI/digests from the exact checksum-pinned archive are accepted.
struct Pins {
    short: &'static str,
    starter: &'static str,
    rish: &'static str,
}
fn pins() -> Result<Pins> {
    if !cfg!(target_os = "android") {
        return Err(Failure::Unsupported);
    }
    match std::env::consts::ARCH {
        "aarch64" => Ok(Pins {
            short: "arm64",
            starter: "5cdfbcfbf9a84cee89e9b86e2c390be87b13ad042eb1344293aed3414eddaec1",
            rish: "ad84416347ed93971540c5e5ba62e2533511ae42a502b82e6468edbe2ee84a8e",
        }),
        "arm" => Ok(Pins {
            short: "arm",
            starter: "0a87c848474a3f7e87215250af2984466bb69b4b766c38e9f000f2857303c8ae",
            rish: "f0f9adc4e622c66c554ac23af4a38bd5ae3f88279e252f90e63114022c4126e7",
        }),
        "x86" => Ok(Pins {
            short: "x86",
            starter: "23f76856b610040cf78d9749a6387e84a95e96285b1f81b15ee94f0160427505",
            rish: "e0a8254e665bbe5a0481b8cad62fb5a24c0f6bff7433f8a128482ae7189f41f7",
        }),
        "x86_64" => Ok(Pins {
            short: "x86_64",
            starter: "70e4c51ed6075c168d89c10feee4a25b462b1269d00787a8eb3a383865fc4775",
            rish: "7d4d6fd761e19adc14bd4a8926e9cf618944c9bbba32db849258f1e9ecf31421",
        }),
        _ => Err(Failure::Unsupported),
    }
}

fn validate_dir(path: &Path, owner: u32, exact_mode: Option<u32>) -> Result<()> {
    let m = fs::symlink_metadata(path)?;
    let mode = m.mode() & 0o7777;
    if !m.is_dir()
        || m.uid() != owner
        || (mode & 0o7022) != 0
        || exact_mode.is_some_and(|expected| mode != expected)
    {
        return Err(Failure::Ownership);
    }
    if path.canonicalize()? != path {
        return Err(Failure::Ownership);
    }
    Ok(())
}
#[derive(Debug, PartialEq, Eq)]
struct Identity {
    dev: u64,
    ino: u64,
    size: u64,
    mode: u32,
    uid: u32,
    nlink: u64,
    mtime: i64,
    mtime_ns: i64,
    ctime: i64,
    ctime_ns: i64,
}
impl Identity {
    fn read(m: &Metadata) -> Self {
        Self {
            dev: m.dev(),
            ino: m.ino(),
            size: m.len(),
            mode: m.mode(),
            uid: m.uid(),
            nlink: m.nlink(),
            mtime: m.mtime(),
            mtime_ns: m.mtime_nsec(),
            ctime: m.ctime(),
            ctime_ns: m.ctime_nsec(),
        }
    }
}
struct CheckedFile {
    path: PathBuf,
    identity: Identity,
    file: File,
}
impl CheckedFile {
    fn open(path: &Path, owner: u32, mode: u32, maximum: u64) -> Result<Self> {
        // O_NOFOLLOW and O_NONBLOCK avoid a symlink handoff or a blocking FIFO.
        // File descriptors, metadata and path are independently compared.
        let file = OpenOptions::new()
            .read(true)
            .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK | libc::O_CLOEXEC)
            .open(path)
            .map_err(|_| Failure::Ownership)?;
        let m = file.metadata()?;
        let id = Identity::read(&m);
        if !m.is_file()
            || id.uid != owner
            || id.nlink != 1
            || id.mode & 0o7777 != mode
            || id.size == 0
            || id.size > maximum
        {
            return Err(Failure::Ownership);
        }
        let checked = Self {
            path: path.into(),
            identity: id,
            file,
        };
        checked.unchanged()?;
        Ok(checked)
    }
    fn unchanged(&self) -> Result<()> {
        if Identity::read(&self.file.metadata()?) != self.identity
            || Identity::read(&fs::symlink_metadata(&self.path)?) != self.identity
            || self.path.canonicalize()? != self.path
        {
            return Err(Failure::Ownership);
        }
        Ok(())
    }
}

/// Only an owned file inside the validated private directory. Hold the open
/// descriptor until the exact child has exited. Never unlink an existing lock
/// inode (avoids a second simultaneous lock). A killed process releases flock.
struct LaunchLock {
    _file: File,
}
impl LaunchLock {
    fn acquire(path: &Path, owner: u32) -> Result<Self> {
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .mode(0o600)
            .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK | libc::O_CLOEXEC)
            .open(path)
            .map_err(|_| Failure::Ownership)?;
        let m = file.metadata()?;
        if !m.is_file()
            || m.uid() != owner
            || m.nlink() != 1
            || m.mode() & 0o7777 != 0o600
            || Identity::read(&m) != Identity::read(&fs::symlink_metadata(path)?)
        {
            return Err(Failure::Ownership);
        }
        // SAFETY: a live owned fd and supported nonblocking Linux flock flags;
        // no PID lookup, no process other than our own is modified.
        if unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } != 0 {
            return if io::Error::last_os_error().raw_os_error() == Some(libc::EWOULDBLOCK) {
                Err(Failure::Busy)
            } else {
                Err(Failure::Io)
            };
        }
        if Identity::read(&file.metadata()?) != Identity::read(&fs::symlink_metadata(path)?) {
            return Err(Failure::Ownership);
        }
        Ok(Self { _file: file })
    }
}

impl Drop for LaunchLock {
    fn drop(&mut self) {
        // SAFETY: same owned descriptor; explicit unlock immediately releases
        // the lock even during another local thread's transient fork/exec.
        let _ = unsafe { libc::flock(self._file.as_raw_fd(), libc::LOCK_UN) };
    }
}

#[derive(Clone, Copy)]
struct Guards<'a> {
    dir: &'a Path,
    owner: u32,
}
impl Guards<'_> {
    fn read(&self, name: &str) -> Result<Option<String>> {
        use std::io::Read;
        let path = self.dir.join(name);
        match fs::symlink_metadata(&path) {
            Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(None),
            Err(_) => return Err(Failure::Ownership),
            Ok(_) => {}
        }
        let mut checked = CheckedFile::open(&path, self.owner, 0o600, 33)?;
        let mut bytes = Vec::with_capacity(33);
        (&mut checked.file).take(34).read_to_end(&mut bytes)?;
        checked.unchanged()?;
        let value = std::str::from_utf8(&bytes)
            .map_err(|_| Failure::Ownership)?
            .strip_suffix('\n')
            .ok_or(Failure::Ownership)?;
        if !valid_generation(value) {
            return Err(Failure::Ownership);
        }
        Ok(Some(value.into()))
    }
    fn write(&self, name: &str, value: &str) -> Result<()> {
        use std::io::{Read, Write};
        if !valid_generation(value) {
            return Err(Failure::Stale);
        }
        // Existing target must be an owned regular file or absent. Temp name
        // is random OS entropy, never a supplied path. Atomic same-dir rename.
        self.read(name)?;
        let mut nonce = [0u8; 16];
        File::open("/dev/urandom")?.read_exact(&mut nonce)?;
        let hex = b"0123456789abcdef";
        let mut random = String::with_capacity(32);
        for b in nonce {
            random.push(hex[(b >> 4) as usize] as char);
            random.push(hex[(b & 15) as usize] as char);
        }
        let temp = self.dir.join(format!(".localadb-guard-{random}"));
        let mut created = false;
        let result = (|| {
            let mut file = OpenOptions::new()
                .write(true)
                .create_new(true)
                .mode(0o600)
                .custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC)
                .open(&temp)?;
            created = true;
            writeln!(file, "{value}")?;
            file.sync_all()?;
            let m = file.metadata()?;
            if !m.is_file()
                || m.uid() != self.owner
                || m.nlink() != 1
                || m.mode() & 0o7777 != 0o600
                || Identity::read(&m) != Identity::read(&fs::symlink_metadata(&temp)?)
            {
                return Err(Failure::Ownership);
            }
            self.read(name)?;
            fs::rename(&temp, self.dir.join(name))?;
            if self.read(name)?.as_deref() != Some(value) {
                return Err(Failure::Ownership);
            }
            Ok(())
        })();
        if created {
            let _ = fs::remove_file(&temp);
        }
        result
    }
    fn lock(&self) -> Result<LaunchLock> {
        LaunchLock::acquire(&self.dir.join("supervisor.lock"), self.owner)
    }
    fn check(&self, generation: &str) -> Result<bool> {
        if self.read("supervisor.generation")?.as_deref() != Some(generation) {
            return Err(Failure::Stale);
        }
        Ok(self
            .read(&format!("supervisor.cancel.{generation}"))?
            .as_deref()
            == Some(generation))
    }
    fn prepare(&self, generation: &str) -> Result<()> {
        if !valid_generation(generation) {
            return Err(Failure::Stale);
        }
        let _lock = self.lock()?;
        let old = self.read("supervisor.generation")?;
        if let Some(old) = old.as_deref() {
            if old == generation {
                if self.check(generation)?
                    || self.read("supervisor.used")?.as_deref() == Some(generation)
                {
                    return Err(Failure::Stale);
                }
                return Ok(());
            }
            if self.read(&format!("supervisor.cancel.{old}"))?.as_deref() != Some(old) {
                return Err(Failure::Stale);
            }
        }
        self.write("supervisor.generation", generation)?;
        // Only the previous exact generation's owned marker is obsolete.
        // Different generation names ensure a late old cancel cannot clobber
        // a new cancel; same-UID adversaries remain outside this boundary.
        if let Some(old) = old.as_deref() {
            let name = format!("supervisor.cancel.{old}");
            if self.read(&name)?.as_deref() == Some(old) {
                fs::remove_file(self.dir.join(name))?;
            }
        }
        Ok(())
    }
    fn claim_launch(&self, generation: &str) -> Result<LaunchLock> {
        if !valid_generation(generation) {
            return Err(Failure::Stale);
        }
        let lock = self.lock()?;
        if self.check(generation)? {
            return Err(Failure::Cancelled);
        }
        if self.read("supervisor.used")?.as_deref() == Some(generation) {
            return Err(Failure::Stale);
        }
        self.write("supervisor.used", generation)?;
        if self.check(generation)? {
            return Err(Failure::Cancelled);
        }
        Ok(lock)
    }
    fn cancel(&self, generation: &str, budget: Duration) -> Result<CancelProof> {
        if !valid_generation(generation) {
            return Err(Failure::Stale);
        }
        match self.read("supervisor.generation")?.as_deref() {
            Some(old) if old != generation => return Err(Failure::Stale),
            None => {
                let _lock = self.lock()?;
                if self.read("supervisor.generation")?.is_none() {
                    return Ok(CancelProof::NoStarterSpawn);
                }
                return Err(Failure::Stale);
            }
            _ => {}
        }
        self.write(&format!("supervisor.cancel.{generation}"), generation)?;
        let begin = Instant::now();
        loop {
            match self.lock() {
                Ok(_lock) => {
                    if self.check(generation)? {
                        return Ok(
                            if self.read("supervisor.spawned")?.as_deref() == Some(generation) {
                                CancelProof::MayHaveSpawned
                            } else {
                                CancelProof::NoStarterSpawn
                            },
                        );
                    }
                    return Err(Failure::Stale);
                }
                Err(Failure::Busy) if begin.elapsed() < budget => {
                    thread::sleep(Duration::from_millis(50))
                }
                Err(Failure::Busy) => return Err(Failure::TimedOut),
                Err(e) => return Err(e),
            }
        }
    }
}
fn valid_generation(value: &str) -> bool {
    value.len() == 32
        && value
            .bytes()
            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
}
fn owned_root() -> Result<&'static Path> {
    if !cfg!(target_os = "android") {
        return Err(Failure::Unsupported);
    }
    // SAFETY: getuid/geteuid require no inputs and have no side effects.
    if unsafe { libc::getuid() } != SHELL_UID || unsafe { libc::geteuid() } != SHELL_UID {
        return Err(Failure::Ownership);
    }
    let dir = Path::new(ROOT);
    validate_dir(dir, SHELL_UID, Some(0o700))?;
    Ok(dir)
}
pub fn prepare_generation(generation: &str) -> Result<()> {
    Guards {
        dir: owned_root()?,
        owner: SHELL_UID,
    }
    .prepare(generation)
}
pub fn cancel_generation(generation: &str) -> Result<CancelProof> {
    Guards {
        dir: owned_root()?,
        owner: SHELL_UID,
    }
    .cancel(generation, CANCEL_DEADLINE)
}

/// Reap only the exact owned Child handle after a monotonic timeout. The
/// upstream executor may already have detached a server; no second launch or
/// fallback is safe on ambiguous timeout, and Android Binder remains authority.
fn wait_child(
    child: &mut Child,
    budget: Duration,
    mut cancelled: impl FnMut() -> Result<bool>,
) -> Result<ExitStatus> {
    let began = Instant::now();
    loop {
        match cancelled() {
            Ok(false) => {}
            reason => {
                let _ = child.kill();
                let _ = child.wait();
                return Err(reason.err().unwrap_or(Failure::Cancelled));
            }
        }
        match child.try_wait() {
            Ok(Some(status)) => return Ok(status),
            Ok(None) if began.elapsed() < budget => thread::sleep(Duration::from_millis(25)),
            Ok(None) => {
                let _ = child.kill();
                let _ = child.wait();
                return Err(Failure::TimedOut);
            }
            Err(_) => {
                let _ = child.kill();
                let _ = child.wait();
                return Err(Failure::Io);
            }
        }
    }
}
fn digest_readback(raw: &[u8], expected: &str) -> Result<()> {
    let output = std::str::from_utf8(raw).map_err(|_| Failure::Integrity)?;
    // Toybox sha256sum reads the already-open descriptor as stdin. Require
    // exactly one expected digest with the single stdin '-' filename.
    let line = output.strip_suffix('\n').unwrap_or(output);
    let (digest, name) = line.split_once(' ').ok_or(Failure::Integrity)?;
    if digest.len() != 64
        || !digest
            .bytes()
            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
        || digest != expected
        || name.trim() != "-"
        || name.contains('\n')
    {
        return Err(Failure::Integrity);
    }
    Ok(())
}
fn verify_hash(
    checked: &CheckedFile,
    expected: &str,
    guards: &Guards,
    generation: &str,
) -> Result<()> {
    if guards.check(generation)? {
        return Err(Failure::Cancelled);
    }
    // System crypto implementation, fixed argv, no shell expansion. The
    // file was just opened and its descriptor is checked again after hashing.
    let mut child = Command::new("/system/bin/toybox")
        .arg("sha256sum")
        .stdin(Stdio::from(checked.file.try_clone()?))
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()?;
    if !wait_child(&mut child, HASH_DEADLINE, || guards.check(generation))?.success() {
        return Err(Failure::Integrity);
    }
    use std::io::Read;
    let mut bytes = Vec::with_capacity(80);
    child
        .stdout
        .take()
        .ok_or(Failure::Io)?
        .take(129)
        .read_to_end(&mut bytes)?;
    if bytes.len() > 128 {
        return Err(Failure::Integrity);
    }
    digest_readback(&bytes, expected)?;
    checked.unchanged()
}
fn open_log(path: &Path, owner: u32) -> Result<File> {
    // Do not follow an old symlink or truncate a file until after ownership,
    // size, regular type and link count have been checked.
    let file = OpenOptions::new()
        .write(true)
        .create(true)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK | libc::O_CLOEXEC)
        .open(path)
        .map_err(|_| Failure::Ownership)?;
    let m = file.metadata()?;
    if !m.is_file()
        || m.uid() != owner
        || m.nlink() != 1
        || m.mode() & 0o7000 != 0
        || Identity::read(&m) != Identity::read(&fs::symlink_metadata(path)?)
    {
        return Err(Failure::Ownership);
    }
    use std::os::unix::fs::PermissionsExt;
    // A previous starter may have left an ordinary 0644/0664 log. Repair
    // only the already-open, shell-owned, single-link regular file. Never
    // repair executable payloads, foreign files, special bits or links.
    file.set_permissions(fs::Permissions::from_mode(0o600))?;
    let repaired = file.metadata()?;
    if !repaired.is_file()
        || repaired.uid() != owner
        || repaired.nlink() != 1
        || repaired.mode() & 0o7777 != 0o600
        || repaired.dev() != m.dev()
        || repaired.ino() != m.ino()
        || Identity::read(&repaired) != Identity::read(&fs::symlink_metadata(path)?)
    {
        return Err(Failure::Ownership);
    }
    file.set_len(0)?;
    Ok(file)
}

/// The production entry has no path/argv/identity input. Only an already
/// authorized shell UID 2000 may invoke the fixed verified existing executor.
/// The controller must have checked Android ownership and user authorization
/// before extracting and invoking this file; it adds no authorization itself.
/// An exact verified Binder readiness check remains required afterwards.
pub fn supervise_existing_starter(generation: &str) -> Result<()> {
    let p = pins()?;
    let dir = ownership_at(owned_root(), "ownership:root")?;
    let guards = Guards {
        dir,
        owner: SHELL_UID,
    };
    let _lock = ownership_at(guards.claim_launch(generation), "ownership:generation")?;
    let libs = dir.join("lib");
    let abi = libs.join(p.short);
    ownership_at(validate_dir(&libs, SHELL_UID, None), "ownership:lib")?;
    ownership_at(validate_dir(&abi, SHELL_UID, None), "ownership:abi")?;
    let base = ownership_at(
        CheckedFile::open(&dir.join("base.apk"), SHELL_UID, 0o400, MAX_APK_BYTES),
        "ownership:base",
    )?;
    let starter = ownership_at(
        CheckedFile::open(&dir.join("libshizuku.so"), SHELL_UID, 0o700, MAX_JNI_BYTES),
        "ownership:starter",
    )?;
    let rish = ownership_at(
        CheckedFile::open(&abi.join("librish.so"), SHELL_UID, 0o644, MAX_JNI_BYTES),
        "ownership:rish",
    )?;
    ownership_at(
        verify_hash(&base, BASE_SHA, &guards, generation),
        "ownership:base_hash",
    )?;
    ownership_at(
        verify_hash(&rish, p.rish, &guards, generation),
        "ownership:rish_hash",
    )?;
    ownership_at(
        verify_hash(&starter, p.starter, &guards, generation),
        "ownership:starter_hash",
    )?;
    let log = ownership_at(
        open_log(&dir.join("server.log"), SHELL_UID),
        "ownership:server_log",
    )?;
    ownership_at(base.unchanged(), "ownership:base")?;
    ownership_at(starter.unchanged(), "ownership:starter")?;
    ownership_at(rish.unchanged(), "ownership:rish")?;
    ownership_at(validate_dir(dir, SHELL_UID, Some(0o700)), "ownership:root")?;
    // Exact pinned compatibility executor only. Never change UID, SELinux,
    // cgroup or namespaces here, never invoke another arbitrary executable.
    if guards.check(generation)? {
        return Err(Failure::Cancelled);
    }
    // A durable before-spawn marker is conservative: even a failed spawn may
    // be reported as potentially detached. Cancellation ack NEVER implies
    // this existing Next server has stopped; the managed Binder/PID check does.
    ownership_at(
        guards.write("supervisor.spawned", generation),
        "ownership:generation",
    )?;
    if guards.check(generation)? {
        return Err(Failure::Cancelled);
    }
    // Recheck launch target inode/mode/size as close to spawn as possible.
    // Another process sharing UID 2000 is not an isolation boundary.
    ownership_at(base.unchanged(), "ownership:base")?;
    ownership_at(rish.unchanged(), "ownership:rish")?;
    ownership_at(starter.unchanged(), "ownership:starter")?;
    let mut child = Command::new(&starter.path)
        .arg("--apk=/data/local/tmp/dev.n2k02.localadb-shizuku/base.apk")
        .env("LD_LIBRARY_PATH", dir)
        .env("PATH", "/system/bin:/system/xbin")
        .env_remove("LD_PRELOAD")
        .env_remove("LD_AUDIT")
        .stdin(Stdio::null())
        .stdout(Stdio::from(log.try_clone()?))
        .stderr(Stdio::from(log))
        .spawn()?;
    if !wait_child(&mut child, START_DEADLINE, || guards.check(generation))?.success() {
        return Err(Failure::ChildFailed);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::{symlink, PermissionsExt};
    use std::sync::atomic::{AtomicU64, Ordering};
    static SEQ: AtomicU64 = AtomicU64::new(0);
    struct Temp(PathBuf);
    impl Temp {
        fn new() -> Self {
            let p = std::env::temp_dir().join(format!(
                "localadb-supervisor-test-{}-{}",
                std::process::id(),
                SEQ.fetch_add(1, Ordering::Relaxed)
            ));
            fs::create_dir(&p).unwrap();
            fs::set_permissions(&p, fs::Permissions::from_mode(0o700)).unwrap();
            Self(p.canonicalize().unwrap())
        }
    }
    impl Drop for Temp {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }
    fn owner() -> u32 {
        unsafe { libc::getuid() }
    }
    fn file(path: &Path, mode: u32) {
        fs::write(path, b"synthetic payload").unwrap();
        fs::set_permissions(path, fs::Permissions::from_mode(mode)).unwrap();
    }
    #[test]
    fn host_entry_never_launches() {
        assert_eq!(
            supervise_existing_starter("a".repeat(32).as_str()),
            Err(Failure::Unsupported)
        );
    }
    #[test]
    fn fixed_file_validation_and_path_replacement() {
        let t = Temp::new();
        validate_dir(&t.0, owner(), Some(0o700)).unwrap();
        assert!(validate_dir(&t.0, owner().wrapping_add(1), None).is_err());
        let p = t.0.join("base");
        file(&p, 0o400);
        let checked = CheckedFile::open(&p, owner(), 0o400, 64).unwrap();
        assert!(CheckedFile::open(&p, owner(), 0o644, 64).is_err());
        assert!(CheckedFile::open(&p, owner(), 0o400, 1).is_err());
        fs::rename(&p, t.0.join("old")).unwrap();
        file(&p, 0o400);
        assert!(checked.unchanged().is_err());
    }
    #[test]
    fn no_symlink_directory_fifo_or_hardlink() {
        let t = Temp::new();
        let p = t.0.join("base");
        file(&p, 0o400);
        let link = t.0.join("link");
        symlink(&p, &link).unwrap();
        assert!(CheckedFile::open(&link, owner(), 0o400, 64).is_err());
        let dir_link = t.0.join("dirlink");
        symlink(&t.0, &dir_link).unwrap();
        assert!(validate_dir(&dir_link, owner(), None).is_err());
        let hard = t.0.join("hard");
        fs::hard_link(&p, &hard).unwrap();
        assert!(CheckedFile::open(&p, owner(), 0o400, 64).is_err());
        assert!(CheckedFile::open(&t.0, owner(), 0o700, 64).is_err());
        let fifo = t.0.join("pipe");
        let c = std::ffi::CString::new(fifo.as_os_str().as_encoded_bytes()).unwrap();
        assert_eq!(unsafe { libc::mkfifo(c.as_ptr(), 0o400) }, 0);
        assert!(CheckedFile::open(&fifo, owner(), 0o400, 64).is_err());
    }
    #[test]
    fn one_lock_and_release() {
        let t = Temp::new();
        let p = t.0.join("lock");
        let first = LaunchLock::acquire(&p, owner()).unwrap();
        assert!(matches!(
            LaunchLock::acquire(&p, owner()),
            Err(Failure::Busy)
        ));
        drop(first);
        assert!(LaunchLock::acquire(&p, owner()).is_ok());
    }
    #[test]
    fn exact_digest_output_no_malformed_or_multi_record() {
        let good = format!("{BASE_SHA}  -\n");
        assert_eq!(digest_readback(good.as_bytes(), BASE_SHA), Ok(()));
        for input in [
            format!("{BASE_SHA}  unrelated\n"),
            format!("{BASE_SHA}  -\n{BASE_SHA}  -\n"),
            "bad  -\n".into(),
            format!("{}  -\n", BASE_SHA.to_uppercase()),
        ] {
            assert_eq!(
                digest_readback(input.as_bytes(), BASE_SHA),
                Err(Failure::Integrity)
            );
        }
    }
    #[test]
    fn owned_child_timeout_is_bounded_and_reaped() {
        let mut child = Command::new("/bin/sleep").arg("30").spawn().unwrap();
        let begin = Instant::now();
        assert_eq!(
            wait_child(&mut child, Duration::from_millis(60), || Ok(false)),
            Err(Failure::TimedOut)
        );
        assert!(begin.elapsed() < Duration::from_secs(3));
        assert!(child.try_wait().unwrap().is_some());
        let mut success = Command::new("/bin/true").spawn().unwrap();
        assert!(
            wait_child(&mut success, Duration::from_secs(1), || Ok(false))
                .unwrap()
                .success()
        );
        let mut failure = Command::new("/bin/false").spawn().unwrap();
        assert!(
            !wait_child(&mut failure, Duration::from_secs(1), || Ok(false))
                .unwrap()
                .success()
        );
    }
    #[test]
    fn generations_prevent_stale_replay_and_cross_cancel() {
        let t = Temp::new();
        let guards = Guards {
            dir: &t.0,
            owner: owner(),
        };
        let first = "a".repeat(32);
        let second = "b".repeat(32);
        guards.prepare(&first).unwrap();
        let l = guards.claim_launch(&first).unwrap();
        assert!(matches!(
            guards.cancel(&second, Duration::from_millis(1)),
            Err(Failure::Stale)
        ));
        assert!(!guards.check(&first).unwrap());
        assert!(matches!(guards.claim_launch(&first), Err(Failure::Busy)));
        assert_eq!(
            guards.cancel(&first, Duration::from_millis(1)),
            Err(Failure::TimedOut)
        );
        assert!(guards.check(&first).unwrap());
        drop(l);
        assert_eq!(
            guards.cancel(&first, Duration::from_secs(1)),
            Ok(CancelProof::NoStarterSpawn)
        );
        assert!(matches!(
            guards.claim_launch(&first),
            Err(Failure::Cancelled)
        ));
        guards.prepare(&second).unwrap();
        assert!(!guards.check(&second).unwrap());
        assert_eq!(
            guards.cancel(&first, Duration::from_secs(1)),
            Err(Failure::Stale)
        );
        let l = guards.claim_launch(&second).unwrap();
        drop(l);
        assert!(matches!(guards.claim_launch(&second), Err(Failure::Stale)));
    }
    #[test]
    fn generation_cancel_reaps_only_owned_child_and_acks_lock() {
        let t = Temp::new();
        let gen = "c".repeat(32);
        let guards = Guards {
            dir: &t.0,
            owner: owner(),
        };
        guards.prepare(&gen).unwrap();
        let lock = guards.claim_launch(&gen).unwrap();
        let base = t.0.clone();
        let g = gen.clone();
        let cancel = thread::spawn(move || {
            thread::sleep(Duration::from_millis(70));
            Guards {
                dir: &base,
                owner: owner(),
            }
            .cancel(&g, Duration::from_secs(2))
        });
        let mut actual = Command::new("/bin/sleep").arg("30").spawn().unwrap();
        assert_eq!(
            wait_child(&mut actual, Duration::from_secs(3), || guards.check(&gen)),
            Err(Failure::Cancelled)
        );
        assert!(actual.try_wait().unwrap().is_some());
        drop(lock);
        assert_eq!(cancel.join().unwrap(), Ok(CancelProof::NoStarterSpawn));
    }

    #[test]
    fn ack_distinguishes_possible_detached_server_from_no_spawn() {
        let t = Temp::new();
        let gen = "d".repeat(32);
        let guard = Guards {
            dir: &t.0,
            owner: owner(),
        };
        guard.prepare(&gen).unwrap();
        let lock = guard.claim_launch(&gen).unwrap();
        guard.write("supervisor.spawned", &gen).unwrap();
        drop(lock);
        assert_eq!(
            guard.cancel(&gen, Duration::from_secs(1)),
            Ok(CancelProof::MayHaveSpawned)
        );
        let new = "e".repeat(32);
        guard.prepare(&new).unwrap();
        assert_eq!(
            guard.cancel(&new, Duration::from_secs(1)),
            Ok(CancelProof::NoStarterSpawn)
        );
    }

    #[test]
    fn legacy_owned_log_mode_is_repaired_but_payload_modes_are_not() {
        let t = Temp::new();
        let log = t.0.join("server.log");
        file(&log, 0o664);
        let fd = open_log(&log, owner()).unwrap();
        assert_eq!(fd.metadata().unwrap().mode() & 0o7777, 0o600);
        assert_eq!(fd.metadata().unwrap().len(), 0);
        file(&log, 0o664);
        assert!(open_log(&log, owner().wrapping_add(1)).is_err());
        assert_eq!(fs::read(&log).unwrap(), b"synthetic payload");
        assert!(CheckedFile::open(&log, owner(), 0o700, 64).is_err());
        file(&log, 0o4600);
        assert!(open_log(&log, owner()).is_err());
        assert_eq!(fs::read(&log).unwrap(), b"synthetic payload");
    }

    #[test]
    fn ownership_diagnostics_preserve_other_failure_types() {
        assert_eq!(
            ownership_at::<()>(Err(Failure::Ownership), "ownership:server_log"),
            Err(Failure::OwnershipAt("ownership:server_log"))
        );
        assert_eq!(
            ownership_at::<()>(Err(Failure::Integrity), "ownership:base"),
            Err(Failure::Integrity)
        );
        assert_eq!(
            Failure::OwnershipAt("ownership:starter").label(),
            "ownership:starter"
        );
    }

    #[test]
    fn log_must_not_truncate_symlink_or_hardlink() {
        let t = Temp::new();
        let actual = t.0.join("actual");
        file(&actual, 0o600);
        let log = t.0.join("log");
        symlink(&actual, &log).unwrap();
        assert!(open_log(&log, owner()).is_err());
        assert_eq!(fs::read(&actual).unwrap(), b"synthetic payload");
        fs::remove_file(&log).unwrap();
        fs::hard_link(&actual, &log).unwrap();
        assert!(open_log(&log, owner()).is_err());
        assert_eq!(fs::read(&actual).unwrap(), b"synthetic payload");
        fs::remove_file(&log).unwrap();
        assert!(open_log(&log, owner()).is_ok());
    }
}
