//! rustflash — 分区刷写引擎（Devices Tool 专用）。
//!
//! 该二进制以 root 身份运行（由应用通过 `su <rustflash> flash <分区> <镜像>` 调用），
//! 直接把镜像写入设备分区块设备，例如 `/dev/block/by-name/boot`、`/dev/block/by-name/dtbo`。
//!
//! 用法：
//!   rustflash flash <partition> <image>     # 将镜像写入指定分区
//!   rustflash verify <partition> <image>    # 逐块校验分区内容与镜像是否一致（只读）

use std::env;
use std::fs::{File, OpenOptions};
use std::io::{Error, ErrorKind, Read, Write};
use std::os::unix::fs::OpenOptionsExt;
use std::process::exit;

const BLOCK: usize = 1 << 20;

fn main() {
    let args: Vec<String> = env::args().collect();
    if args.len() < 4 {
        eprintln!("usage: rustflash flash|verify <partition> <image>");
        exit(2);
    }

    let cmd = args[1].as_str();
    let partition = args[2].as_str();
    let image = args[3].as_str();

    match cmd {
        "flash" => match flash(partition, image) {
            Ok(bytes) => {
                println!("OK: wrote {} bytes to partition '{}'", bytes, partition);
            }
            Err(e) => {
                eprintln!("ERROR: {}", e);
                exit(1);
            }
        },
        "verify" => match verify(partition, image) {
            Ok(bytes) => {
                println!("OK: verified {} bytes on partition '{}'", bytes, partition);
            }
            Err(e) => {
                eprintln!("ERROR: {}", e);
                exit(1);
            }
        },
        other => {
            eprintln!("unknown command: {}", other);
            exit(2);
        }
    }
}

fn dev_path(partition: &str) -> String {
    format!("/dev/block/by-name/{}", partition)
}

fn flash(partition: &str, image_path: &str) -> std::io::Result<u64> {
    let dev = dev_path(partition);
    let mut img = File::open(image_path)?;
    let img_len = img.metadata()?.len();

    let mut out = OpenOptions::new()
        .write(true)
        .read(true)
        .mode(0o644)
        .open(&dev)?;

    let mut written: u64 = 0;
    let mut buf = vec![0u8; BLOCK];
    loop {
        let n = img.read(&mut buf)?;
        if n == 0 {
            break;
        }
        out.write_all(&buf[..n])?;
        written += n as u64;
    }

    // 若顶层镜像小于分区总大小，在 Android 上通常直接用 dd，不对剩余空间处理。
    out.flush()?;
    out.sync_all()?;
    println!("INFO: image {} bytes -> partition {}", img_len, partition);
    Ok(written)
}

/// 逐块比较分区与镜像内容，仅读取、绝不写入。
fn verify(partition: &str, image_path: &str) -> std::io::Result<u64> {
    let dev = dev_path(partition);
    let mut img = File::open(image_path)?;
    let img_len = img.metadata()?.len();

    // 只读打开分区，确保 verify 不会意外修改设备
    let mut dev_file = File::open(&dev)?;

    let mut buf_img = vec![0u8; BLOCK];
    let mut buf_dev = vec![0u8; BLOCK];
    let mut compared: u64 = 0;
    let mut mismatch_blocks: u64 = 0;

    loop {
        let n = img.read(&mut buf_img)?;
        if n == 0 {
            break;
        }

        // 分区读取可能短读，需循环补齐
        let mut read = 0usize;
        while read < n {
            let r = dev_file.read(&mut buf_dev[read..n])?;
            if r == 0 {
                break;
            }
            read += r;
        }
        if read < n {
            return Err(Error::new(
                ErrorKind::UnexpectedEof,
                format!("partition '{}' is shorter than the image", partition),
            ));
        }

        if buf_img[..n] != buf_dev[..n] {
            mismatch_blocks += 1;
        }
        compared += n as u64;
    }

    if mismatch_blocks > 0 {
        return Err(Error::new(
            ErrorKind::Other,
            format!("{} block(s) mismatch", mismatch_blocks),
        ));
    }

    println!(
        "INFO: verified {} bytes, image {} bytes, all blocks match",
        compared, img_len
    );
    Ok(compared)
}
