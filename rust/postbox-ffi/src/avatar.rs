use postbox_core::ChatKey;
use std::collections::HashMap;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard, PoisonError};

const FNV_OFFSET: u64 = 0xcbf2_9ce4_8422_2325;
const FNV_PRIME: u64 = 0x0000_0100_0000_01b3;

pub enum AvatarCache {
    Disk(PathBuf),
    Memory(Mutex<HashMap<ChatKey, Vec<u8>>>),
}

impl AvatarCache {
    pub fn new(db_path: Option<&str>) -> Self {
        match db_path {
            Some(path) => Self::Disk(PathBuf::from(format!("{path}.avatars"))),
            None => Self::Memory(Mutex::default()),
        }
    }

    pub fn read(&self, key: &ChatKey) -> io::Result<Option<Vec<u8>>> {
        match self {
            Self::Disk(dir) => read_file(dir.join(file_name(key))),
            Self::Memory(map) => Ok(lock(map).get(key).cloned()),
        }
    }

    pub fn write(&self, key: &ChatKey, bytes: &[u8]) -> io::Result<()> {
        match self {
            Self::Disk(dir) => write_file(dir, &file_name(key), bytes),
            Self::Memory(map) => {
                lock(map).insert(key.clone(), bytes.to_vec());
                Ok(())
            }
        }
    }
}

fn read_file(path: PathBuf) -> io::Result<Option<Vec<u8>>> {
    match fs::read(path) {
        Ok(bytes) => Ok(Some(bytes)),
        Err(err) if err.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(err) => Err(err),
    }
}

fn write_file(dir: &Path, name: &str, bytes: &[u8]) -> io::Result<()> {
    fs::create_dir_all(dir)?;
    let target = dir.join(name);
    let staging = target.with_extension("part");
    fs::write(&staging, bytes)?;
    fs::rename(staging, target)
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

fn file_name(key: &ChatKey) -> String {
    let provider = key.provider.as_str();
    let mut hash = FNV_OFFSET;
    for part in [provider, key.account.as_str(), key.id.as_str()] {
        for byte in part.bytes().chain([0]) {
            hash ^= u64::from(byte);
            hash = hash.wrapping_mul(FNV_PRIME);
        }
    }
    format!("{provider}-{hash:016x}.img")
}
